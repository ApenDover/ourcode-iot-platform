package ts.andrey.orchestrator.application.port;

import ts.andrey.orchestrator.dto.ApiV1DevicesDeviceIdVersionPost200Response;

import java.util.Optional;

public interface RedisDataServicePort {

    Optional<ApiV1DevicesDeviceIdVersionPost200Response> getResponse(String idempotentKey);

    void saveResponse(String idempotentKey, ApiV1DevicesDeviceIdVersionPost200Response response);

    /**
     * Атомарно (SET NX) занимает ключ на время выполнения запроса.
     *
     * @return false, если ключ уже занят другим запросом
     */
    boolean tryReserve(String idempotentKey);

    void release(String idempotentKey);

}
