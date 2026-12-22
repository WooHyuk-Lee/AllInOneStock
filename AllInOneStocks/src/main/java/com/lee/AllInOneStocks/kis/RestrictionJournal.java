package com.lee.AllInOneStocks.kis;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** One writer under the operator ledger lock. No market prices or account data. */
final class RestrictionJournal {
    static final int HALT=1, VI=2, AUCTION=4, UNRESOLVED=8;
    private record Entry(long revision,int mask,String generation,long observed,long evidence,String digest) {}
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final String environment,symbol;
    private final Path witness,pending,session;
    private long latestVeto;
    private Entry head;
    private boolean broken;

    RestrictionJournal(JdbcTemplate db,Path directory,String environment,String symbol,boolean first,long now) {
        this(db,directory,environment,symbol,first,now,false);
    }
    RestrictionJournal(JdbcTemplate db,Path directory,String environment,String symbol,boolean first,long now,boolean resumeUnderExclusiveLock) {
        this.db=db; this.environment=environment; this.symbol=symbol;
        tx=new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource())));
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        witness=directory.resolve("restrictions-"+environment+"-"+symbol+".sha256");
        pending=witness.resolveSibling(witness.getFileName()+".pending");
        session=witness.resolveSibling(witness.getFileName()+".open");
        try {
            require(Files.notExists(pending));
            boolean interrupted=resumeUnderExclusiveLock && Files.isRegularFile(session,LinkOption.NOFOLLOW_LINKS) && Files.size(session)==0;
            if (!interrupted) Files.createFile(session);
            db.query("SELECT * FROM paper_restriction_events WHERE environment=? AND symbol=? ORDER BY revision",
                (org.springframework.jdbc.core.RowCallbackHandler) row->{
                    var entry=new Entry(row.getLong("revision"),row.getInt("restriction_mask"),row.getString("generation"),
                            row.getLong("observed_at"),row.getLong("evidence_at"),row.getString("digest"));
                    require(entry.revision()==next() && entry.digest().equals(hash(head,entry)));
                    head=entry;
                },environment,symbol);
            if(head==null) {
                require(first && Files.notExists(witness) && db.queryForObject(
                    "SELECT COUNT(*) FROM paper_fills WHERE symbol=?",Long.class,symbol)==0);
                append(0,"INITIAL",now,0);
            }
            require(intact());latestVeto=now;
            if (interrupted) veto(UNRESOLVED,"INTERRUPTED",now,now);
        } catch(Exception error){broken=true;}
    }
    private long next(){return head==null?1:Math.incrementExact(head.revision());}
    private static void require(boolean ok){if(!ok)throw new IllegalStateException("RESTRICTION_UNVERIFIED");}
    private String hash(Entry prior,Entry e){
        String canonical=String.join("|",environment,symbol,prior==null?"GENESIS":prior.digest(),
            Long.toString(e.revision()),Integer.toString(e.mask()),e.generation(),Long.toString(e.observed()),Long.toString(e.evidence()));
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException invalid){throw new IllegalStateException(invalid);}
    }
    private boolean intact() throws java.io.IOException {
        if(head==null || !Files.isRegularFile(session,LinkOption.NOFOLLOW_LINKS) || !Files.notExists(pending) || !Files.isRegularFile(witness,LinkOption.NOFOLLOW_LINKS)
                || Files.size(witness)!=64 || !head.digest().equals(Files.readString(witness)))return false;
        // Only restriction transitions enter this chain. Ordinary trades and books never append rows.
        return Boolean.TRUE.equals(db.query("SELECT revision,restriction_mask,generation,observed_at,evidence_at,digest FROM paper_restriction_events WHERE environment=? AND symbol=? ORDER BY revision",
                rs->{
                    Entry prior=null;
                    while(rs.next()){
                        var entry=new Entry(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getLong(4),rs.getLong(5),rs.getString(6));
                        if(entry.revision()!=(prior==null?1:prior.revision()+1) || !entry.digest().equals(hash(prior,entry)))return false;
                        prior=entry;
                    }
                    return head.equals(prior);
                },environment,symbol));
    }
    private void append(int mask,String generation,long observed,long evidence) throws java.io.IOException {
        var e=new Entry(next(),mask,generation,observed,evidence,"");
        String digest=hash(head,e);
        Files.writeString(pending,digest,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,StandardOpenOption.SYNC);
        tx.executeWithoutResult(s->db.update("INSERT INTO paper_restriction_events(environment,symbol,revision,restriction_mask,generation,observed_at,evidence_at,digest) VALUES(?,?,?,?,?,?,?,?)",
                environment,symbol,e.revision(),mask,generation,observed,evidence,digest));
        Files.move(pending,witness,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        head=new Entry(e.revision(),mask,generation,observed,evidence,digest);
    }
    synchronized void veto(int bits,String generation,long now,long evidence) {
        if(broken)return;
        try {
            require(head!=null);
            latestVeto=Math.max(latestVeto,Math.max(now,evidence));
            if ((head.mask()&bits)==bits)return;
            require(intact());
            append(head.mask()|bits,generation,now,Math.max(evidence,head.evidence()));
        } catch(Exception error){broken=true;}
    }
    synchronized void released(String generation,long now,long source){
        if(broken||head==null||head.mask()==0||source>now||source<=latestVeto||source<=head.evidence()||source<=head.observed())return;
        try {require(intact());append(0,generation,now,source);}catch(Exception error){broken=true;}
    }
    synchronized void close(){
        try{if(!broken && intact())Files.delete(session);}catch(Exception error){broken=true;}
    }
    synchronized String denial(){
        try{if(broken||!intact()){broken=true;return "RESTRICTION_UNVERIFIED";}}
        catch(Exception error){broken=true;return "RESTRICTION_UNVERIFIED";}
        if((head.mask()&HALT)!=0)return "HALTED";
        if((head.mask()&VI)!=0)return "VI";
        if((head.mask()&AUCTION)!=0)return "AUCTION";
        return head.mask()==0?null:"RESTRICTION_REVIEW";
    }
}
