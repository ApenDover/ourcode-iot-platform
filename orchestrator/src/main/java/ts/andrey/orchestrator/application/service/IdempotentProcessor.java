package ts.andrey.orchestrator.application.service;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ts.andrey.orchestrator.application.port.RedisDataServicePort;
import ts.andrey.orchestrator.domain.exception.IdempotencyConflictException;
import ts.andrey.orchestrator.dto.ApiV1DevicesDeviceIdVersionPost200Response;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Идемпотентность саги обновления версии.
 * Ключ клиента действует в пределах одного устройства: один и тот же ключ для разных deviceId — разные запросы.
 */
@Component
@RequiredArgsConstructor
public class IdempotentProcessor {

    private static final String KEY_PREFIX = "idempotency:update-version:";

    @Value("${orchestrator.redis.enabled}")
    private Boolean enabled;

    private final RedisDataServicePort redisDataServicePort;

    @Observed(name = "RedisIdempotentExecute")
    public ApiV1DevicesDeviceIdVersionPost200Response execute(
            String deviceId,
            String idempotencyKey,
            Supplier<ApiV1DevicesDeviceIdVersionPost200Response> action
    ) {
        if (!BooleanUtils.toBoolean(enabled) || StringUtils.isBlank(idempotencyKey)) {
            return action.get();
        }
        final var key = KEY_PREFIX + deviceId + ":" + idempotencyKey;

        final Optional<ApiV1DevicesDeviceIdVersionPost200Response> cached = redisDataServicePort.getResponse(key);
        if (cached.isPresent()) {
            return cached.get();
        }
        if (!redisDataServicePort.tryReserve(key)) {
            throw new IdempotencyConflictException(
                    "Запрос с ключом идемпотентности [" + idempotencyKey + "] уже выполняется");
        }
        try {
            final var response = action.get();
            redisDataServicePort.saveResponse(key, response);
            return response;
        } finally {
            redisDataServicePort.release(key);
        }
    }

}
