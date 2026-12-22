package com.lee.AllInOneStocks.insights;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class InsightModels {
    private InsightModels() {}
    public enum Status { OK, STALE, NOT_CONFIGURED, UNAVAILABLE, UNSUPPORTED }
    public record Point(String period, BigDecimal value, boolean preliminary) {}
    public record Series(String indicatorId, String name, String country, String unit, String provider,
                         String seriesId, String sourceUrl, String description, String frequency,
                         Status status, String reason, String period, BigDecimal value, BigDecimal previous,
                         BigDecimal change, BigDecimal yearAgoChange, Instant releasedAt, Instant fetchedAt,
                         Instant lastAttemptAt, List<Point> history) {}
    public record Article(String newsId, String title, String publisher, Instant publishedAt,
                          String sourceUrl, String provider) {}
    public record News(String provider, String region, String topic, Status status, String reason,
                       Instant fetchedAt, List<Article> items) {}
}
