package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lee.AllInOneStocks.service.KisAuthService;
import com.sun.net.httpserver.*;
import javax.net.ssl.SSLContext;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import static com.lee.AllInOneStocks.kis.KisTransport.Operation.*;

/** Standalone test main loaded alongside the release JAR in a network-isolated container. */
public final class KisHttpsProbe {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Clock MARKET_CLOCK = Clock.fixed(Instant.parse("2026-11-30T02:00:00Z"), ZoneOffset.UTC);
    private static final String SYMBOL = "005930";
    private static final List<KisTransport.Operation> OPERATIONS = List.of(TOKEN, APPROVAL, PRICE, BOOK, HOLIDAY, VI_HISTORY);
    private static final Map<String,String> PRICE_QUERY = Map.of("FID_INPUT_ISCD",SYMBOL,"FID_COND_MRKT_DIV_CODE","J");
    private static Path sandbox;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void emit(Map<String,?> row) throws IOException {
        System.out.println("KIS_PROBE " + JSON.writeValueAsString(row));
    }

    private static final class Receiver implements AutoCloseable {
        final HttpsServer server;
        final List<String> paths = new CopyOnWriteArrayList<>();
        final List<Integer> ports = new CopyOnWriteArrayList<>();
        final List<Long> received = new CopyOnWriteArrayList<>();
        volatile String mode = "ok";
        Receiver(int port) throws Exception {
            server = HttpsServer.create(new InetSocketAddress("127.0.0.1",port), 4);
            server.setHttpsConfigurator(new HttpsConfigurator(SSLContext.getDefault()));
            server.createContext("/", this::respond);
            server.start();
        }
        int port() {return server.getAddress().getPort();}
        void respond(HttpExchange ex) throws IOException {
            try (ex) {
                String path = ex.getRequestURI().getPath();
                byte[] requestBody = ex.getRequestBody().readAllBytes();
                if (ex.getRequestMethod().equals("POST")) check(JSON.readTree(requestBody).has("grant_type"),"incomplete auth body");
                received.add(System.nanoTime());
                ports.add(ex.getRemoteAddress().getPort());
                paths.add(path);
                String fault = mode;
                // A hidden replay of the lost request would get a valid response.
                if (fault.equals("loss") && Collections.frequency(paths,path)==1) return;
                if (fault.equals("header-timeout")) Thread.sleep(6500);
                int status = fault.matches("[0-9]{3}") ? Integer.parseInt(fault) : 200;
                if (status==302) ex.getResponseHeaders().set("Location","/unexpected-redirect");
                if (status==401) ex.getResponseHeaders().set("WWW-Authenticate","Basic realm=\"fixture\"");
                if (status==407) ex.getResponseHeaders().set("Proxy-Authenticate","Basic realm=\"fixture\"");
                if (path.equals(HOLIDAY.path)) ex.getResponseHeaders().set("tr_cont","D");
                byte[] body = switch(fault) {
                    case "large" -> new byte[(1<<20)+1];
                    case "bad-json" -> new byte[]{'{'};
                    case "business" -> "{\"rt_cd\":\"1\"}".getBytes(StandardCharsets.US_ASCII);
                    default -> validBody(path);
                };
                if (fault.equals("partial")) ex.getResponseHeaders().set("Connection","close");
                ex.sendResponseHeaders(status, fault.equals("partial") ? body.length+100 : body.length);
                var stream=ex.getResponseBody();
                if (fault.equals("slow") || fault.equals("body-idle")) {
                    for (byte b:body) {
                        stream.write(b); stream.flush();
                        Thread.sleep(fault.equals("slow")?500:6500);
                    }
                } else stream.write(body);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        byte[] validBody(String path) throws IOException {
            String day=LocalDate.now(MARKET_CLOCK.withZone(KisBars.SEOUL)).format(DateTimeFormatter.BASIC_ISO_DATE);
            if(path.equals(TOKEN.path)) return JSON.writeValueAsBytes(Map.of("access_token","fixture","expires_in",3600,
                    "access_token_token_expired",LocalDateTime.now(MARKET_CLOCK.withZone(KisBars.SEOUL)).plusHours(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))));
            if(path.equals(APPROVAL.path)) return JSON.writeValueAsBytes(Map.of("approval_key","fixture"));
            if(path.equals(PRICE.path)) return JSON.writeValueAsBytes(Map.of("rt_cd","0","output",Map.of(
                    "stck_shrn_iscd",SYMBOL,"stck_prpr","100","acml_vol","12","stck_oprc","100","stck_hgpr","101","stck_lwpr","99","prdy_vrss","0","prdy_ctrt","0")));
            if(path.equals(BOOK.path)) {
                Map<String,String> book=new HashMap<>();
                for(int i=1;i<=10;i++) for(String prefix:List.of("askp","bidp","askp_rsqn","bidp_rsqn")) book.put(prefix+i,"100");
                return JSON.writeValueAsBytes(Map.of("rt_cd","0","output1",book));
            }
            var rows=path.equals(HOLIDAY.path)? List.of(Map.of("bass_dt",day,"bzdy_yn","Y","opnd_yn","Y","sttl_day_yn","Y","tr_day_yn","Y")):List.of();
            return JSON.writeValueAsBytes(Map.of("rt_cd","0","output",rows));
        }
        public void close(){server.stop(0);}
    }

