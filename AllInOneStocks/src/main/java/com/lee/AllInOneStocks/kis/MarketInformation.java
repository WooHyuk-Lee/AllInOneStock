package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Supplemental KRX information. These values never enter a financial feed. */
public final class MarketInformation {
    public static final Map<String,String> INDICES = Map.of("0001","코스피","1001","코스닥");
    private static final List<String> SECTORS = List.of("0013","0021","0009","0018","0005");
    private static final Map<String,String> NAMES = Map.of("0013","전기·전자","0021","금융","0009","제약","0018","건설","0005","음식료·담배");
    static final Map<String,String> SECTOR_QUERY = Map.of("FID_COND_MRKT_DIV_CODE","U","FID_INPUT_ISCD","0001",
            "FID_COND_SCR_DIV_CODE","20214","FID_MRKT_CLS_CODE","K","FID_BLNG_CLS_CODE","0");
    private MarketInformation() {}

    public record Index(String code,String name,BigDecimal points,BigDecimal change,BigDecimal rate,String status) {}
    public record Holding(String code,BigDecimal percent,String status,String basisDate,long observedAt) {}

    static Holding holding(JsonNode row,String code,long received) {
        if (!code.equals(row.path("stck_shrn_iscd").asText()))
            return new Holding(code,null,"UNVERIFIED_SYMBOL",null,received);
        String owned=row.path("frgn_hldn_qty").asText(""), listed=row.path("lstn_stcn").asText("");
        if (!owned.matches("[0-9]{1,18}") || !listed.matches("[0-9]{1,18}"))
            return new Holding(code,null,"UNAVAILABLE",null,received);
        var shares=new BigInteger(owned);
        var total=new BigInteger(listed);
        if (total.signum()==0 || shares.compareTo(total)>0) return new Holding(code,null,"INVALID",null,received);
        var ratio=new BigDecimal(shares).movePointRight(2).divide(new BigDecimal(total),2,RoundingMode.HALF_UP);
        // Both quantities must come from this symbol's one PRICE response. KIS gives no ownership as-of date.
        return new Holding(code,ratio,"SAME_SNAPSHOT",null,received);
    }

    private static BigDecimal decimal(JsonNode row,String key) {
        String value=row.path(key).asText("").strip();
        if (!value.matches("[+-]?[0-9]{1,12}(\\.[0-9]{1,6})?")) throw new IllegalArgumentException("Invalid index field");
        return new BigDecimal(value);
    }
    static Index index(JsonNode row,String code,String name) {
        if (row.has("bstp_cls_code") && !code.equals(row.path("bstp_cls_code").asText())) throw new IllegalArgumentException("Index mismatch");
        var points=decimal(row,"bstp_nmix_prpr");
        var change=decimal(row,"bstp_nmix_prdy_vrss");
        var rate=decimal(row,"bstp_nmix_prdy_ctrt");
        String sign=row.path("prdy_vrss_sign").asText();
        if (points.signum()<=0) throw new IllegalArgumentException("Nonpositive index");
        switch(sign) {
            case "1","2" -> {if (change.signum()<0 || rate.signum()<0) throw new IllegalArgumentException("Conflicting change");}
            case "3" -> {if (change.signum()!=0 || rate.signum()!=0) throw new IllegalArgumentException("Conflicting flat index");}
            case "4","5" -> {change=change.abs().negate();rate=rate.abs().negate();}
            default -> throw new IllegalArgumentException("Unknown change sign");
        }
        return new Index(code,name,points,change,rate,"OBSERVED");
    }
    static List<Index> sectors(JsonNode rows) {
        if (!rows.isArray()) throw new IllegalArgumentException("Missing industry data");
        var parsed=new LinkedHashMap<String,Index>();
        for (var row:rows) {
            String key=row.path("bstp_cls_code").asText();
            if (!NAMES.containsKey(key)) continue;
            Index item;
            try {item=index(row,key,NAMES.get(key));}
            catch (IllegalArgumentException ex) {item=missing(key,"INVALID");}
            if (parsed.put(key,item)!=null) throw new IllegalArgumentException("Duplicate sector");
        }
        var result=new ArrayList<Index>();
        for (String code:SECTORS) result.add(parsed.getOrDefault(code,missing(code,"UNAVAILABLE")));
        return List.copyOf(result);
    }
    private static Index missing(String key,String status) {return new Index(key,NAMES.get(key),null,null,null,status);}
}
