package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.*;
import jakarta.websocket.*;
import jakarta.websocket.server.ServerEndpoint;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.websocket.server.WsSci;
import java.io.IOException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

/** Local synthetic broker for the optional review profile. No external sockets or credential reads. */
public class CatalogWireServer implements AutoCloseable {
    static LocalDate lastFixtureTradingDay(LocalDate day) {
        while (day.getDayOfWeek().getValue() > 5) day=day.minusDays(1);
        return day;
    }

    static final ObjectMapper JSON=new ObjectMapper();
    static final ZoneId SEOUL=ZoneId.of("Asia/Seoul");
    static final DateTimeFormatter DAY=DateTimeFormatter.BASIC_ISO_DATE,TIME=DateTimeFormatter.ofPattern("HHmmss");
    static final ConcurrentMap<String,java.util.concurrent.atomic.LongAdder> counts=new ConcurrentHashMap<>();
    static final Set<Session> sockets=ConcurrentHashMap.newKeySet();
    static final Set<String> denied=ConcurrentHashMap.newKeySet();
    static void count(String kind){counts.computeIfAbsent(kind,k->new java.util.concurrent.atomic.LongAdder()).increment();}
    private final Tomcat server=new Tomcat();
    public void start() throws Exception {
        var base=java.nio.file.Files.createTempDirectory("catalog-wire");
        server.setBaseDir(base.toString());server.setPort(19044);
        server.getConnector().setProperty("address","127.0.0.1");
        var context=server.addContext("",base.toString());
        context.addServletContainerInitializer(new WsSci(),Set.of(Ticks.class));
        Tomcat.addServlet(context,"fixture-default",new HttpServlet(){});
        context.addServletMappingDecoded("/","fixture-default");
        Tomcat.addServlet(context,"quotes",new Quotes());context.addServletMappingDecoded("/fixture/*","quotes");
        server.start();
    }
    @Override public void close() throws Exception {server.stop();server.destroy();}
    static int price(String code) {return 10000+Integer.parseInt(code)%9000;}
    static class Quotes extends HttpServlet {
        @Override protected void service(HttpServletRequest req,HttpServletResponse res) throws IOException {
            String path=req.getPathInfo(),code=req.getParameter("FID_INPUT_ISCD");
            if (Set.of("/deny","/allow").contains(path) && "POST".equals(req.getMethod())
                    && Set.of("005930","000660").contains(code)) {
                if ("/deny".equals(path)) denied.add(code); else denied.remove(code);
                res.setStatus(204); return;
            }
            if ("/disconnect".equals(path) && "POST".equals(req.getMethod())) {
                for (var socket:Set.copyOf(sockets)) socket.close();
                res.setStatus(204);return;
            }
            if ("/counts".equals(path)){JSON.writeValue(res.getOutputStream(),counts);return;}
            count(path.substring(path.lastIndexOf('/')+1));
            var data=new LinkedHashMap<String,Object>();data.put("rt_cd","0");
            var now=ZonedDateTime.now(SEOUL);
            if(path.endsWith("/tokenP")){
                data.put("access_token","fixture-token");data.put("expires_in",3600);
                data.put("access_token_token_expired",now.plusHours(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            }else if(path.endsWith("/Approval"))data.put("approval_key","fixture-approval");
            else if(path.endsWith("/inquire-index-price")) {
                data.put("output",Map.of("bstp_nmix_prpr","1234.56","bstp_nmix_prdy_vrss","-2.34","bstp_nmix_prdy_ctrt","-0.19","prdy_vrss_sign","5"));
            } else if(path.endsWith("/inquire-index-category-price")) {
                data.put("output2",List.of("0013","0021","0009","0018","0005").stream()
                    .map(id->Map.of("bstp_cls_code",id,"bstp_nmix_prpr","200.13","bstp_nmix_prdy_vrss","1.23","bstp_nmix_prdy_ctrt","0.62","prdy_vrss_sign","2")).toList());
            } else{
                if(code==null||!code.matches("[0-9]{6}")){res.sendError(400);return;}
                int p=price(code);
                if(path.endsWith("/inquire-price"))
                    data.put("output",Map.of("stck_shrn_iscd",code,"stck_prpr",p,"stck_oprc",p-2,"stck_hgpr",p+20,
                        "stck_lwpr",p-10,"prdy_vrss",2,"prdy_ctrt","0.02","acml_vol",1500,"frgn_hldn_qty",code.equals("005930")?100:225,"lstn_stcn",1000));
                else if(path.endsWith("/inquire-asking-price-exp-ccn")){
                    var book=new HashMap<String,Object>();
                    for(int i=1;i<=10;i++){book.put("askp"+i,p+i);book.put("bidp"+i,p-i);
                        book.put("askp_rsqn"+i,10+i);book.put("bidp_rsqn"+i,20+i);}
                    data.put("output1",book);
                }else{
                    boolean daily=path.endsWith("/inquire-daily-itemchartprice");
                    var rows=new ArrayList<Map<String,Object>>();
                    LocalDate date=daily?lastFixtureTradingDay(LocalDate.parse(req.getParameter("FID_INPUT_DATE_2"),DAY)):now.toLocalDate();
                    LocalTime time=daily?LocalTime.NOON:LocalTime.parse(req.getParameter("FID_INPUT_HOUR_1"),TIME);
                    for(int i=0;i<(daily?100:30);i++){
                        int close=p+(i%9);
                        rows.add(Map.of("stck_bsop_date",date.format(DAY),"stck_cntg_hour",time.format(TIME),
                            "stck_oprc",p,"stck_hgpr",p+10,"stck_lwpr",p-1,daily?"stck_clpr":"stck_prpr",close,daily?"acml_vol":"cntg_vol",100+i));
                        if(daily){date=lastFixtureTradingDay(date.minusDays(1));}else time=time.minusMinutes(1);
                    }
                    data.put("output2",rows);
                }
            }
            res.setContentType("application/json");JSON.writeValue(res.getOutputStream(),data);
        }
    }
    @ServerEndpoint("/ticks")
    public static class Ticks {
        private final Set<String> channels=ConcurrentHashMap.newKeySet();
        private final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"fixture-tick");t.setDaemon(true);return t;});
        private int count;
        @OnOpen public void open(Session session){sockets.add(session);count("socketOpen");clock.scheduleWithFixedDelay(()->tick(session),250,300,TimeUnit.MILLISECONDS);}
        @OnMessage public synchronized void command(Session session,String message)throws IOException{
            var req=JSON.readTree(message);var input=req.path("body").path("input");
            String tr=input.path("tr_id").asText(),code=input.path("tr_key").asText();
            if(!code.matches("[0-9]{6}")||!Set.of(MarketSubscriptions.TRADE,MarketSubscriptions.BOOK).contains(tr))return;
            boolean subscribe="1".equals(req.path("header").path("tr_type").asText());
            count(subscribe?"subscribe":"unsubscribe");
            if(subscribe)channels.add(code+"/"+tr);else channels.remove(code+"/"+tr);
            session.getBasicRemote().sendText(JSON.writeValueAsString(Map.of("header",Map.of("tr_id",tr,"tr_key",code),
                "body",Map.of("rt_cd","0","msg_cd",subscribe?"OPSP0000":"FIXTURE_RELEASE"))));
        }
        private synchronized void tick(Session session){
            try{
                var now=ZonedDateTime.now(SEOUL);count++;
                for(String key:channels){
                    String[] fields=key.split("/");String code=fields[0],tr=fields[1];boolean trade=tr.equals(MarketSubscriptions.TRADE);
                    var v=new String[trade?46:59];Arrays.fill(v,"0");
                    v[0]=code;v[1]=now.format(TIME);int p=price(code);
                    if(trade){v[2]=String.valueOf(p+count%3);v[3]="2";v[4]="2";v[5]="0.02";v[12]="1";v[13]=String.valueOf(1500+count);v[33]=now.format(DateTimeFormatter.ofPattern("yyyyMMdd"));v[35]="N";}
                    else for(int i=0;i<10;i++){v[3+i]=String.valueOf(p+1+i);v[13+i]=String.valueOf(p-i);v[23+i]=String.valueOf(10+i+count%3);v[33+i]="20";}
                    count(tr);session.getBasicRemote().sendText("0|"+tr+"|001|"+String.join("^",v));
                }
            }catch(Exception e){clock.shutdown();}
        }
        @OnClose public void closed(Session ignored){sockets.remove(ignored);count("socketClose");clock.shutdownNow();channels.clear();}
    }
}
