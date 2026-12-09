package ts.andrey.eventcollector.service.impl;

import com.nashkod.avro.Device;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import ts.andrey.eventcollector.data.dao.DeviceDataService;
import ts.andrey.eventcollector.data.entity.DeviceEntity;
import ts.andrey.eventcollector.mapper.DeviceEventMapper;
import ts.andrey.eventcollector.service.DeduplicateService;
import ts.andrey.eventcollector.service.component.SimpleCache;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeduplicateServiceImpl implements DeduplicateService {

    private final DeviceDataService deviceDataService;
    private final SimpleCache simpleCache;
    private final DeviceEventMapper deviceEventMapper;

    /**
     * Ничего не сохраняет: id помечаются известными только после отправки в топик device
     * ({@link #markAsKnown}), иначе сбой отправки навсегда «спрячет» новое устройство.
     *
     * @return список device которых нет ни в simpleCache ни в cassandra
     */
    @Observed(name = "deduplicateService")
    public List<Device> getUniqueDevices(List<Device> devices) {

        // пустой id не может быть ключом в Cassandra — такие устройства отбрасываются сразу
        // Set, а не List: contains по списку на пачке в десятки тысяч событий — O(n·m)
        final Set<String> uncachedDeviceId = devices.stream()
                .filter(Objects::nonNull)
                .map(Device::getDeviceId)
                .filter(StringUtils::isNotEmpty)
                .filter(it -> !simpleCache.contains(it))
                .collect(Collectors.toSet());

        final var uncached = devices.stream()
                .filter(Objects::nonNull)
                .filter(it -> uncachedDeviceId.contains(it.getDeviceId()))
                .toList();

        final var deviceEntities = deviceEventMapper.deviceToEntityList(uncached);
        final var unsavedDevices = deviceDataService.getUnsavedDeviceIds(deviceEntities);

        final Set<String> unsavedDeviceIds = unsavedDevices.stream()
                .map(DeviceEntity::getDeviceId)
                .collect(Collectors.toSet());

        return uncached.stream()
                .filter(Objects::nonNull)
                .filter(device -> StringUtils.isNotEmpty(device.getDeviceId())
                        && unsavedDeviceIds.contains(device.getDeviceId()))
                .filter(distinctByKey(Device::getDeviceId))
                .toList();
    }

    @Observed(name = "deduplicateService-mark-known")
    public void markAsKnown(List<Device> devices) {
        deviceDataService.saveDeviceIds(deviceEventMapper.deviceToEntityList(devices));
    }

    public static <T> Predicate<T> distinctByKey(Function<? super T, ?> keyExtractor) {
        Set<Object> seen = ConcurrentHashMap.newKeySet();
        return t -> seen.add(keyExtractor.apply(t));
    }

}
