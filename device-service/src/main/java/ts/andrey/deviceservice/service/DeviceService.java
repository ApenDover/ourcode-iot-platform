package ts.andrey.deviceservice.service;

import ts.andrey.dto.Device;
import ts.andrey.dto.DeviceCreateRequest;
import ts.andrey.dto.DeviceStatus;
import ts.andrey.dto.DeviceUpdateRequest;

import java.util.List;

public interface DeviceService {

    /**
     * Атомарно меняет версию и статус, если etag устройства равен expectedEtag и текущий статус
     * не равен forbiddenStatus. Новый etag = expectedEtag + 1.
     */
    Device updateVersion(String deviceId, Long expectedEtag, String version,
                         DeviceStatus newStatus, DeviceStatus forbiddenStatus);

    Device getDevice(String deviceId);

    List<Device> getDevice();

    Device createDevice(DeviceCreateRequest deviceCreateRequest);

    Device saveDevice(Device device);

    Device updateDevice(String deviceId, DeviceUpdateRequest deviceUpdateRequest);

    void deleteDevice(String deviceId);

}
