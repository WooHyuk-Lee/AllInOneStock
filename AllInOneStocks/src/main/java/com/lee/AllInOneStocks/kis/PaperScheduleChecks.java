package com.lee.AllInOneStocks.kis;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.dao.DataAccessException;
import java.time.LocalDate;
import java.sql.Timestamp;
import java.util.UUID;

/** A committed intent precedes every uncached, reviewed 040 request. No account or price data. */
@Repository
public class PaperScheduleChecks {
    public record Review(LocalDate day,String id,long epoch,boolean open) {}
    public record Ticket(String request,String environment,Review review) {}
    private record Attempt(long id,Timestamp started) {}
    private final JdbcTemplate db;

    private Long startupMaxId;
    // Single backend process. A later agreement may recover an interrupted previous process,
    // but cannot retire a physical request still in flight in this process.
    private synchronized long startupBoundary() {
        if(startupMaxId==null) startupMaxId=db.queryForObject(
                "SELECT COALESCE(MAX(check_id),0) FROM paper_schedule_checks",Long.class);
        return startupMaxId;
    }

    public PaperScheduleChecks(JdbcTemplate db) { this.db=db; }

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Ticket begin(String environment,Review review) {
        startupBoundary();
        var ticket=new Ticket(UUID.randomUUID().toString(),environment,review);
        db.update("""
                INSERT INTO paper_schedule_checks(request_id,environment,market,trade_day,review_id,review_epoch,reviewed_open)
                VALUES(?,?,'KRX',?,?,?,?)
                """,ticket.request(),environment,review.day(),review.id(),review.epoch(),review.open());
        return ticket;
    }

    @org.springframework.transaction.annotation.Transactional(propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void finish(Ticket ticket,boolean providerOpen) {
        var review=ticket.review();
        boolean matches=review.open()==providerOpen;
        // A duplicate completion or a superseded pending request has no authority.
        int changed=db.update("""
                UPDATE paper_schedule_checks SET outcome=?, observed_at=CURRENT_TIMESTAMP(6), resolved_by=NULL, resolved_at=NULL
                WHERE request_id=? AND environment=? AND market='KRX' AND trade_day=? AND review_id=?
                  AND reviewed_open=? AND review_epoch=? AND outcome='PENDING' AND (resolved_by IS NULL OR ?=FALSE)
                """,matches?"AGREED":"CONFLICT",ticket.request(),ticket.environment(),review.day(),review.id(),
                review.open(),review.epoch(),matches);
        if (!matches || changed!=1) return;
        var attempt=db.queryForObject("SELECT check_id,started_at FROM paper_schedule_checks WHERE request_id=?",
                (r,n)->new Attempt(r.getLong(1),r.getTimestamp(2)),ticket.request());
        // A crash before this update leaves older vetoes intact. Only a later physical check
        // on the same or a newer reviewed schedule can resolve a conflict it postdates.
        db.update("""
                UPDATE paper_schedule_checks SET resolved_by=?, resolved_at=CURRENT_TIMESTAMP(6)
                WHERE environment=? AND market='KRX' AND trade_day=? AND check_id<? AND resolved_by IS NULL
                  AND ((outcome='PENDING' AND (observed_at IS NOT NULL OR check_id<=?))
                       OR (outcome='CONFLICT' AND observed_at<?))
                  AND (review_epoch<? OR (review_epoch=? AND review_id=?))
                """,attempt.id(),ticket.environment(),review.day(),attempt.id(),startupBoundary(),attempt.started(),
                review.epoch(),review.epoch(),review.id());
    }

    // Mark a finished physical call with an unusable result. It still vetoes orders.
    public void endRequest(Ticket ticket) {
        db.update("""
                UPDATE paper_schedule_checks SET observed_at=CURRENT_TIMESTAMP(6)
                WHERE request_id=? AND outcome='PENDING' AND observed_at IS NULL
                """,ticket.request());
    }

    public record Decision(long checks,String denial) {
        public static Decision unverified(){return new Decision(-1,"SCHEDULE_UNVERIFIED");}
    }

    public Decision decision(String environment,Review review) {
        try {
            startupBoundary();
            return db.queryForObject("""
                    SELECT COUNT(*), MAX(CASE WHEN resolved_by IS NULL AND outcome='CONFLICT' THEN 2
                        WHEN resolved_by IS NULL AND outcome='PENDING' THEN 1 ELSE 0 END),
                        (SELECT review_id FROM paper_schedule_checks WHERE environment=? AND market='KRX'
                         AND trade_day=? AND outcome='AGREED' ORDER BY review_epoch DESC, check_id DESC LIMIT 1)
                    FROM paper_schedule_checks WHERE environment=? AND market='KRX' AND trade_day=?
                    """,(r,n)->new Decision(r.getLong(1),switch(r.getInt(2)){
                        case 2 -> "SCHEDULE_CONFLICT";
                        case 1 -> "CHECK_PENDING";
                        default -> r.getString(3)==null || review.id().equals(r.getString(3)) ? null : "SCHEDULE_UNVERIFIED";
                    }),environment,review.day(),environment,review.day());
        } catch (DataAccessException unavailable) {
            return Decision.unverified();
        }
    }
}
