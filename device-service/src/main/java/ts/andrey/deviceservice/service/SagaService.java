package ts.andrey.deviceservice.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ts.andrey.deviceservice.exception.DeviceServiceException;
import ts.andrey.deviceservice.exception.ErrorExceptionMessages;
import ts.andrey.deviceservice.mapper.DeviceMapper;
import ts.andrey.dto.Device;
import ts.andrey.dto.DeviceStatus;
import ts.andrey.dto.DeviceVersionResponse;
import ts.andrey.dto.DeviceVersionRollbackRequest;
import ts.andrey.dto.DeviceVersionUpdateRequest;

import java.util.Objects;

/**
 * Шаги саги обновления версии. Предварительные проверки дают понятную ошибку,
 * а гарантию от гонок даёт условный UPDATE (etag + статус) в {@link DeviceService#updateVersion}.
 */
@Slf4j
@RequiredArgsConstructor
@Component
public class SagaService {

    private final DeviceService deviceCacheServiceImpl;
    private final DeviceMapper deviceMapper;

    public DeviceVersionResponse updateVersion(String deviceId, DeviceVersionUpdateRequest request) {
        final var actualDevice = deviceCacheServiceImpl.getDevice(deviceId);
        final var expectedEtag = checkEtag(request.getEtag(), actualDevice);
        if (DeviceStatus.UPDATING.equals(actualDevice.getStatus())) {
            throw new DeviceServiceException(ErrorExceptionMessages.DEVICE_UPDATE_IN_PROGRESS, deviceId);
        }
        final var updatedDevice = deviceCacheServiceImpl.updateVersion(deviceId,
                expectedEtag,
                request.getTargetVersion(),
                DeviceStatus.UPDATING,
                DeviceStatus.UPDATING);
        return deviceMapper.toUpdateVersionResponse(updatedDevice, actualDevice.getVersion());
    }

    public DeviceVersionResponse rollbackVersion(String deviceId, DeviceVersionRollbackRequest request) {
        final var actualDevice = deviceCacheServiceImpl.getDevice(deviceId);
        if (isRollbackAlreadyApplied(request, actualDevice)) {
            log.info("Откат устройства {} уже выполнен, повтор игнорируется", deviceId);
            return deviceMapper.toUpdateVersionResponse(actualDevice, actualDevice.getVersion());
        }
        final var expectedEtag = checkEtag(request.getEtag(), actualDevice);
        if (DeviceStatus.READY.equals(actualDevice.getStatus())) {
            throw new DeviceServiceException(ErrorExceptionMessages.DEVICE_ALREADY_READY, deviceId);
        }
        final var updatedDevice = deviceCacheServiceImpl.updateVersion(deviceId,
                expectedEtag,
                request.getRollbackVersion(),
                DeviceStatus.READY,
                DeviceStatus.READY);
        return deviceMapper.toUpdateVersionResponse(updatedDevice, actualDevice.getVersion());
    }

    /**
     * Откат уже применён, если устройство в READY с запрошенной версией и etag сдвинут ровно на один шаг.
     */
    private boolean isRollbackAlreadyApplied(DeviceVersionRollbackRequest request, Device actualDevice) {
        final var actualEtag = Objects.requireNonNullElse(actualDevice.getEtag(), 0L);
        return DeviceStatus.READY.equals(actualDevice.getStatus())
                && Objects.equals(request.getRollbackVersion(), actualDevice.getVersion())
                && request.getEtag() != null
                && actualEtag == request.getEtag() + 1;
    }

    private Long checkEtag(Long etagRequest, Device actualDevice) {
        final var actualEtag = Objects.requireNonNullElse(actualDevice.getEtag(), 0L);
        if (!Objects.equals(etagRequest, actualEtag)) {
            log.warn("Etag не совпал (request-etag: {}; real-etag: {})", etagRequest, actualEtag);
            throw new DeviceServiceException(ErrorExceptionMessages.ETAG_NOT_ACTUAL, etagRequest, actualEtag);
        }
        return actualEtag;
    }

}
