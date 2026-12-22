package com.lee.AllInOneStocks.kis;

import org.springframework.stereotype.Component;
import java.time.*;
import java.util.*;

/** Explicit reviewed calendar input, never a weekday/clock heuristic for permission. */
@Component
public class KrxSessionPolicy {
    public enum Session { UNKNOWN_DAY, HOLIDAY, PRE_OPEN, OPENING_AUCTION, CONTINUOUS, CLOSING_AUCTION, CLOSED }
    public record Day(boolean open, LocalTime auction, LocalTime continuous, LocalTime closing, LocalTime end) {
        public Day {
            if (open && (auction == null || continuous == null || closing == null || end == null
                    || !auction.isBefore(continuous) || !continuous.isBefore(closing) || !closing.isBefore(end)))
                throw new IllegalArgumentException("Invalid reviewed schedule");
        }
        public static Day regular() { return new Day(true,LocalTime.of(8,30),LocalTime.of(9,0),LocalTime.of(15,20),LocalTime.of(15,30)); }
        public static Day holiday() { return new Day(false,null,null,null,null); }
    }
    private final Map<LocalDate,Day> calendar;
    private final ReviewedKrxDay review;
    private java.nio.file.Path calendarDirectory;
    private ReviewedKrxDay cachedReview;
    private long nextRead;

    // A directory may receive the next day's reviewed JSON by atomic rename.
    // Missing or expired input is closed; running services never reuse yesterday's schedule.
    private synchronized ReviewedKrxDay reviewAt(Instant instant) {
        if (calendarDirectory==null) return review;
        var date=instant.atZone(KisBars.SEOUL).toLocalDate();
        if (instant.toEpochMilli()<nextRead && cachedReview!=null && cachedReview.date().equals(date)) return cachedReview;
        if (instant.toEpochMilli()<nextRead && cachedReview==null) return null;
        nextRead=instant.toEpochMilli()+1000;
        cachedReview=null;
        var file=calendarDirectory.resolve(date+".json");
        try {
            if (java.nio.file.Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS) && java.nio.file.Files.size(file)<=4096) {
                var entry=ReviewedKrxDay.load(file);
                if (date.equals(entry.date())) cachedReview=entry;
            }
        } catch(java.io.IOException | RuntimeException unavailable) {return null;}
        return cachedReview;
    }

    private PaperScheduleChecks checks;
    private record Scope(String environment,LocalDate day) {}
    private final java.util.concurrent.ConcurrentMap<Scope,String> storageFailures=new java.util.concurrent.ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public KrxSessionPolicy(@org.springframework.beans.factory.annotation.Value("${kis.readonly.reviewed-day-file:}") String file,
                            PaperScheduleChecks checks) {
        this(file);
        this.checks=Objects.requireNonNull(checks);
    }
    public KrxSessionPolicy(String file) {
        calendar = Map.of();
        ReviewedKrxDay loaded = null;
        if (!file.isBlank()) {
            try {
                var path=java.nio.file.Path.of(file);
                if (java.nio.file.Files.isDirectory(path,java.nio.file.LinkOption.NOFOLLOW_LINKS)) calendarDirectory=path;
                else loaded=ReviewedKrxDay.load(path);
            }
            catch (java.io.IOException | RuntimeException invalid) {
                org.slf4j.LoggerFactory.getLogger(KrxSessionPolicy.class).warn("Reviewed KRX day unavailable");
            }
        }
        review = loaded;
    }
    public KrxSessionPolicy() { this(Map.of()); }
    public KrxSessionPolicy(Map<LocalDate,Day> reviewedCalendar) { calendar=Map.copyOf(reviewedCalendar); review=null; }
    public KrxSessionPolicy(Map<LocalDate,Day> days,PaperScheduleChecks checks) {
        this(days);
        this.checks=Objects.requireNonNull(checks);
    }

    private PaperScheduleChecks.Review reviewed(long now) {
        var instant=Instant.ofEpochMilli(now);
        var date=instant.atZone(KisBars.SEOUL).toLocalDate();
        var review=reviewAt(instant);
        Day day=review==null ? calendar.get(date) : review.covers(instant) ? review.schedule() : null;
        if(day==null || at(now)==Session.UNKNOWN_DAY) return null;
        String material=review==null ? date+"|"+day : review.toString();
        String id=UUID.nameUUIDFromBytes(material.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return new PaperScheduleChecks.Review(date,id,review==null?0:review.reviewedAt().toEpochMilli(),day.open());
    }

    public PaperScheduleChecks.Ticket beginCheck(String environment,long now) {
        var basis=reviewed(now);
        // Standalone read-only diagnostic probes may lack a ledger. They cannot authorize a PAPER order.
        if(basis==null || checks==null) return null;
        var scope=new Scope(environment,basis.day());
        try {
            var ticket=checks.begin(environment,basis);
            storageFailures.computeIfPresent(scope,(k,v)->ticket.request());
            return ticket;
        } catch(RuntimeException failure) {
            storageFailures.put(scope,"RECHECK_REQUIRED");
            throw failure;
        }
    }
    public void completeCheck(PaperScheduleChecks.Ticket ticket,long now,boolean providerOpen) {
        if(ticket==null || !ticket.review().equals(reviewed(now))) return;
        var scope=new Scope(ticket.environment(),ticket.review().day());
        try {
            checks.finish(ticket,providerOpen);
            storageFailures.remove(scope,ticket.request());
        } catch(RuntimeException failure) {
            storageFailures.put(scope,"RECHECK_REQUIRED");
            throw failure;
        }
    }
    public void endCheck(PaperScheduleChecks.Ticket ticket) {
        if(ticket!=null)checks.endRequest(ticket);
    }

    public PaperScheduleChecks.Decision scheduleDecision(String environment,long now) {
        var basis=reviewed(now);
        return checks==null || basis==null || storageFailures.containsKey(new Scope(environment,basis.day()))
                ? PaperScheduleChecks.Decision.unverified() : checks.decision(environment,basis);
    }
    public Session at(long now) {
        var time=Instant.ofEpochMilli(now).atZone(KisBars.SEOUL);
        var review=reviewAt(time.toInstant());
        Day day=review == null ? calendar.get(time.toLocalDate()) : review.covers(time.toInstant()) ? review.schedule() : null;
        if(day==null)return Session.UNKNOWN_DAY;
        if(!day.open())return Session.HOLIDAY;
        LocalTime t=time.toLocalTime();
        if(t.isBefore(day.auction()))return Session.PRE_OPEN;
        if(t.isBefore(day.continuous()))return Session.OPENING_AUCTION;
        if(t.isBefore(day.closing()))return Session.CONTINUOUS;
        if(t.isBefore(day.end()))return Session.CLOSING_AUCTION;
        return Session.CLOSED;
    }
}
