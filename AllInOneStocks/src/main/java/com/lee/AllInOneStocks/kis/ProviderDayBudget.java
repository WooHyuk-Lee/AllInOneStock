package com.lee.AllInOneStocks.kis;

import java.time.*;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Account-wide reservations in the single approved operator DB, debited before transmission. */
final class ProviderDayBudget {
    static final Set<String> KINDS=Set.of("TOKEN","APPROVAL","REST","CONNECT","REGISTER");
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final LocalDate day;
    private final Map<String,Integer> caps;
    private final int spacing,cooldown;
    private Path finalWitness;
    private static String fingerprint(JdbcTemplate db){
        var rows=db.query("SELECT trade_day,operation,approved_limit,used_count,last_attempt FROM paper_provider_budget ORDER BY trade_day,operation",
            (r,i)->String.join("|",r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5))+"\n");
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("",rows).getBytes(StandardCharsets.US_ASCII)));}
        catch(java.security.NoSuchAlgorithmException error){throw new IllegalStateException(error);}
    }
    void verifyFinalWitness(Path ledger){
        finalWitness=ledger.resolve("final-budget.sha256");
        try{if(!Files.isRegularFile(finalWitness,LinkOption.NOFOLLOW_LINKS) || Files.size(finalWitness)!=64 ||
                !Files.notExists(pending()) || !fingerprint(db).equals(Files.readString(finalWitness)))throw new IllegalStateException("DAY_BUDGET_UNVERIFIED");}
        catch(IOException error){throw new UncheckedIOException(error);}
    }
    private Path pending(){return finalWitness.resolveSibling("final-budget.pending");}
    ProviderDayBudget(JdbcTemplate db, LocalDate day, Map<String,Integer> caps,int spacing,int cooldown){
        if(!caps.keySet().equals(KINDS)||caps.values().stream().anyMatch(v->v<=0)||spacing<1000||cooldown<spacing)
            throw new IllegalArgumentException("DAY_BUDGET_CONFIG");
        this.db=db;this.day=day;this.caps=Map.copyOf(caps);this.spacing=spacing;this.cooldown=cooldown;
        tx=new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource())));
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var approved=new HashMap<String,Integer>();
        db.query("SELECT operation,approved_limit FROM paper_provider_budget WHERE trade_day=?",
             (org.springframework.jdbc.core.RowCallbackHandler) r->approved.put(r.getString(1),r.getInt(2)),day);
        if(!approved.equals(caps))throw new IllegalStateException("DAY_BUDGET_UNVERIFIED");
    }
    void reserve(String kind,long now){
        if(!KINDS.contains(kind)||!day.equals(Instant.ofEpochMilli(now).atZone(KisBars.SEOUL).toLocalDate()))
            throw new IllegalStateException("DAY_BUDGET_SCOPE");
        tx.executeWithoutResult(s->{
            if(finalWitness!=null)verifyFinalWitness(finalWitness.getParent());
            Long last=db.queryForObject("SELECT MAX(last_attempt) FROM paper_provider_budget WHERE operation=?",Long.class,kind);
            boolean auth=kind.equals("TOKEN")||kind.equals("APPROVAL");
            if(auth || kind.equals("REST")){
                Long latestHttp=db.queryForObject("SELECT MAX(last_attempt) FROM paper_provider_budget WHERE operation IN ('TOKEN','APPROVAL','REST')",Long.class);
                if(latestHttp!=null && latestHttp>0 && now-latestHttp<spacing)throw new IllegalStateException("DAY_RATE_LIMIT");
            }
            if(last!=null && last>0 && (auth || kind.equals("REST")) && now-last<(auth?cooldown:spacing))
                throw new IllegalStateException("DAY_RATE_LIMIT");
            if(db.update("UPDATE paper_provider_budget SET used_count=used_count+1,last_attempt=? WHERE trade_day=? AND operation=? AND approved_limit=? AND used_count<approved_limit",
                    now,day,kind,caps.get(kind))!=1)throw new IllegalStateException("DAY_BUDGET_EXHAUSTED");
            if(finalWitness!=null)try{
                Files.writeString(pending(),fingerprint(db),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,StandardOpenOption.SYNC);
            }catch(IOException e){throw new UncheckedIOException(e);}
        });
        if(finalWitness!=null)try{Files.move(pending(),finalWitness,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        catch(IOException e){throw new UncheckedIOException(e);}
    }
    // Caller owns backend.lock. The DB commit always precedes publication of its witness.
    static String recoverWitness(JdbcTemplate db, Path ledger) throws IOException {
        for (String name : List.of("final-registration.pending","final-budget-review.pending","final-transfer.sealed")) {
            if (!Files.notExists(ledger.resolve(name))) throw new IllegalStateException("PENDING_OPERATOR_CHANGE");
        }
        Path witness=ledger.resolve("final-budget.sha256"), pending=ledger.resolve("final-budget.pending");
        String actual=fingerprint(db), before=readDigest(witness);
        if (!Files.notExists(pending)) {
            String after=readDigest(pending);
            if (after.equals(actual)) Files.move(pending,witness,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            else if (before.equals(actual)) Files.delete(pending);
            else throw new IllegalStateException("DAY_BUDGET_UNVERIFIED");
        } else if (!before.equals(actual)) throw new IllegalStateException("DAY_BUDGET_UNVERIFIED");
        return actual;
    }

    static String readDigest(Path path) throws IOException {
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)!=64)
            throw new IllegalStateException("WITNESS_MISSING");
        String value=Files.readString(path);
        if (!value.matches("[0-9a-f]{64}")) throw new IllegalStateException("WITNESS_INVALID");
        return value;
    }

    static ProviderDayBudget openReviewedDay(JdbcTemplate db, Path ledger, ContinuousPaper.Day review,
                                             String reviewHash) throws IOException {
        LocalDate day=review.day();
        String actual=recoverWitness(db,ledger);
        Path receipt=ledger.resolve("continuous-day-"+day+".sha256");
        Path opening=receipt.resolveSibling(receipt.getFileName()+".opening");
        try (var incomplete=Files.newDirectoryStream(ledger,"continuous-day-*.sha256.opening")) {
            for(Path entry:incomplete) if(!entry.equals(opening))throw new IllegalStateException("PRIOR_DAY_INCOMPLETE");
        }
        LocalDate latest=db.queryForObject("SELECT MAX(trade_day) FROM paper_provider_budget",LocalDate.class);
        if (latest==null || day.isBefore(latest)) throw new IllegalStateException("DAY_SEQUENCE");
        if (day.isAfter(latest)) {
            if (!actual.equals(review.priorWitness())) throw new IllegalStateException("PREDECESSOR_CHANGED");
            if (!Files.notExists(receipt)) throw new IllegalStateException("COMMITTED_DAY_MISSING");
            if (Files.notExists(opening)) Files.writeString(opening,reviewHash,StandardOpenOption.CREATE_NEW,StandardOpenOption.SYNC);
            if (!readDigest(opening).equals(reviewHash)) throw new IllegalStateException("DAY_REVIEW_CHANGED");
            var tx=new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource())));
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.executeWithoutResult(status->{
                db.queryForList("SELECT trade_day,operation FROM paper_provider_budget ORDER BY trade_day,operation FOR UPDATE");
                if (!actual.equals(fingerprint(db))) throw new IllegalStateException("PREDECESSOR_CHANGED");
                for (String kind:new TreeSet<>(KINDS)) {
                    db.update("INSERT INTO paper_provider_budget(trade_day,operation,approved_limit,used_count,last_attempt) VALUES (?,?,?,?,?)",
                             day,kind,review.caps().get(kind),review.used().get(kind),review.lastAttempt().get(kind));
                }
                try { Files.writeString(ledger.resolve("final-budget.pending"),fingerprint(db),StandardOpenOption.CREATE_NEW,StandardOpenOption.SYNC); }
                catch(IOException ex){throw new UncheckedIOException(ex);}
            });
            recoverWitness(db,ledger);
        }
        if (!Files.notExists(opening)) {
            if (!Files.notExists(receipt) || !readDigest(opening).equals(reviewHash))
                throw new IllegalStateException("DAY_REVIEW_CHANGED");
            Files.move(opening,receipt,StandardCopyOption.ATOMIC_MOVE);
        }
        if (!readDigest(receipt).equals(reviewHash)) throw new IllegalStateException("DAY_REVIEW_CHANGED");
        var budget=new ProviderDayBudget(db,day,review.caps(),review.spacingMillis(),review.authCooldownMillis());
        budget.verifyFinalWitness(ledger);
        return budget;
    }
    int spacing(){return spacing;}
}