    private static final class Session implements AutoCloseable {
        final KisHttpsWire https=new KisHttpsWire();
        final KisReadOnlyConfig cfg=new KisReadOnlyConfig();
        final List<Long> starts=new CopyOnWriteArrayList<>();
        final KisTransport t;
        final KisTransport.Wire adapter;
        final java.util.concurrent.atomic.AtomicLong advance = new java.util.concurrent.atomic.AtomicLong();
        final Clock clock = new Clock() {
            public ZoneId getZone(){return ZoneOffset.UTC;}
            public Clock withZone(ZoneId zone){return Clock.fixed(instant(),zone);}
            public Instant instant(){return MARKET_CLOCK.instant().plusMillis(advance.get());}
        };
        Session(int port) throws IOException {
            cfg.enabled=true; cfg.gateA=true; cfg.budget=4;
            cfg.key=cfg.secret="fixture"; cfg.gateDate=LocalDate.now(MARKET_CLOCK.withZone(KisBars.SEOUL)).toString();
            cfg.controlDir=Files.createTempDirectory(sandbox,"ledger").toString();
            cfg.gateSessionId=UUID.randomUUID().toString();
            adapter=(uri,method,headers,body)->{
                starts.add(System.nanoTime());
                URI local=new URI("https",null,"127.0.0.1",port,uri.getPath(),uri.getQuery(),null);
                return https.exchange(local,method,headers,body);
            };
            t=new KisTransport(cfg,JSON,adapter,clock);
        }
        void call(KisTransport.Operation op){
            if(op==TOKEN || op==APPROVAL) {
                t.call(op,Map.of(),Map.of("grant_type","client_credentials","appkey","fixture",
                        op==TOKEN?"appsecret":"secretkey","fixture"),null);
            } else {
                var q=op==HOLIDAY||op==VI_HISTORY?KisTransport.statusQuery(op,cfg.gateDate.replace("-","")):PRICE_QUERY;
                t.call(op,q,Map.of(),"fixture");
            }
        }
        String result(KisTransport.Operation op){
            try {call(op);return "OK";}catch(KisTransport.Failure e){return e.getMessage();}
        }
        int attempts(KisTransport.Operation op){return (int)((Map<?,?>)t.diagnostics().get("attempts")).getOrDefault(op,null);}
        public void close(){https.close();}
    }

    private static long minimumInterval(List<Long> times) {
        long min=Long.MAX_VALUE;
        for(int i=1;i<times.size();i++)min=Math.min(min,times.get(i)-times.get(i-1));
        return TimeUnit.NANOSECONDS.toMillis(min);
    }

    private static void lossOrError(String fault,KisTransport.Operation op,String expected) throws Exception {
        try(var server=new Receiver(0);var session=new Session(server.port())){
            server.mode=fault;
            long start=System.nanoTime();
            String actual=session.result(op);
            long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            String repeated=session.result(op);
            emit(Map.of("case",fault,"op",op,"attempts",session.attempts(op),"received",server.paths.size(),
                    "result",actual,"repeat",repeated,"elapsedMs",elapsed));
            check(actual.equals(expected),fault+" expected "+expected+" got "+actual);
            check(!repeated.equals("OK") && session.starts.size()==1 && session.attempts(op)==1 && server.paths.equals(List.of(op.path)),fault+" replay");
            if(fault.equals("slow"))check(elapsed>=9500 && elapsed<13000,"body deadline");
            if(fault.endsWith("timeout")||fault.equals("body-idle"))check(elapsed>=4500 && elapsed<7500,"read timeout");
        }
    }

