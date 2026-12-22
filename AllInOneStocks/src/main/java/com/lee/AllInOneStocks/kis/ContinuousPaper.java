package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Separate, default-off service authority. All admissions use KST and a reconciled provider account. */
final class ContinuousPaper {
    record Binding(String registrationSeal,String container,String image,String jarSha256,String scope) {}
    record Day(LocalDate day,String registrationSeal,String priorWitness,String limitReference,
               boolean exclusive,boolean priorUsageReconciled,Instant checkedAt,Instant expiresAt,
               Map<String,Integer> caps,Map<String,Integer> accountRemaining,Map<String,Integer> used,Map<String,Long> lastAttempt,
               int spacingMillis,int authCooldownMillis) {
        void validate(Instant now,String seal) {
            URI reference=URI.create(limitReference);
            if (!"https".equals(reference.getScheme()) || !"apiportal.koreainvestment.com".equals(reference.getHost())
                    || reference.getUserInfo()!=null || reference.getPath().length()<2
                    || !registrationSeal.equals(seal) || !priorWitness.matches("[0-9a-f]{64}")
                    || !exclusive || !priorUsageReconciled || !day.equals(now.atZone(KisBars.SEOUL).toLocalDate())
                    || !day.equals(checkedAt.atZone(KisBars.SEOUL).toLocalDate()) || now.isBefore(checkedAt)
                    || !now.isBefore(expiresAt) || expiresAt.isAfter(day.plusDays(1).atStartOfDay(KisBars.SEOUL).toInstant())
                    || spacingMillis<1000 || authCooldownMillis<Math.max(60000,spacingMillis))
                throw denied("DAY_REVIEW_INVALID");
            for (Map<String,?> values:List.of(caps,accountRemaining,used,lastAttempt))
                if (!values.keySet().equals(ProviderDayBudget.KINDS)) throw denied("DAY_REVIEW_KINDS");
            for (String kind:ProviderDayBudget.KINDS) {
                int count=used.get(kind);
                long last=lastAttempt.get(kind);
                if (caps.get(kind)<=0 || count<0 || count>caps.get(kind) || (long)caps.get(kind)-count>accountRemaining.get(kind) || last<0 || last>checkedAt.toEpochMilli()
                        || count>0 && (last==0 || !day.equals(Instant.ofEpochMilli(last).atZone(KisBars.SEOUL).toLocalDate()))
                        || count==0 && last>=day.atStartOfDay(KisBars.SEOUL).toInstant().toEpochMilli())
                    throw denied("DAY_ACCOUNT_USAGE");
            }
        }
    }

    private final Path ledger,reviews;
    private final String seal,protectedAccount;
    private final Clock clock;
    private final JdbcTemplate db;
    private final KrxSessionPolicy calendar;
    private final ObjectMapper reader;
    private Day day;
    private ProviderDayBudget budget;
    private LocalDate blockedDay,generationDay;
    private String generation="";
    private long retryAt;
    private boolean closed;
    private String reason="DAY_REVIEW_REQUIRED";

    ContinuousPaper(Path ledger,Path reviews,String seal,String protectedAccount,Clock clock,JdbcTemplate db,
                    KrxSessionPolicy calendar,ObjectMapper reader) {
        this.ledger=ledger;this.reviews=reviews;this.seal=seal;this.protectedAccount=protectedAccount;
        this.clock=clock;this.db=db;this.calendar=calendar;this.reader=reader;
    }

