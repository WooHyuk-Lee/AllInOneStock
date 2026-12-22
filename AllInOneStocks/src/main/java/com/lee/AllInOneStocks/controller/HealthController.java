package com.lee.AllInOneStocks.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;

/** Minimal readiness signal. Never includes connection details or exception messages. */
@RestController
@RequiredArgsConstructor
public class HealthController {
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;

    @GetMapping("/api/health")
    public ResponseEntity<Map<String, String>> health() {
        try {
            if (!Integer.valueOf(1).equals(jdbc.queryForObject("SELECT 1", Integer.class)))
                throw new IllegalStateException("Database unavailable");
            redis.hasKey("READINESS:NON_SECRET_PROBE");
            return ResponseEntity.ok(Map.of("status", "UP"));
        } catch (Exception ignored) {
            return ResponseEntity.status(503).body(Map.of("status", "DOWN"));
        }
    }
}
