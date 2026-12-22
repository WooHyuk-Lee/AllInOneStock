package com.lee.AllInOneStocks.paper;

import com.lee.AllInOneStocks.kis.KisPriceContract.Side;
import com.lee.AllInOneStocks.service.PortfolioService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

@Service
public class PaperTrading {
    private final JdbcTemplate db;
    private final PaperMarket market;

    public PaperTrading(JdbcTemplate db, PaperMarket market) {
        this.db = db;
        this.market = market;
    }

    private record AccountRow(String id, long cash) {}
    public record Position(String symbol, String name, int shares, String cost, String average, String realized,
            String mark, Long markTime, String markStatus, String stockValue, String unrealized, String returnPercent) {}
    public record Totals(String cost, String realized, String stockValue, String unrealized, String valuationStatus) {}
    public record Portfolio(String id, String symbol, String initialCapital, String cash, int shares, String cost,
            String average, String realized, String mark, Long markTime, String markStatus, String source,
            String stockValue, String unrealized, String totalAssets, String totalPnl, String returnPercent,
            List<Position> positions, Totals totals) {}
    public record Fill(long id, String symbol, Side side, int quantity, String price, String gross, String fee,
            String disposedCost, String realizedDelta, String source, long executedAt, String policy, String environment,
            Long availableQuantity, String marketPhase, String viState) {}

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String issue(String email) {
        Long uid = db.queryForObject("SELECT user_id FROM users WHERE email=? FOR UPDATE", Long.class, email);
        var existing = db.queryForList("SELECT account_id FROM paper_accounts WHERE user_id=?",String.class,uid);
        if (!existing.isEmpty()) return existing.get(0);
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO paper_accounts(account_id,user_id,cash,shares,cost_basis,realized) VALUES(?,?,?,0,0,0)",
                id, uid, PaperLedger.CAPITAL);
        return id;
    }

    private AccountRow account(String email, String id, boolean lock) {
        String sql = "SELECT p.account_id,p.cash FROM paper_accounts p WHERE p.user_id=(SELECT user_id FROM users WHERE email=?)";
        Object[] params = id == null ? new Object[]{email} : new Object[]{email,id};
        if (id != null) sql += " AND p.account_id=?";
        if (lock) sql += " FOR UPDATE";
        return db.query(sql, (rs,n) -> new AccountRow(rs.getString("account_id"),rs.getLong("cash")),params)
                .stream().findFirst().orElseThrow(PaperTrading::unavailable);
    }

    private Position value(String code, String name, PaperLedger position) {
        var authority = market.authority(code);
        var mark = authority == null ? null : authority.valuation();
        boolean observed = mark != null && code.equals(mark.code()) && java.util.Set.of(
                "OBSERVED","REFERENCE_DISCONNECTED","REFERENCE_LAST","REFERENCE_AFTER_CLOSE").contains(mark.state())
                && mark.price() != null && mark.price() > 0;
        BigInteger cost = BigInteger.valueOf(position.cost());
        BigInteger value = position.shares()==0 ? BigInteger.ZERO : observed
                ? BigInteger.valueOf(mark.price()).multiply(BigInteger.valueOf(position.shares())) : null;
        BigInteger gain = value == null ? null : value.subtract(cost);
        return new Position(code,name,position.shares(),cost.toString(),position.average(),string(position.realized()),
                mark == null || !code.equals(mark.code()) ? null : string(mark.price()),
                mark == null || !code.equals(mark.code()) ? null : mark.sourceTime(),
                mark == null || !code.equals(mark.code()) ? "UNAVAILABLE" : mark.state(),
                string(value),string(gain),gain==null || cost.signum()==0 ? null : PortfolioService.percent(gain,cost));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Portfolio portfolio(String email) {
        var row = account(email,null,false);
        var positions = db.query("""
                SELECT p.symbol,c.name,p.shares,p.cost_basis,p.realized FROM paper_positions p
                LEFT JOIN stock_catalog c ON c.code=p.symbol WHERE p.account_id=? ORDER BY p.symbol
                """, (rs,n) -> value(rs.getString("symbol"),rs.getString("name"),
                new PaperLedger(row.cash(),rs.getInt("shares"),rs.getLong("cost_basis"),rs.getLong("realized"))),row.id());
        BigInteger cost=BigInteger.ZERO, realized=BigInteger.ZERO, stock=BigInteger.ZERO;
        boolean complete=true, reference=false;
        for (var pos:positions) {
            cost=cost.add(new BigInteger(pos.cost()));
            realized=realized.add(new BigInteger(pos.realized()));
            if(pos.shares()>0 && pos.stockValue()!=null && pos.markStatus().startsWith("REFERENCE_"))reference=true;
            if (pos.stockValue()==null) complete=false;
            else stock=stock.add(new BigInteger(pos.stockValue()));
        }
        var assets = complete ? stock.add(BigInteger.valueOf(row.cash())) : null;
        var pnl = assets==null ? null : assets.subtract(BigInteger.valueOf(PaperLedger.CAPITAL));
        var primary = positions.stream().filter(p -> PaperMarket.SYMBOL.equals(p.symbol())).findFirst()
                .orElseGet(() -> value(PaperMarket.SYMBOL,null,new PaperLedger(row.cash(),0,0,0)));
        var totals = new Totals(string(cost),string(realized),complete ? string(stock) : null,
                complete ? string(stock.subtract(cost)) : null,complete ? (reference?"REFERENCE":"COMPLETE") : "INCOMPLETE");
        return new Portfolio(row.id(),primary.symbol(),string(PaperLedger.CAPITAL),string(row.cash()),
                primary.shares(),primary.cost(),primary.average(),primary.realized(),primary.mark(),primary.markTime(),
                primary.markStatus(),market.source(),primary.stockValue(),primary.unrealized(),string(assets),string(pnl),
                pnl==null ? null : PortfolioService.percent(pnl,BigInteger.valueOf(PaperLedger.CAPITAL)),positions,totals);
    }

    boolean eligible(String code) {
        // A legacy single-symbol installation may have no imported master yet.
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT CASE WHEN EXISTS(SELECT 1 FROM stock_catalog WHERE code=? AND active=TRUE
                    AND product='COMMON' AND market IN ('KOSPI','KOSDAQ')) THEN TRUE
                    WHEN ?='005930' AND EXISTS(SELECT 1 FROM stock_catalog_state WHERE id=1 AND revision=0)
                    AND NOT EXISTS(SELECT 1 FROM stock_catalog WHERE code=?) THEN TRUE ELSE FALSE END
                """,Boolean.class,code,code,code));
    }

    private static String string(Object number) { return number==null ? null : number.toString(); }
    private static byte[] keyBytes(String key) {
        if (key == null || !key.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid key");
        return key.getBytes(StandardCharsets.US_ASCII);
    }
    private static Fill fill(ResultSet r, int index) throws SQLException {
        return new Fill(r.getLong("fill_id"),r.getString("symbol"),Side.valueOf(r.getString("side")),
                r.getInt("quantity"),r.getString("price"),r.getString("gross"),r.getString("fee"),
                r.getString("disposed_cost"),r.getString("realized_delta"),r.getString("price_source"),
                r.getLong("decided_at"),r.getString("execution_policy"),r.getString("feed_environment"),
                r.getObject("available_quantity",Long.class),r.getString("market_phase"),r.getString("vi_state"));
    }
    private Fill existing(String id, byte[] key) {
        return db.query("SELECT * FROM paper_fills WHERE account_id=? AND request_key=?",PaperTrading::fill,id,key)
                .stream().findFirst().orElse(null);
    }

    @Transactional(readOnly = true)
    public Fill lookup(String email,String id,String key) {
        return existing(account(email,id,false).id(),keyBytes(key));
    }
    @Transactional(readOnly = true)
    public List<Fill> history(String email,String id,int page) {
        if(page<0 || page>100000) throw new IllegalArgumentException("Invalid page");
        return db.query("SELECT * FROM paper_fills WHERE account_id=? ORDER BY fill_id DESC LIMIT 20 OFFSET ?",
                PaperTrading::fill,account(email,id,false).id(),page*20);
    }

    public record HistoryWindow(List<Fill> items, String nextCursor) {}

    @Transactional(readOnly = true)
    public HistoryWindow search(String email, String id, String symbol, Side side, java.time.LocalDate from,
                                java.time.LocalDate to, String cursor) {
        var accountId = account(email,id,false).id();
        if (symbol != null && !symbol.matches("[0-9]{6}") || from != null && to != null && from.isAfter(to))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_HISTORY_FILTER");
        var sql = new StringBuilder("SELECT * FROM paper_fills WHERE account_id=?");
        var args = new java.util.ArrayList<Object>();
        args.add(accountId);
        if (symbol != null) { sql.append(" AND symbol=?"); args.add(symbol); }
        if (side != null) { sql.append(" AND side=?"); args.add(side.name()); }
        var seoul = java.time.ZoneId.of("Asia/Seoul");
        if (from != null) { sql.append(" AND decided_at>=?"); args.add(from.atStartOfDay(seoul).toInstant().toEpochMilli()); }
        if (to != null) { sql.append(" AND decided_at<?"); args.add(to.plusDays(1).atStartOfDay(seoul).toInstant().toEpochMilli()); }
        if (cursor != null) {
            try {
                if (!cursor.matches("[0-9]{1,18}:[1-9][0-9]{0,18}")) throw new NumberFormatException();
                var parts = cursor.split(":");
                long time = Long.parseLong(parts[0]);
                sql.append(" AND (decided_at<? OR (decided_at=? AND fill_id<?))");
                args.add(time); args.add(time); args.add(Long.parseLong(parts[1]));
            } catch (NumberFormatException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_HISTORY_CURSOR");
            }
        }
        sql.append(" ORDER BY decided_at DESC,fill_id DESC LIMIT 21");
        var rows = db.query(sql.toString(), PaperTrading::fill, args.toArray());
        if (rows.size() <= 20) return new HistoryWindow(rows,null);
        var last = rows.get(19);
        return new HistoryWindow(List.copyOf(rows.subList(0,20)),last.executedAt()+":"+last.id());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Fill execute(String email,String id,String key,String symbol,Side side,Integer quantity) {
        var bytes = keyBytes(key);
        if (symbol==null || !symbol.matches("[0-9]{6}") || side==null || quantity==null || quantity<=0)
            throw new IllegalArgumentException("Invalid order");
        var row = account(email,id,true);
        var previous = existing(row.id(),bytes);
        if (previous!=null) {
            if (!previous.symbol().equals(symbol) || previous.side()!=side || previous.quantity()!=quantity)
                throw new ResponseStatusException(HttpStatus.CONFLICT,"IDEMPOTENCY_KEY_CONFLICT");
            return previous;
        }
        var authority = market.authority(symbol);
        if (authority==null || !eligible(symbol))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"SYMBOL_NOT_SUPPORTED");
        if(market.limitedSession() && (!market.approvedAccount(row.id()) || quantity!=1 ||
                db.queryForObject("SELECT COUNT(*) FROM paper_fills WHERE account_id=? AND generation=? AND side=?",
                        Integer.class,row.id(),market.connectionGeneration(),side.name())!=0))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"GATE_B_ORDER_LIMIT");
        var positions = db.query("""
                SELECT shares,cost_basis,realized FROM paper_positions WHERE account_id=? AND symbol=? FOR UPDATE
                """,(rs,n) -> new PaperLedger(row.cash(),rs.getInt("shares"),rs.getLong("cost_basis"),rs.getLong("realized")),
                row.id(),symbol);
        var ledger = positions.isEmpty() ? new PaperLedger(row.cash(),0,0,0) : positions.get(0);
        var quote = authority.quote(side);
        if (!quote.available()) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,quote.decision());
        var c = quote.candidate();
        if (!symbol.equals(c.code()) || c.side()!=side || !"KRX".equals(c.market()) || !c.usable())
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"QUOTE_MISMATCH");
        if (c.availableQuantity()==null || quantity>c.availableQuantity())
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"INSUFFICIENT_QUOTE_SIZE");
        long fee = 0L;
        var settlement = ledger.fill(side,quantity,c.price(),fee);
        if (market.multiOrderDenied(row.id(),symbol,side,quantity,c.generation(),db))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"MULTI_ORDER_LIMIT");
        var next = settlement.ledger();
        if (positions.isEmpty())
            db.update("INSERT INTO paper_positions(account_id,symbol,shares,cost_basis,realized) VALUES(?,?,?,?,?)",
                    row.id(),symbol,next.shares(),next.cost(),next.realized());
        else db.update("UPDATE paper_positions SET shares=?,cost_basis=?,realized=? WHERE account_id=? AND symbol=?",
                next.shares(),next.cost(),next.realized(),row.id(),symbol);
        if (PaperMarket.SYMBOL.equals(symbol))
            db.update("UPDATE paper_accounts SET cash=?, shares=?, cost_basis=?, realized=? WHERE account_id=?",
                    next.cash(),next.shares(),next.cost(),next.realized(),row.id());
        else db.update("UPDATE paper_accounts SET cash=? WHERE account_id=?",next.cash(),row.id());
        db.update("""
                INSERT INTO paper_fills(account_id,request_key,symbol,side,quantity,price,gross,fee,disposed_cost,
                   realized_delta,price_source,generation,state_version,source_time,received_at,decided_at,
                   execution_policy,feed_environment,available_quantity,market_phase,vi_state)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,row.id(),bytes,symbol,side.name(),quantity,c.price(),settlement.gross(),fee,settlement.disposedCost(),
                settlement.realizedDelta(),quote.source(),c.generation(),c.version(),c.sourceTime(),c.receivedAt(),quote.observedAt(),
                quote.policy().name(),c.environment(),c.availableQuantity(),quote.facts().phase(),quote.facts().vi());
        return existing(row.id(),bytes);
    }
}
