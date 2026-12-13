package com.shafting.weighing.device.service;

import com.shafting.weighing.device.dto.RealtimeSnapshot;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
/** 将自动运行和通道动作的最新实时快照短暂缓存到 Redis，供工作页补读。 */
public class RealtimeStateStore {

    private static final Logger LOGGER = LoggerFactory.getLogger(RealtimeStateStore.class);
    private static final Duration SNAPSHOT_TTL = Duration.ofSeconds(10);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public RealtimeStateStore(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 以 realtime:run:{runId} 保存最新快照，10 秒未更新则自动失效。
     *
     * <p>Redis 临时不可用时只记录警告，SSE 和数据库原始采样继续运行。</p>
     */
    public void save(RealtimeSnapshot snapshot) {
        save("realtime:run:" + snapshot.runId(), snapshot);
    }

    /** 手动动作没有运行主键，按通道缓存最新一帧供工作页补读。 */
    public void savePoint(RealtimeSnapshot snapshot) {
        save("realtime:point:" + snapshot.pointCode(), snapshot);
    }

    private void save(String key, RealtimeSnapshot snapshot) {
        try {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(snapshot), SNAPSHOT_TTL);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("实时状态序列化失败", exception);
        } catch (RuntimeException exception) {
            LOGGER.warn("Redis 实时状态写入失败，SSE 推送继续运行: {}", exception.getMessage());
        }
    }

    /** 读取运行中的最新快照；缓存过期或暂不可用时返回空，由页面保留上一帧。 */
    public RealtimeSnapshot find(Long runId) {
        return findByKey("realtime:run:" + runId);
    }

    /** 读取通道最近 10 秒的传感器快照；无新值时返回空。 */
    public RealtimeSnapshot findPoint(String pointCode) {
        return findByKey("realtime:point:" + pointCode);
    }

    private RealtimeSnapshot findByKey(String key) {
        try {
            String json = redisTemplate.opsForValue().get(key);
            return json == null ? null : objectMapper.readValue(json, RealtimeSnapshot.class);
        } catch (JsonProcessingException exception) {
            LOGGER.warn("实时状态反序列化失败，缓存键：{}", key);
            return null;
        } catch (RuntimeException exception) {
            LOGGER.warn("Redis 实时状态读取失败，缓存键：{}", key);
            return null;
        }
    }
}
