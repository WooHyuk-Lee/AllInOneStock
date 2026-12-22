package com.lee.AllInOneStocks.kis;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** One operator-reviewed KRX equity date. Loading a reference never opens a network connection. */
record ReviewedKrxDay(LocalDate date, KrxSessionPolicy.Day schedule, URI source, Instant reviewedAt, Instant expiresAt) {
    static ReviewedKrxDay load(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            var mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            return parse(mapper.readTree(input));
        }
    }

    static ReviewedKrxDay parse(JsonNode row) {
        if (row == null || !"KRX".equals(row.path("market").asText())) throw new IllegalArgumentException();
        URI source = URI.create(row.path("source").asText());
        String host = source.getHost();
        if (!"https".equals(source.getScheme()) || host == null || source.getUserInfo() != null
                || !(host.equals("krx.co.kr") || host.endsWith(".krx.co.kr"))
                || source.getPath().length() < 2) throw new IllegalArgumentException();
        LocalDate date = LocalDate.parse(row.path("bass_dt").asText(), DateTimeFormatter.BASIC_ISO_DATE);
        Instant checked = Instant.parse(row.path("reviewedAt").asText());
        Instant until = Instant.parse(row.path("expiresAt").asText());
        if (!checked.isBefore(until) || until.isAfter(date.plusDays(1).atStartOfDay(KisBars.SEOUL).toInstant()))
            throw new IllegalArgumentException();
        // opnd_yn is the opening-day flag. Business and settlement flags alone are insufficient.
        KrxSessionPolicy.Day schedule = switch (row.path("opnd_yn").asText()) {
            case "Y" -> new KrxSessionPolicy.Day(true, time(row,"auction"), time(row,"continuous"),
                    time(row,"closing"), time(row,"end"));
            case "N" -> {
                if (row.has("auction") || row.has("continuous") || row.has("closing") || row.has("end"))
                    throw new IllegalArgumentException();
                yield KrxSessionPolicy.Day.holiday();
            }
            default -> throw new IllegalArgumentException();
        };
        return new ReviewedKrxDay(date,schedule,source,checked,until);
    }

    private static LocalTime time(JsonNode row, String field) {
        return LocalTime.parse(row.path(field).asText());
    }

    boolean covers(Instant instant) {
        return instant.atZone(KisBars.SEOUL).toLocalDate().equals(date)
                && !instant.isBefore(reviewedAt) && instant.isBefore(expiresAt);
    }
}
