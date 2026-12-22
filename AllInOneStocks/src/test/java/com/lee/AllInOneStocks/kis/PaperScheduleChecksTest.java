package com.lee.AllInOneStocks.kis;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.*;

class PaperScheduleChecksTest {
    static JdbcTemplate database(){
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V5__paper_schedule_checks.sql")).execute(ds);
        return new JdbcTemplate(ds);
    }
    final JdbcTemplate db=database();
    final PaperScheduleChecks checks=new PaperScheduleChecks(db);
    final LocalDate day=LocalDate.of(2026,11,25);
    final PaperScheduleChecks.Review basis=new PaperScheduleChecks.Review(day,"review-1",100,true);
    String denial(){return checks.decision("SYNTHETIC",basis).denial();}
    PaperScheduleChecks.Ticket begin(){return checks.begin("SYNTHETIC",basis);}

    @Test void interruptedLookupRequiresNewAgreement(){
        begin();
        var restarted=new PaperScheduleChecks(db);
        assertThat(restarted.decision("SYNTHETIC",basis).denial()).isEqualTo("CHECK_PENDING");
        restarted.finish(restarted.begin("SYNTHETIC",basis),true);
        assertThat(denial()).isNull();
    }
    @Test void duplicatesCannotReconcileOrReopen(){
        var first=begin(); checks.finish(first,false);checks.finish(first,true);
        assertThat(denial()).isEqualTo("SCHEDULE_CONFLICT");
        var later=begin();checks.finish(later,true);checks.finish(first,false);checks.finish(later,true);
        assertThat(denial()).isNull();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM paper_schedule_checks WHERE resolved_by IS NOT NULL",Integer.class)).isOne();
    }
    @Test void anOverlappingAgreementCannotRetireAnInflightRequest(){
        var first=begin();checks.finish(begin(),true);
        assertThat(denial()).isEqualTo("CHECK_PENDING");
        checks.finish(first,false);
        assertThat(denial()).isEqualTo("SCHEDULE_CONFLICT");
    }
    @Test void earlierOrDifferentScopeAndReviewCannotResolve(){
        var stale=begin();checks.finish(begin(),false);
        checks.finish(stale,true);
        checks.finish(checks.begin("REAL",basis),true);
        checks.finish(checks.begin("SYNTHETIC",new PaperScheduleChecks.Review(day.plusDays(1),"next",101,true)),true);
        checks.finish(checks.begin("SYNTHETIC",new PaperScheduleChecks.Review(day,"older",99,true)),true);
        checks.finish(checks.begin("SYNTHETIC",new PaperScheduleChecks.Review(day,"different",100,true)),true);
        assertThat(denial()).isEqualTo("SCHEDULE_CONFLICT");
        assertThat(checks.decision("SYNTHETIC",new PaperScheduleChecks.Review(day.plusDays(1),"next",101,true)).denial()).isNull();
    }
    @Test void concurrentResultsFromOverlappingRequestsRequireFreshConfirmation() throws Exception {
        var old=begin();var newer=begin();
        var workers=Executors.newFixedThreadPool(2);var start=new CyclicBarrier(2);
        try {
            var a=workers.submit(()->{start.await(5,TimeUnit.SECONDS);checks.finish(old,false);return true;});
            var b=workers.submit(()->{start.await(5,TimeUnit.SECONDS);checks.finish(newer,true);return true;});
            assertThat(a.get(10,TimeUnit.SECONDS)&&b.get(10,TimeUnit.SECONDS)).isTrue();
        } finally {workers.shutdownNow();}
        assertThat(denial()).isEqualTo("SCHEDULE_CONFLICT");
        checks.finish(begin(),true);
        assertThat(denial()).isNull();
    }
    @Test void completedHolidayAgreementLeavesCalendarClosed(){
        var open=new KrxSessionPolicy(Map.of(day,KrxSessionPolicy.Day.regular()),checks);
        long now=day.atTime(10,0).atZone(KisBars.SEOUL).toInstant().toEpochMilli();
        // A later reviewed holiday and a newly completed 040 must agree.
        var initial=checks.begin("SYNTHETIC",basis);checks.finish(initial,false);
        var holiday=new KrxSessionPolicy(Map.of(day,KrxSessionPolicy.Day.holiday()),checks);
        var later=checks.begin("SYNTHETIC",new PaperScheduleChecks.Review(day,"holiday-reviewed",101,false));
        // This scenario requires a strictly later physical check, even on a coarse host clock.
        db.update("UPDATE paper_schedule_checks SET observed_at=? WHERE request_id=?",
                java.sql.Timestamp.valueOf(day.atTime(10,0)),initial.request());
        db.update("UPDATE paper_schedule_checks SET started_at=? WHERE request_id=?",
                java.sql.Timestamp.valueOf(day.atTime(10,0,1)),later.request());
        checks.finish(later,false);
        assertThat(denial()).isEqualTo("SCHEDULE_UNVERIFIED");
        assertThat(checks.decision("SYNTHETIC",new PaperScheduleChecks.Review(day,"holiday-reviewed",101,false)).denial()).isNull();
        assertThat(holiday.at(now)).isEqualTo(KrxSessionPolicy.Session.HOLIDAY);
        assertThat(open.at(now)).isEqualTo(KrxSessionPolicy.Session.CONTINUOUS);
    }
    @Test void failedRegistrationRequiresANewCompletedCheck(){
        var dayPolicy=new KrxSessionPolicy(Map.of(day,KrxSessionPolicy.Day.regular()),checks);
        long now=day.atTime(10,0).atZone(KisBars.SEOUL).toInstant().toEpochMilli();
        db.execute("ALTER TABLE paper_schedule_checks RENAME TO unavailable_checks");
        assertThatThrownBy(()->dayPolicy.beginCheck("REAL",now)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        db.execute("ALTER TABLE unavailable_checks RENAME TO paper_schedule_checks");
        assertThat(dayPolicy.scheduleDecision("REAL",now).denial()).isEqualTo("SCHEDULE_UNVERIFIED");
        var ticket=dayPolicy.beginCheck("REAL",now);
        dayPolicy.completeCheck(ticket,now,true);
        assertThat(dayPolicy.scheduleDecision("REAL",now).denial()).isNull();
    }

    @Test void storageFailureCannotBecomePermission(){
        var pending=begin();
        db.execute("ALTER TABLE paper_schedule_checks RENAME TO unavailable_checks");
        assertThat(denial()).isEqualTo("SCHEDULE_UNVERIFIED");
        assertThatThrownBy(this::begin).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->checks.finish(pending,true)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        db.execute("ALTER TABLE unavailable_checks RENAME TO paper_schedule_checks");
        assertThat(denial()).isEqualTo("CHECK_PENDING");
    }
}
