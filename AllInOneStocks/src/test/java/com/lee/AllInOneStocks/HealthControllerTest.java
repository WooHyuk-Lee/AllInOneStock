package com.lee.AllInOneStocks;

import com.lee.AllInOneStocks.controller.HealthController;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class HealthControllerTest {
    @Test void healthyDependenciesReturnOnlyStatus() {
        var jdbc = mock(JdbcTemplate.class);
        var redis = mock(StringRedisTemplate.class);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        var response = new HealthController(jdbc, redis).health();
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).containsOnlyKeys("status").containsEntry("status", "UP");
        verify(redis).hasKey("READINESS:NON_SECRET_PROBE");
    }

    @Test void connectionErrorDoesNotExposeDiagnosticSecrets() {
        var jdbc = mock(JdbcTemplate.class);
        var redis = mock(StringRedisTemplate.class);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1);
        when(redis.hasKey(anyString())).thenThrow(new IllegalStateException("private-connection-detail"));
        var response = new HealthController(jdbc, redis).health();
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getBody()).containsOnlyKeys("status").containsEntry("status", "DOWN");
    }
}
