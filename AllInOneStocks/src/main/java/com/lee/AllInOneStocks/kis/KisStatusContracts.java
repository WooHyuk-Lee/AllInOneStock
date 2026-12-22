package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Pure decoders for a single successful KIS page. Neither method grants trading permission. */
public final class KisStatusContracts {
    private KisStatusContracts() {}
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HHmmss")
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);

    public static Optional<Boolean> openingDay(JsonNode page, LocalDate date) {
        String target = date.format(DateTimeFormatter.BASIC_ISO_DATE);
        Optional<Boolean> result = Optional.empty();
        for (var row : rows(page)) {
            if (!target.equals(row.path("bass_dt").textValue())) continue;
            if (result.isPresent()) throw new IllegalArgumentException("Ambiguous opening day");
            result = Optional.of(switch (row.path("opnd_yn").asText()) {
                case "Y" -> true;
                case "N" -> false;
                default -> throw new IllegalArgumentException("Unknown opening flag");
            });
        }
        return result;
    }

    public static java.util.Map<String,Boolean> dayFlags(JsonNode page,LocalDate day) {
        openingDay(page,day).orElseThrow(()->new IllegalArgumentException("Missing target date"));
        String target=day.format(DateTimeFormatter.BASIC_ISO_DATE);
        var flags=new java.util.LinkedHashMap<String,Boolean>();
        for(var row:rows(page)) if(target.equals(row.path("bass_dt").textValue())){
            for(String name:List.of("bzdy_yn","tr_day_yn","opnd_yn","sttl_day_yn")){
                String flag=row.path(name).asText();
                if(!flag.equals("Y")&&!flag.equals("N"))throw new IllegalArgumentException("Invalid date flag");
                flags.put(name,flag.equals("Y"));
            }
        }
        return java.util.Map.copyOf(flags);
    }

    public record ViEvent(String providerCode, LocalTime triggered, Optional<LocalTime> released) {}

    public static List<ViEvent> viHistory(JsonNode page, LocalDate date, String symbol) {
        if (!"005930".equals(symbol)) throw new IllegalArgumentException("Unsupported KRX symbol");
        String target = date.format(DateTimeFormatter.BASIC_ISO_DATE);
        var events = new ArrayList<ViEvent>();
        var identities=new java.util.HashSet<java.util.List<String>>();
        for (var row : rows(page)) {
            if (!symbol.equals(row.path("mksc_shrn_iscd").textValue())
                    || !target.equals(row.path("bsop_date").textValue()))
                throw new IllegalArgumentException("Unexpected VI row");
            try {
                LocalTime start = LocalTime.parse(row.path("cntg_vi_hour").asText(), CLOCK);
                String raw = row.path("vi_cncl_hour").asText("");
                var end = raw.isBlank() || raw.equals("000000") ? Optional.<LocalTime>empty()
                        : Optional.of(LocalTime.parse(raw,CLOCK));
                if (end.isPresent() && end.get().isBefore(start)) throw new IllegalArgumentException("Invalid VI interval");
                String code=row.path("vi_cls_code").textValue();
                if(code==null||code.isBlank()||!identities.add(List.of(code,start.toString())))
                    throw new IllegalArgumentException("Invalid or duplicate VI event");
                events.add(new ViEvent(code,start,end));
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("Invalid VI time");
            }
        }
        return List.copyOf(events);
    }

    private static List<JsonNode> rows(JsonNode page) {
        if (page == null || !"0".equals(page.path("rt_cd").textValue()))
            throw new IllegalArgumentException("Missing successful KIS result");
        var output = page.path("output");
        if (output.isObject()) return List.of(output);
        if (!output.isArray()) throw new IllegalArgumentException("Missing KIS output");
        var result = new ArrayList<JsonNode>();
        output.forEach(result::add);
        return result;
    }
}
