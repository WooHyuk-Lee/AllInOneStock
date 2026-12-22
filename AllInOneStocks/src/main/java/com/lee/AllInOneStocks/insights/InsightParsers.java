package com.lee.AllInOneStocks.insights;

import com.fasterxml.jackson.databind.*;
import org.jsoup.Jsoup;
import java.math.*;
import java.net.URI;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static com.lee.AllInOneStocks.insights.InsightModels.*;

public final class InsightParsers {
    private static final ObjectMapper JSON=new ObjectMapper();
    private InsightParsers() {}
    public static JsonNode json(String body) {
        try { JsonNode root=JSON.readTree(body); if(root==null||(!root.isObject()&&!root.isArray()))throw new IllegalArgumentException(); return root; } catch(Exception e) { throw new InsightHttp.Failure("INVALID_RESPONSE"); }
    }
    static BigDecimal number(String raw) {
        if(raw==null||!raw.matches("-?\\d{1,12}(\\.\\d{1,6})?"))return null;
        return new BigDecimal(raw);
    }
    public static List<Point> bls(String body,String id) {
        JsonNode root=json(body);
        if(!"REQUEST_SUCCEEDED".equals(root.path("status").asText()))throw new InsightHttp.Failure("PROVIDER_REJECTED");
        JsonNode series=root.path("Results").path("series");
        if(!series.isArray()||series.size()!=1||!id.equals(series.get(0).path("seriesID").asText()))throw new InsightHttp.Failure("INVALID_RESPONSE");
        TreeMap<String,Point> rows=new TreeMap<>();
        for(JsonNode n:series.get(0).path("data")) {
            String m=n.path("period").asText(),y=n.path("year").asText();
            if(!m.matches("M(0[1-9]|1[0-2])")||!y.matches("[12][0-9]{3}"))continue;
            String period=y+"-"+m.substring(1);BigDecimal v=number(n.path("value").asText());
            if(v==null||v.signum()<0)continue;
            boolean provisional=false;
            for(JsonNode f:n.path("footnotes")) if("P".equals(f.path("code").asText()))provisional=true;
            put(rows,new Point(period,v,provisional));
        }
        return List.copyOf(rows.values());
    }
    public static List<Point> bts(String body) {
        JsonNode root=json(body);if(!root.isArray()||root.size()>100)throw new InsightHttp.Failure("INVALID_RESPONSE");
        TreeMap<String,Point> rows=new TreeMap<>();
        for(JsonNode n:root) {
            String date=n.path("obs_date").asText();BigDecimal v=number(n.path("tsi_freight").asText());
            if(date.length()<10||v==null||v.signum()<0)continue;
            try { String period=YearMonth.from(LocalDate.parse(date.substring(0,10))).toString();put(rows,new Point(period,v,false)); }
            catch(DateTimeException e) { throw new InsightHttp.Failure("INVALID_RESPONSE"); }
        }
        return List.copyOf(rows.values());
    }
    public static List<Point> fred(String body) {
        JsonNode root=json(body);JsonNode data=root.path("observations");
        if(!data.isArray()||data.size()>1200)throw new InsightHttp.Failure("INVALID_RESPONSE");
        TreeMap<String,Point> rows=new TreeMap<>();
        for(JsonNode n:data) {
            BigDecimal v=number(n.path("value").asText());if(v==null)continue;
            try { put(rows,new Point(LocalDate.parse(n.path("date").asText()).toString(),v,false)); }
            catch(DateTimeException e) { throw new InsightHttp.Failure("INVALID_RESPONSE"); }
        }
        return List.copyOf(rows.values());
    }
    /** FRED dates label the observation month, not a publication or a daily price. */
    static List<Point> truckTonnage(String body) {
        var observations=fred(body);
        if(observations.size()>37)throw new InsightHttp.Failure("INVALID_RESPONSE");
        List<Point> result=new ArrayList<>();
        for(Point obs:observations) {
            LocalDate date=LocalDate.parse(obs.period());
            if(date.getDayOfMonth()!=1 || obs.value().signum()<0)
                throw new InsightHttp.Failure("INVALID_RESPONSE");
            result.add(new Point(YearMonth.from(date).toString(),obs.value(),false));
        }
        return List.copyOf(result);
    }
    static void put(Map<String,Point> rows,Point p) {
        Point old=rows.putIfAbsent(p.period(),p);
        if(old!=null && old.value().compareTo(p.value())!=0)throw new InsightHttp.Failure("CONFLICTING_OBSERVATIONS");
    }
    public static List<Point> monthlyChange(List<Point> levels) {
        List<Point> result=new ArrayList<>();
        for(int i=1;i<levels.size();i++) {
            Point a=levels.get(i-1),b=levels.get(i);
            if(YearMonth.parse(a.period()).plusMonths(1).equals(YearMonth.parse(b.period())))
                result.add(new Point(b.period(),b.value().subtract(a.value()),a.preliminary()||b.preliminary()));
        }
        return List.copyOf(result);
    }
    public static boolean validRange(Point lower,Point upper) {
        return lower.period().equals(upper.period())&&lower.value().compareTo(upper.value())<=0;
    }
    /** Latest dates must agree; validate every shared historical date, not only the last value. */
    public static void validateFredRange(List<Point> lower,List<Point> upper) {
        if(lower.isEmpty()||upper.isEmpty()||!validRange(lower.get(lower.size()-1),upper.get(upper.size()-1)))
            throw new InsightHttp.Failure("INCONSISTENT_RANGE");
        Map<String,Point> upperByDate=new HashMap<>();
        upper.forEach(p->upperByDate.put(p.period(),p));
        for(Point lo:lower) {
            Point hi=upperByDate.get(lo.period());
            if(hi!=null&&!validRange(lo,hi))throw new InsightHttp.Failure("INCONSISTENT_RANGE");
        }
    }
    /** Official ECOS metadata: 722Y001 / 0101000 / daily / annual percent. */
    public static List<Point> ecos(String body) {
        JsonNode root=json(body);
        if(root.has("RESULT")) {
            String code=root.path("RESULT").path("CODE").asText();
            throw new InsightHttp.Failure("INFO-100".equals(code)?"AUTH_FAILED":"INFO-200".equals(code)?"NO_DATA":"PROVIDER_REJECTED");
        }
        JsonNode data=root.path("StatisticSearch").path("row");
        if(!data.isArray()||data.size()>800)throw new InsightHttp.Failure("INVALID_RESPONSE");
        TreeMap<String,Point> rows=new TreeMap<>();
        for(JsonNode n:data) {
            if(!"722Y001".equals(n.path("STAT_CODE").asText()) || !"0101000".equals(n.path("ITEM_CODE1").asText())
                    || !"연%".equals(n.path("UNIT_NAME").asText()))throw new InsightHttp.Failure("INVALID_RESPONSE");
            BigDecimal value=number(n.path("DATA_VALUE").asText());
            if(value==null)continue;
            try { put(rows,new Point(LocalDate.parse(n.path("TIME").asText(),DateTimeFormatter.BASIC_ISO_DATE).toString(),value,false)); }
            catch(DateTimeException e){throw new InsightHttp.Failure("INVALID_RESPONSE");}
        }
        return List.copyOf(rows.values());
    }
    /** Inputs must be US quarter-end total market cap and same-quarter nominal GDP SAAR, both USD billion. */
    public static BigDecimal buffett(BigDecimal usCap,BigDecimal nominalGdpSaar,String capQuarter,String gdpQuarter) {
        if(usCap==null||nominalGdpSaar==null||usCap.signum()<0||nominalGdpSaar.signum()<=0||!capQuarter.matches("[12][0-9]{3}Q[1-4]")||!capQuarter.equals(gdpQuarter))throw new IllegalArgumentException("Comparable US quarter/units required");
        return usCap.multiply(BigDecimal.valueOf(100)).divide(nominalGdpSaar,4,RoundingMode.HALF_UP);
    }
    public static String text(String input) {
        String plain=Jsoup.parse(input).text().replaceAll("[\\p{Cc}\\p{Cf}]", " ");
        return plain.substring(0,Math.min(plain.length(),300));
    }
    public static String safeLink(String raw) {
        try {
            URI u=URI.create(raw);String h=u.getHost();
            if(!("https".equals(u.getScheme())||"http".equals(u.getScheme()))||h==null||u.getUserInfo()!=null||u.getPort()!=-1||!h.contains(".")
                ||h.matches("[0-9.]+")||h.contains(":")||h.endsWith(".localhost")||h.endsWith(".local")||h.endsWith(".internal")||raw.contains("\\"))return null;
            return u.toASCIIString();
        }catch(IllegalArgumentException e){return null;}
    }
    public static List<Article> naver(String body) {
        JsonNode items=json(body).path("items");if(!items.isArray()||items.size()>10)throw new InsightHttp.Failure("INVALID_RESPONSE");
        List<Article> result=new ArrayList<>();
        for(JsonNode n:items) {
            String link=safeLink(n.path("originallink").asText()),title=text(n.path("title").asText());
            if(link==null||title.isBlank())throw new InsightHttp.Failure("UNSAFE_NEWS_RESPONSE");
            try { result.add(new Article(UUID.nameUUIDFromBytes(link.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),title,null,
                ZonedDateTime.parse(n.path("pubDate").asText(),DateTimeFormatter.RFC_1123_DATE_TIME).toInstant(),link,"NAVER API HUB")); }
            catch(DateTimeException e){throw new InsightHttp.Failure("INVALID_RESPONSE");}
        }
        return List.copyOf(result);
    }
}
