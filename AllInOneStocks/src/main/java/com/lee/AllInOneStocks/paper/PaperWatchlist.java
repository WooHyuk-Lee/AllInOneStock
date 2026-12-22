package com.lee.AllInOneStocks.paper;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/paper/watchlist")
@ConditionalOnProperty(name="service.surface", havingValue="PAPER", matchIfMissing=true)
public class PaperWatchlist {
    private final JdbcTemplate db;

    public PaperWatchlist(JdbcTemplate db) { this.db = db; }

    public record Entry(String code, String name, String market, boolean active) {}

    @GetMapping
    public List<Entry> list(Authentication user) {
        return db.query("""
            SELECT c.code,c.name,c.market,c.active FROM paper_watchlist w
            JOIN stock_catalog c ON c.isin=w.isin JOIN users u ON u.user_id=w.user_id
            WHERE u.email=? ORDER BY w.added_at DESC,w.isin
            """, (r,i) -> new Entry(r.getString(1), r.getString(2), r.getString(3), r.getBoolean(4)), user.getName());
    }

    @PutMapping("/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void add(Authentication user, @PathVariable String code) {
        var ids = db.queryForList("SELECT isin FROM stock_catalog WHERE code=? AND active=1 FOR SHARE", String.class, code);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "INACTIVE_OR_UNKNOWN_SYMBOL");
        db.update("""
            INSERT INTO paper_watchlist (user_id,isin)
            SELECT user_id,? FROM users WHERE email=?
            ON DUPLICATE KEY UPDATE added_at=paper_watchlist.added_at
            """, ids.get(0), user.getName());
    }

    @DeleteMapping("/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication user, @PathVariable String code) {
        db.update("""
            DELETE FROM paper_watchlist WHERE user_id=(SELECT user_id FROM users WHERE email=?)
            AND isin=(SELECT isin FROM stock_catalog WHERE code=?)
            """, user.getName(), code);
    }
}
