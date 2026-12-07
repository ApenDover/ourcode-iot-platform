package ts.andrey.orchestrator.application.service;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ts.andrey.orchestrator.application.port.DeviceServicePort;
import ts.andrey.orchestrator.application.port.RouterManagerPort;
import ts.andrey.orchestrator.domain.exception.DeviceServiceRollbackException;
import ts.andrey.orchestrator.domain.exception.RouterManagerRollbackException;
import ts.andrey.orchestrator.dto.ApiV1DevicesDeviceIdVersionPost200Response;
import ts.andrey.orchestrator.dto.ApiV1DevicesDeviceIdVersionPostRequest;

import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class UpdateDeviceVersionUseCase {

    private final RouterManagerPort routerManagerPort;
    private final DeviceServicePort deviceServicePort;

    private static final String COMMAND = "UPDATE_VERSION";

    @Observed(name = "SagaUpdateDeviceVersion")
    public ApiV1DevicesDeviceIdVersionPost200Response updateDeviceVersion(
            String deviceId,
            ApiV1DevicesDeviceIdVersionPostRequest apiV1DevicesDeviceIdVersionPostRequest
    ) {
        final var device = deviceServicePort.getDevice(deviceId);
        final var etag = Objects.requireNonNullElse(device.getEtag(), 0L);
        final var deviceVersionResponse = deviceServicePort.updateDeviceVersion(
                deviceId,
                apiV1DevicesDeviceIdVersionPostRequest.getTargetVersion(),
                etag
        );

        final String commandId;
        try {
            commandId = routerManagerPort.sendCommand(
                    deviceId,
                    COMMAND,
                    apiV1DevicesDeviceIdVersionPostRequest.getTargetVersion()
            );
        } catch (Exception ex) {
            log.error("UpdateDeviceVersion fail, запускаю компенсацию: {}", ex.getMessage(), ex);
            compensate(deviceId, device.getVersion(), etag + 1, ex);
            throw new RouterManagerRollbackException(ex.getMessage(), ex);
        }

        final var result = new ApiV1DevicesDeviceIdVersionPost200Response();
        result.setDeviceId(deviceId);
        result.setPrevVersion(deviceVersionResponse.getPrevVersion());
        result.setTargetVersion(deviceVersionResponse.getTargetVersion());
        result.setCommandId(commandId);
        return result;
    }

    /**
     * Откат шага A. Если не удался и он, устройство остаётся в UPDATING — это отдельная ошибка,
     * которая требует ручного разбора, поэтому в ней сохраняется исходная причина.
     */
    private void compensate(String deviceId, String prevVersion, Long etag, Exception cause) {
        try {
            deviceServicePort.rollbackDeviceVersion(deviceId, prevVersion, etag);
        } catch (DeviceServiceRollbackException rollbackEx) {
            log.error("КОМПЕНСАЦИЯ НЕ УДАЛАСЬ: устройство {} осталось в UPDATING, нужен ручной rollback", deviceId,
                    rollbackEx);
            rollbackEx.addSuppressed(cause);
            throw rollbackEx;
        }
    }

}
