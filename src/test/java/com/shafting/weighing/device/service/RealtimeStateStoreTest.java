package com.shafting.weighing.device.service;

import com.shafting.weighing.device.dto.RealtimeSnapshot;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.Test;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.Mock;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class RealtimeStateStoreTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Test
    void shouldCacheLatestSnapshotForTenSeconds() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        RealtimeStateStore store = new RealtimeStateStore(redisTemplate,
                JsonMapper.builder().addModule(new JavaTimeModule()).build());
        RealtimeSnapshot snapshot = new RealtimeSnapshot(7L, 3L, "TAIL_SHAFT", "RUNNING", "LIFTING",
                new BigDecimal("0.20"), 600,
                new BigDecimal("90.0"), Instant.EPOCH);

        store.save(snapshot);

        verify(valueOperations).set(eq("realtime:run:7"), contains("\"state\":\"RUNNING\""),
                eq(Duration.ofSeconds(10)));
    }

    @Test
    void shouldReadLatestSnapshotAndIgnoreMissingOrBrokenCache() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        RealtimeStateStore store = new RealtimeStateStore(redisTemplate,
                JsonMapper.builder().addModule(new JavaTimeModule()).build());
        when(valueOperations.get("realtime:run:7")).thenReturn("""
                {"runId":7,"taskId":3,"pointCode":"TAIL_SHAFT","state":"RUNNING",
                 "processStage":"LIFTING","displacementMm":0.20,"motorRpm":600,
                 "forceKn":90.0,"capturedAt":"2026-12-08T14:00:00Z"}
                """);
        when(valueOperations.get("realtime:run:8")).thenReturn(null);

        assertThat(store.find(7L).runId()).isEqualTo(7L);
        assertThat(store.find(7L).processStage()).isEqualTo("LIFTING");
        assertThat(store.find(8L)).isNull();
    }

    @Test
    void shouldCacheAndReadManualPointSnapshot() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        RealtimeStateStore store = new RealtimeStateStore(redisTemplate,
                JsonMapper.builder().addModule(new JavaTimeModule()).build());
        RealtimeSnapshot snapshot = new RealtimeSnapshot(null, null, "TAIL_SHAFT", "RUNNING", "LIFTING",
                new BigDecimal("0.20"), 800, new BigDecimal("12.3"), Instant.EPOCH);
        when(valueOperations.get("realtime:point:TAIL_SHAFT")).thenReturn("""
                {"runId":null,"taskId":null,"pointCode":"TAIL_SHAFT","state":"RUNNING",
                 "processStage":"LIFTING","displacementMm":0.20,"motorRpm":800,
                 "forceKn":12.3,"capturedAt":"1970-01-01T00:00:00Z"}
                """);

        store.savePoint(snapshot);

        verify(valueOperations).set(eq("realtime:point:TAIL_SHAFT"), contains("\"motorRpm\":800"),
                eq(Duration.ofSeconds(10)));
        assertThat(store.findPoint("TAIL_SHAFT").forceKn()).isEqualByComparingTo("12.3");
    }
}
