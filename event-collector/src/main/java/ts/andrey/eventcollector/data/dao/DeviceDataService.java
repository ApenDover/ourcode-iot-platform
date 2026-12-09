package ts.andrey.eventcollector.data.dao;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import ts.andrey.eventcollector.data.entity.DeviceEntity;
import ts.andrey.eventcollector.data.repository.DeviceReactRepository;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceDataService {

    /**
     * Порции ключей для SELECT ... IN: один IN на всю пачку (до max-poll-records id) — это
     * один тяжёлый запрос на координаторе Cassandra, рекомендуемый предел — десятки ключей.
     */
    private static final int LOOKUP_CHUNK_SIZE = 100;
    private static final int LOOKUP_CONCURRENCY = 8;

    private final DeviceReactRepository deviceReactRepository;

    @Observed(name = "cassandra-save-batch-devices")
    public void saveDeviceIds(List<DeviceEntity> devices) {
        if (CollectionUtils.isEmpty(devices)) {
            return;
        }
        final var fluxEvents = Flux.fromIterable(devices);
        deviceReactRepository.saveAll(fluxEvents)
                .then()
                .doOnSuccess(_ -> log.info("Сохранил Device в Cassandra: [{}]", devices.size()))
                .block();
    }

    @Observed(name = "cassandra-searching")
    public List<DeviceEntity> getUnsavedDeviceIds(List<DeviceEntity> devices) {
        if (CollectionUtils.isEmpty(devices)) {
            return Collections.emptyList();
        }
        final var ids = devices.stream()
                .map(DeviceEntity::getDeviceId)
                .distinct()
                .toList();

        log.info("Пытаюсь определить существование deviceId в cassandra [{}]", ids.size());

        final Set<String> savedIds = Flux.fromIterable(ids)
                .buffer(LOOKUP_CHUNK_SIZE)
                .flatMap(deviceReactRepository::findAllById, LOOKUP_CONCURRENCY)
                .map(DeviceEntity::getDeviceId)
                .collect(Collectors.toSet())
                .block();

        return devices.stream()
                .filter(device -> savedIds == null || !savedIds.contains(device.getDeviceId()))
                .toList();
    }

}