    private static void healthy() throws Exception {
        try(var server=new Receiver(0);var s=new Session(server.port())){
            var auth=new KisAuthService(s.t,s.cfg,s.clock);
            var provider=new KisReadOnlyProvider(s.t,auth,s.cfg,s.clock);
            var calendar=new KrxSessionPolicy(Map.of(LocalDate.now(MARKET_CLOCK.withZone(KisBars.SEOUL)),KrxSessionPolicy.Day.regular()));
            var threads=Executors.newFixedThreadPool(4);
            try {
                var claims=new ArrayList<Future<String>>();
                for(int i=0;i<8;i++)claims.add(threads.submit(auth::getAccessToken));
                for(var claim:claims)check(claim.get().equals("fixture"),"singleflight");
            } finally {threads.shutdownNow();}
            for(int i=0;i<2;i++)check(auth.getApprovalKey().equals("fixture"),"approval cache");
            for(int i=0;i<2;i++)check(provider.snapshot(SYMBOL).get("status").equals("OK"),"snapshot cache");
            for(var op:List.of(HOLIDAY,VI_HISTORY))for(int i=0;i<2;i++)
                check(provider.marketCheck(op,calendar).get("format").equals("VALID"),"page cache");
            for(var op:OPERATIONS){
                check(s.attempts(op)==1 && Collections.frequency(server.paths,op.path)==1,"normal "+op);
                check(!s.result(op).equals("OK"),"budget "+op);
            }
            check(server.paths.size()==6 && s.starts.size()==6 && new HashSet<>(server.ports).size()==1,"pool reuse");
            long interval=minimumInterval(s.starts);
            check(interval>=1000,"send interval");
            emit(Map.of("case","normal-singleflight-cache","appAttempts",s.t.diagnostics().get("attempts"),
                    "serverReceived",server.paths.stream().map(path->OPERATIONS.stream().filter(op->op.path.equals(path)).findFirst().orElseThrow().name()).toList(),
                    "connections",1,"minStartMs",interval,"minReceiverMs",minimumInterval(server.received)));
        }
    }

    private static void recycledConnection() throws Exception {
        try(var first=new Receiver(0);var s=new Session(first.port())){
            int port=first.port();
            check(s.result(PRICE).equals("OK"),"initial connection");
            first.close(); // Server closes the pooled socket between two authorized operations.
            try(var next=new Receiver(port)){
                check(s.result(BOOK).equals("OK") && next.paths.equals(List.of(BOOK.path)),"replace idle connection");
                next.mode="loss";
                check(s.result(APPROVAL).equals("TRANSPORT_OUTCOME_UNKNOWN") && next.paths.equals(List.of(BOOK.path,APPROVAL.path)),"loss on reused socket");
                check(next.ports.get(0).equals(next.ports.get(1)),"fault must occur on reused connection");
                emit(Map.of("case","stale-idle-then-reused-loss","serverRequests",3,"appAttempts",s.starts.size(),"result","PASS"));
            }
        }
    }

    private static void ledgerAndSessionLimits() throws Exception {
        try(var server=new Receiver(0);var s=new Session(server.port())){
            s.cfg.budget=1;
            check(s.result(HOLIDAY).equals("OK"),"consume sole market request");
            check(s.result(PRICE).equals("REST_BUDGET"),"total cap");
            check(s.result(DAILY).equals("HISTORY_BUDGET_ZERO") && s.result(MINUTE).equals("HISTORY_BUDGET_ZERO"),"no history");
            // Another JVM with only the same local ledger. No keys or network route to KIS.
            var child = new ProcessBuilder(System.getProperty("java.home")+"/bin/java",
                    "-Dloader.path=/probe","-Dloader.main="+KisHttpsProbe.class.getName(),"-cp","/app/app.jar",
                    "org.springframework.boot.loader.launch.PropertiesLauncher","ledger-child",
                    Integer.toString(server.port()),s.cfg.controlDir,s.cfg.gateSessionId)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
            check(child.waitFor(15,TimeUnit.SECONDS) && child.exitValue()==0,"ledger restart");
            s.advance.set(600_001);
            check(s.result(PRICE).equals("SESSION_ENDED"),"ended session");
            check(server.paths.equals(List.of(HOLIDAY.path)),"unexpected market request");
            emit(Map.of("case","budgets-expiry-restarted-jvm","appStarts",s.starts.size(),"httpReceived",server.paths.size()));
        }
    }

