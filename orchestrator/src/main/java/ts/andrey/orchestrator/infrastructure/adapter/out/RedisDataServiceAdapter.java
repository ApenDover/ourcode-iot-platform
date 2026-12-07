package ts.andrey.orchestrator.infrastructure.adapter.out;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;
import ts.andrey.orchestrator.application.port.RedisDataServicePort;
import ts.andrey.orchestrator.domain.metrics.OrchestratorMetrics;
import ts.andrey.orchestrator.dto.ApiV1DevicesDeviceIdVersionPost200Response;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class RedisDataServiceAdapter implements RedisDataServicePort {

    private static final String LOCK_SUFFIX = ":lock";

    @Value("${orchestrator.redis.ttl-minutes}")
    private int ttlMinutes;

    @Value("${orchestrator.redis.lock-ttl-seconds:60}")
    private int lockTtlSeconds;

    private final RedisTemplate<String, ApiV1DevicesDeviceIdVersionPost200Response> redisTemplate;
    private final OrchestratorMetrics orchestratorMetrics;

    @Override
    @Observed(name = "RedisGet")
    public Optional<ApiV1DevicesDeviceIdVersionPost200Response> getResponse(String idempotentKey) {
        try {
            final var response = redisTemplate.opsForValue().get(idempotentKey);
            if (Objects.nonNull(response)) {
                log.info("Response найден в REDIS: {}", response);
            }
            return Optional.ofNullable(response);
        } catch (Exception e) {
            orchestratorMetrics.orchestratorRedisFailure();
            log.error("Redis недоступен", e);
        }
        return Optional.empty();
    }

    @Override
    @Observed(name = "RedisSave")
    public void saveResponse(String idempotentKey, ApiV1DevicesDeviceIdVersionPost200Response response) {
        try {
            redisTemplate.opsForValue()
                    .set(idempotentKey, response, ttl());
            orchestratorMetrics.orchestratorRedisSuccess();
        } catch (Exception e) {
            orchestratorMetrics.orchestratorRedisFailure();
            log.error("Redis недоступен", e);
        }
    }

    /**
     * При недоступном Redis запрос не блокируется (fail-open): идемпотентность деградирует,
     * а защиту от двойного запуска саги даёт etag и статус UPDATING в device-service.
     */
    @Override
    @Observed(name = "RedisReserve")
    public boolean tryReserve(String idempotentKey) {
        try {
            final var reserved = redisTemplate.opsForValue().setIfAbsent(
                    idempotentKey + LOCK_SUFFIX,
                    new ApiV1DevicesDeviceIdVersionPost200Response(),
                    Duration.ofSeconds(lockTtlSeconds)
            );
            return Boolean.TRUE.equals(reserved);
        } catch (Exception e) {
            orchestratorMetrics.orchestratorRedisFailure();
            log.error("Redis недоступен, выполняю запрос без блокировки идемпотентности", e);
            return true;
        }
    }

    @Override
    @Observed(name = "RedisRelease")
    public void release(String idempotentKey) {
        try {
            redisTemplate.delete(idempotentKey + LOCK_SUFFIX);
        } catch (Exception e) {
            orchestratorMetrics.orchestratorRedisFailure();
            log.error("Redis недоступен, блокировка снимется по TTL", e);
        }
    }

    private Duration ttl() {
        return Duration.ofMinutes(ttlMinutes);
    }

}