    static ObjectMapper reader(ObjectMapper source) {
        return source.copy().findAndRegisterModules().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    static ContinuousPaper bind(Path ledger,Path origin,Path reviews,Path jar,KisReadOnlyConfig config,String image,
                                Clock clock,JdbcTemplate db,KrxSessionPolicy calendar,ObjectMapper mapper,String hostname) throws Exception {
        var reader=reader(mapper);
        Binding binding=reader.readValue(bytes(reviews.resolve("service-binding.json"),2048),Binding.class);
        byte[] sealed=bytes(origin.resolve("final-transfer.sealed"),32768);
        String seal=hash(sealed);
        var source=reader.readTree(sealed);
        var registered=reader.readValue(bytes(ledger.resolve("final-binding.json"),2048),PaperGateB.FinalBinding.class);
        var target=source.required("target");
        byte[] history=bytes(origin.resolve("final-control-export.json"),2*1024*1024);
        var exported=reader.readTree(history);
        if (!hash(history).equals(source.required("exportSha256").asText())
                || !"UNKNOWN".equals(exported.required("observationGaps").asText())
                || !exported.required("externalUsageReconciled").isBoolean() || !exported.required("externalUsageReconciled").asBoolean()
                || !source.required("sourceDb").asText().equals(new String(bytes(origin.resolve("mysql.uuid"),100),StandardCharsets.US_ASCII).strip())
                || !source.required("sourceDb").equals(exported.required("sourceDb"))
                || source.required("sourceDb").asText().equals(registered.mysqlUuid())
                || !exported.required("providerKeyHash").equals(target.required("providerKeyHash"))) throw denied("CONTINUOUS_ORIGIN");
        if (!binding.container().matches("[0-9a-f]{12}") || !binding.container().equals(hostname)
                || !seal.equals(binding.registrationSeal()) || !seal.equals(ProviderDayBudget.readDigest(origin.resolve("final-transfer.used")))
                || !source.required("exportSha256").asText().equals(ProviderDayBudget.readDigest(ledger.resolve("final-origin.sha256")))
                || !"aio-paper-final-06c".equals(registered.project())
                || !registered.project().equals(target.required("project").asText())
                || !registered.image().equals(target.required("image").asText())
                || !registered.jarSha256().equals(target.required("jarSha256").asText())
                || !registered.account().toString().equals(target.required("account").asText())
                || !registered.mysqlUuid().equals(target.required("mysqlUuid").asText())
                || !registered.mysqlUuid().equals(db.queryForObject("SELECT @@server_uuid",String.class))
                || !registered.mysqlUuid().equals(new String(bytes(ledger.resolve("mysql.uuid"),100),StandardCharsets.US_ASCII).strip())
                || !"allinone_demo".equals(db.queryForObject("SELECT DATABASE()",String.class))
                || db.queryForObject("SELECT COUNT(*) FROM paper_accounts WHERE account_id=?",Integer.class,registered.account().toString())!=1
                || !hash(config.key.getBytes(StandardCharsets.UTF_8)).equals(target.required("providerKeyHash").asText())
                || !"PERSONAL_LOCAL_DERIVED_FILLS".equals(binding.scope()) || !image.matches("sha256:[0-9a-f]{64}") || !image.equals(binding.image()))
            throw denied("CONTINUOUS_BINDING");
        try(var stream=Files.newInputStream(jar)){
            var digest=MessageDigest.getInstance("SHA-256");
            try(var input=new DigestInputStream(stream,digest)){input.transferTo(OutputStream.nullOutputStream());}
            if (!HexFormat.of().formatHex(digest.digest()).equals(binding.jarSha256())) throw denied("CONTINUOUS_RELEASE");
        }
        ProviderDayBudget.recoverWitness(db,ledger);
        return new ContinuousPaper(ledger,reviews,seal,registered.account().toString(),clock,db,calendar,reader);
    }

    synchronized boolean available() {
        if (closed) return false;
        Instant now=clock.instant();
        LocalDate today=now.atZone(KisBars.SEOUL).toLocalDate();
        if (!Files.notExists(ledger.resolve("continuous.stop")) || !Files.notExists(ledger.resolve("final-transfer.sealed"))
                || !Files.notExists(ledger.resolve("final-registration.pending")) || !Files.notExists(ledger.resolve("final-budget-review.pending"))) {
            generation="";blockedDay=today;reason="OPERATOR_STOP";return false;
        }
        if (today.equals(blockedDay)) return false;
        if (day!=null && today.equals(day.day()) && !now.isBefore(day.checkedAt()) && now.isBefore(day.expiresAt())) return true;
        generation="";day=null;budget=null;
        if (now.toEpochMilli()<retryAt) return false;
        retryAt=now.toEpochMilli()+5000;
        try {
            byte[] raw=bytes(reviews.resolve("usage-"+today+".json"),4096);
            Day next=reader.readValue(raw,Day.class);
            next.validate(now,seal);
            // A reviewed holiday may spend its own read allowance on requested history only.
            var session=calendar.at(now.toEpochMilli());
            if (session==KrxSessionPolicy.Session.UNKNOWN_DAY)
                throw denied("CALENDAR_UNAVAILABLE");
            budget=ProviderDayBudget.openReviewedDay(db,ledger,next,hash(raw));
            day=next;reason=null;return true;
        } catch(IOException|RuntimeException invalid) {
            reason="DAY_REVIEW_OR_LEDGER_UNVERIFIED";return false;
        }
    }
    KrxSessionPolicy.Session session(){return calendar.at(clock.millis());}
    synchronized boolean marketOpen() {
        return calendar.at(clock.millis())==KrxSessionPolicy.Session.CONTINUOUS && available();
    }
    synchronized void connection(String epoch) {
        generation="";generationDay=null;
        if (epoch!=null && !epoch.isEmpty() && marketOpen()) {generation=epoch;generationDay=day.day();}
    }
    synchronized boolean permits(String epoch) {
        return marketOpen() && day.day().equals(generationDay) && !generation.isEmpty() && generation.equals(epoch);
    }
    boolean allowsAccount(String account) {return account!=null && !protectedAccount.equals(account);}
    synchronized boolean orderAllowed(String account,String epoch) {
        if (!allowsAccount(account) || !permits(epoch)) return false;
        try {budget.verifyFinalWitness(ledger);}
        catch(RuntimeException invalid){generation="";blockedDay=day.day();reason="DAY_BUDGET_UNVERIFIED";return false;}
        return permits(epoch);
    }
    synchronized void reserve(String kind) {
        if (!available() || Set.of("REGISTER","CONNECT","APPROVAL").contains(kind) && !marketOpen()) throw denied("SERVICE_UNAVAILABLE");
        try {budget.reserve(kind,clock.millis());}
        catch(RuntimeException error) {
            if (!"DAY_RATE_LIMIT".equals(error.getMessage())) {blockedDay=day.day();generation="";reason="PROVIDER_BUDGET_BLOCKED";}
            throw error;
        }
    }
    synchronized int spacing(){return day==null?1000:day.spacingMillis();}
    synchronized int restLimit(){return day!=null && available()?day.caps().get("REST"):0;}
    synchronized String reason(){return reason;}
    synchronized void close(){closed=true;generation="";}
    private static IllegalStateException denied(String code){return new IllegalStateException(code);}
    static byte[] bytes(Path path,int limit) throws IOException {
        if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || Files.size(path)>limit) throw new IOException("Unavailable control file");
        return Files.readAllBytes(path);
    }
    static String hash(byte[] raw) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw));}
        catch(NoSuchAlgorithmException error){throw new IllegalStateException(error);}
    }
}
