package com.lee.AllInOneStocks.catalog;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Service
public class StockCatalog {
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.lee.AllInOneStocks.paper.PaperMarket> financialMarkets;
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final String directory;
    private final com.lee.AllInOneStocks.kis.KisReadOnlyConfig quotes;
    private static final String SELECT = "SELECT code,name,isin,market,product,active FROM stock_catalog ";
    public record Item(String code,String name,String isin,String market,String product,boolean active,
                       boolean quoteSupported,boolean engineSupported) {
        @com.fasterxml.jackson.annotation.JsonProperty
        public boolean marketDataEligible() {
            return eligible(code,market,product,active);
        }
        private static boolean eligible(String code,String market,String product,boolean active){
            return active && code.matches("[0-9]{6}") && Set.of("KOSPI","KOSDAQ").contains(market)
                && Set.of("COMMON","PREFERRED").contains(product);
        }
    }
    public record State(long revision,String outcome,String appliedAt,String attemptedAt,int kospi,int kosdaq) {}
    public record Refresh(boolean accepted,String outcome,long revision) {}
    StockCatalog(JdbcTemplate db, PlatformTransactionManager manager,
                 @Value("${catalog.input-directory:}") String directory, com.lee.AllInOneStocks.kis.KisReadOnlyConfig quotes) {
        this.db=db;
        this.transaction=new TransactionTemplate(manager);
        this.directory=directory;
        this.quotes=quotes;
    }
    private Item item(ResultSet r,int ignored) throws SQLException {
        String code=r.getString("code");
        boolean active=r.getBoolean("active");
        boolean supported=active && "005930".equals(code) && "KOSPI".equals(r.getString("market"))
                && "COMMON".equals(r.getString("product"));
        String market=r.getString("market"), product=r.getString("product");
        boolean quote=supported || quotes.multiSymbol && quotes.permitsQuote(code) && Item.eligible(code,market,product,active);
        var financial = financialMarkets == null ? null : financialMarkets.getIfAvailable();
        boolean tradable = supported || (active && code.matches("[0-9]{6}") && "COMMON".equals(product)
                && Set.of("KOSPI","KOSDAQ").contains(market) && financial != null && financial.authority(code)!=null);
        return new Item(code,r.getString("name"),r.getString("isin"),market,product,active,quote,tradable);
    }
    public State state() {
        return db.queryForObject("SELECT * FROM stock_catalog_state WHERE id=1",(r,i)->
                new State(r.getLong("revision"),r.getString("outcome"),r.getString("applied_at"),
                        r.getString("attempted_at"),r.getInt("kospi_count"),r.getInt("kosdaq_count")));
    }
    public Item get(String code) {
        if (!code.matches("[A-Z0-9]{6,9}")) throw new ResponseStatusException(NOT_FOUND);
        return db.query(SELECT+"WHERE code=?",this::item,code).stream().findFirst()
                .orElseThrow(()->new ResponseStatusException(NOT_FOUND));
    }
    static final String SEARCH_WHERE = "WHERE active=1 AND (code LIKE ? ESCAPE '!' OR search_name LIKE ? ESCAPE '!' OR initials LIKE ? ESCAPE '!') ";
    static final String SEARCH_ORDER = "ORDER BY CASE WHEN code=? THEN 0 WHEN search_name=? THEN 1 WHEN code LIKE ? ESCAPE '!' THEN 2 WHEN search_name LIKE ? ESCAPE '!' THEN 3 ELSE 4 END, code LIMIT ?";
    public List<Item> search(String query,String market,int limit) {
        if (query.length()>80 || query.codePoints().anyMatch(Character::isISOControl) || limit<1 || limit>30)
            throw new ResponseStatusException(BAD_REQUEST);
        if (market!=null && !Set.of("KOSPI","KOSDAQ").contains(market)) throw new ResponseStatusException(BAD_REQUEST);
        String term=MasterParser.normalize(query);
        if (term.codePointCount(0,term.length())>40) throw new ResponseStatusException(BAD_REQUEST);
        if (term.isEmpty()) return List.of();
        String safe=term.replace("!","!!").replace("%","!%").replace("_","!_");
        // ASCII identifiers cannot match a Korean name. Keep Unicode out of ASCII LIKE operands.
        String codeTerm=term.matches("[a-z0-9]{1,9}") ? term.toUpperCase(Locale.ROOT) : "~";
        String code=codeTerm+"%";
        List<Object> args=new ArrayList<>(List.of(code,"%"+safe+"%",safe+"%"));
        if (market!=null) args.add(market);
        args.addAll(List.of(codeTerm,term,code,safe+"%",limit));
        return db.query(SELECT+SEARCH_WHERE+(market==null?"":"AND market=? ")+SEARCH_ORDER,this::item,args.toArray());
    }
    public List<Item> suggestions() {
        return db.query(SELECT+"WHERE active=1 AND product='COMMON' ORDER BY CASE WHEN code='005930' THEN 0 ELSE 1 END,code LIMIT 5",this::item);
    }
    public Refresh refresh() {
        var observed = new AtomicReference<State>();
        try {
            return transaction.execute(status -> lockedRefresh(observed));
        } catch (DataAccessException ex) {
            for (Throwable cause=ex;cause!=null;cause=cause.getCause())
                if (cause instanceof SQLException sql && sql.getErrorCode()==3572)
                    throw new ResponseStatusException(CONFLICT,"REFRESH_BUSY");
            // This transaction already rolled back. A later operator attempt takes precedence.
            State before=observed.get();
            if (before!=null)
                db.update("UPDATE stock_catalog_state SET outcome='STORAGE_FAILURE',attempted_at=UTC_TIMESTAMP(6) WHERE id=1 AND revision=? AND attempted_at <=> ?",
                        before.revision(),before.attemptedAt());
            throw new ResponseStatusException(SERVICE_UNAVAILABLE,"CATALOG_STORAGE_FAILURE");
        }
    }
    private Refresh lockedRefresh(AtomicReference<State> observed) {
        long revision=db.queryForObject("SELECT revision FROM stock_catalog_state WHERE id=1 FOR UPDATE NOWAIT",Long.class);
        State state=state();
        observed.set(state);
        if (directory.isBlank()) return reject(revision,"INPUT_NOT_CONFIGURED");
        MasterParser.Snapshot snapshot;
        try { snapshot=MasterParser.read(Path.of(directory)); }
        catch (IOException e) { return reject(revision,"ARCHIVE_OR_LAYOUT_INVALID"); }
        if (snapshot.kospi()<Math.max(500,state.kospi()*0.8) || snapshot.kosdaq()<Math.max(500,state.kosdaq()*0.8))
            return reject(revision,"INCOMPLETE_MARKETS");
        if (snapshot.hash().equals(db.queryForObject("SELECT content_hash FROM stock_catalog_state WHERE id=1",String.class))) {
            db.update("UPDATE stock_catalog_state SET outcome='UNCHANGED',attempted_at=UTC_TIMESTAMP(6) WHERE id=1");
            return new Refresh(true,"UNCHANGED",revision);
        }
        Map<String,String> identities=new HashMap<>(), oldCodes=new HashMap<>();
        db.query("SELECT code,isin FROM stock_catalog",r->{
            identities.put(r.getString(1),r.getString(2)); oldCodes.put(r.getString(2),r.getString(1));
        });
        for (var row:snapshot.rows())
            if (!row.isin().equals(identities.getOrDefault(row.code(),row.isin()))
                    || !row.code().equals(oldCodes.getOrDefault(row.isin(),row.code())))
                return reject(revision,"IDENTITY_CONFLICT");
        long next=revision+1;
        db.batchUpdate("""
                INSERT INTO stock_catalog(code,isin,name,search_name,initials,market,product,raw_group,etp,spac,preferred,active,last_seen_revision)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,1,?) AS incoming ON DUPLICATE KEY UPDATE
                name=incoming.name,search_name=incoming.search_name,initials=incoming.initials,market=incoming.market,
                product=incoming.product,raw_group=incoming.raw_group,etp=incoming.etp,spac=incoming.spac,
                preferred=incoming.preferred,active=1,last_seen_revision=incoming.last_seen_revision
                """,snapshot.rows(),400,(p,r)->{
            Object[] values={r.code(),r.isin(),r.name(),r.normalized(),r.initials(),r.market().name(),r.product(),r.group(),
                    r.etp(),r.spac(),r.preferred(),next};
            for (int i=0;i<values.length;i++) p.setObject(i+1,values[i]);
        });
        db.update("UPDATE stock_catalog SET active=0 WHERE active=1 AND last_seen_revision<>?",next);
        db.update("""
                UPDATE stock_catalog_state SET revision=?,content_hash=?,kospi_count=?,kosdaq_count=?,
                outcome='APPLIED',applied_at=UTC_TIMESTAMP(6),attempted_at=UTC_TIMESTAMP(6) WHERE id=1
                """,next,snapshot.hash(),snapshot.kospi(),snapshot.kosdaq());
        return new Refresh(true,"APPLIED",next);
    }
    private Refresh reject(long revision,String reason) {
        db.update("UPDATE stock_catalog_state SET outcome=?,attempted_at=UTC_TIMESTAMP(6) WHERE id=1",reason);
        return new Refresh(false,reason,revision);
    }
}
