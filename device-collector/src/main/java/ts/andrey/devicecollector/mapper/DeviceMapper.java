package ts.andrey.devicecollector.mapper;

import com.nashkod.avro.Device;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import ts.andrey.devicecollector.data.entity.DeviceEntity;

import java.util.List;

@Mapper(componentModel = "spring")
public interface DeviceMapper {

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "version", ignore = true)
    @Mapping(target = "etag", ignore = true)
    DeviceEntity toDeviceEntity(Device device);

    // update — признак TECH-события, в БД не хранится; при обратном маппинге это обычное устройство
    @Mapping(target = "update", constant = "false")
    Device toDevice(DeviceEntity device);

    List<DeviceEntity> toDeviceEntityList(List<Device> device);

    List<Device> toDeviceList(List<DeviceEntity> saved);

}