    private static void restartCheck(String[] args) throws Exception {
        sandbox=Files.createTempDirectory("kis-restart-test");
        try(var s=new Session(Integer.parseInt(args[1]))){
            s.cfg.controlDir=args[2];
            s.cfg.gateSessionId=args[3];
            check(s.result(PRICE).equals("SESSION_LEDGER_BLOCKED"),"original session replay");
            s.cfg.gateSessionId=UUID.randomUUID().toString();
            check(s.result(HOLIDAY).equals("DAILY_LEDGER_BLOCKED"),"same-day 040 replay");
            check(s.starts.isEmpty(),"wire called on restart");
        }
    }

    private static void connectTimeout() throws Exception {
        // In the isolated Linux runner fill only this loopback listener's tiny accept queue.
        // Once a new TCP handshake times out, no TLS or HTTP request can reach a handler.
        var fillers=new ArrayList<Socket>();
        try(var listener=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));var s=new Session(listener.getLocalPort())){
            boolean saturated=false;
            for(int i=0;i<8&&!saturated;i++){
                var socket=new Socket();fillers.add(socket);
                try{socket.connect(listener.getLocalSocketAddress(),300);}catch(SocketTimeoutException expected){saturated=true;}
            }
            check(saturated,"loopback test backlog not saturated");
            String outcome=s.result(PRICE);
            emit(Map.of("case","connect-timeout","result",outcome,"appAttempts",s.attempts(PRICE),"httpReceived",0));
            check(outcome.equals("CONNECT_TIMEOUT") && s.attempts(PRICE)==1,"connect timeout");
        }finally{for(Socket socket:fillers)socket.close();}
    }

    public static void main(String[] args) throws Exception {
        if(args.length==4 && args[0].equals("ledger-child")){restartCheck(args);return;}
        sandbox=Files.createTempDirectory("kis-https-test");
        String store=sandbox.resolve("synthetic.p12").toString(),password=UUID.randomUUID().toString();
        int exit=new ProcessBuilder(System.getProperty("java.home")+"/bin/keytool","-genkeypair","-alias","loopback","-keyalg","EC",
                "-dname","CN=loopback","-ext","SAN=IP:127.0.0.1","-validity","1","-storetype","PKCS12",
                "-keystore",store,"-storepass",password).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
        check(exit==0,"local TLS fixture");
        for(String name:List.of("keyStore","trustStore")){
            System.setProperty("javax.net.ssl."+name,store);
            System.setProperty("javax.net.ssl."+name+"Password",password);
        }
        for(int i=0;i<2;i++)for(var op:OPERATIONS)lossOrError("loss",op,"TRANSPORT_OUTCOME_UNKNOWN");
        healthy();
        recycledConnection();
        for(String code:List.of("302","401","403","407","429","500","502","503","504")){
            String expected=switch(code){case "401","403"->"AUTH_FAILED";case "429"->"RATE_LIMITED";default->"HTTP_ERROR";};
            lossOrError(code,PRICE,expected);
        }
        for(var entry:Map.of("bad-json","INVALID_JSON","business","BUSINESS_ERROR","large","RESPONSE_TOO_LARGE",
                "header-timeout","READ_TIMEOUT","body-idle","READ_TIMEOUT","slow","BODY_DEADLINE").entrySet())
            lossOrError(entry.getKey(),PRICE,entry.getValue());
        // A truncated fixed-length response may terminate by EOF or by the socket inactivity deadline.
        lossOrError("partial",PRICE,"TRANSPORT_OUTCOME_UNKNOWN");
        ledgerAndSessionLimits();
        connectTimeout();
        emit(Map.of("suite","PASS","java",Runtime.version().toString(),"vendor",System.getProperty("java.vendor")));
    }
}
