package ts.andrey.devicecollector.data.dao;

import com.google.common.collect.Lists;
import com.nashkod.avro.Device;
import com.nashkod.avro.ErrorSource;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;
import ts.andrey.devicecollector.data.repository.DeviceBatchRepository;
import ts.andrey.devicecollector.mapper.DeviceMapper;
import ts.andrey.devicecollector.metrics.DeviceCollectorMetrics;
import ts.andrey.devicecollector.metrics.PostgresMetrics;
import ts.andrey.devicecollector.utils.ShardUtil;
import ts.andrey.iotcommon.service.KafkaProducer;
import ts.andrey.iotcommon.utils.MessageDltBuilder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeviceDataService {

    @Value("${app.shardingSphere.shardCount}")
    private Integer shardCount;

    @Value("${app.postgres.batch-size:300}")
    private int batchSize;

    @Value("${spring.application.name}")
    private String app;

    private final DeviceMapper deviceMapper;
    private final PostgresMetrics postgresMetrics;
    private final DeviceCollectorMetrics globalKafkaMetrics;
    private final KafkaProducer kafkaDltProducerImpl;
    private final DeviceBatchRepository deviceBatchRepository;

    @Observed(name = "DeviceDbBatchUpsert")
    @Retryable(
            retryFor = DataAccessException.class,
            // ошибки целостности детерминированы: повтор даст тот же результат, сразу в DLT
            noRetryFor = DataIntegrityViolationException.class,
            maxAttemptsExpression = "${app.postgres.retry.max-attempts:2}",
            backoff = @Backoff(
                    delayExpression = "${app.postgres.retry.initial-delay:1000}",
                    multiplierExpression = "${app.postgres.retry.multiplier:5}",
                    random = true
            )
    )
    public void batchUpsert(List<Device> devices) {
        final var unique = mergeByDeviceId(devices);
        final var completed = unique.stream().filter(Device::getUpdate).toList();
        final var regular = unique.stream().filter(device -> !device.getUpdate()).toList();
        upsert(regular, false);
        upsert(completed, true);
    }

    private void upsert(List<Device> devices, boolean completeUpdate) {
        final var deviceEntities = deviceMapper.toDeviceEntityList(devices);
        deviceEntities.forEach(e -> e.setId(UUID.randomUUID()));
        Lists.partition(deviceEntities, batchSize)
                .forEach(part -> {
                    try {
                        deviceBatchRepository.batchUpsert(part, completeUpdate);
                    } catch (Exception e) {
                        globalKafkaMetrics.incrementError();
                        log.error("Ошибка при обработке батча:", e);
                        throw e;
                    }
                });
    }

    /**
     * Один device_id — одна строка в INSERT ... ON CONFLICT, иначе Postgres отклонит весь запрос.
     * Берём последнее по порядку значение, но флаг update сохраняем, если он был хоть у одной записи:
     * иначе TECH-сигнал завершения саги потеряется за следующим обычным событием.
     */
    static List<Device> mergeByDeviceId(List<Device> devices) {
        final var merged = new LinkedHashMap<String, Device>();
        for (Device device : devices) {
            if (device == null || device.getDeviceId() == null) {
                continue;
            }
            final var previous = merged.get(device.getDeviceId());
            final var update = device.getUpdate() || (previous != null && previous.getUpdate());
            final var copy = Device.newBuilder(device).setUpdate(update).build();
            merged.remove(device.getDeviceId());
            merged.put(device.getDeviceId(), copy);
        }
        return new ArrayList<>(merged.values());
    }

    @Recover
    public void recover(DataAccessException e, List<Device> devices) {
        log.error("После нескольких попыток не удалось сохранить устройства в postgres, отправляем в DLT", e);
        final var errorMessages = devices.stream()
                .map(device -> {
                    final var shard = ShardUtil.getShardNameByString(device.getDeviceId(), shardCount);
                    postgresMetrics.incrementError(shard);
                    globalKafkaMetrics.incrementDltMessage();
                    return MessageDltBuilder.getMessage(device, e, ErrorSource.DEVICE_COLLECTOR);
                }).toList();
        kafkaDltProducerImpl.send(errorMessages);
    }

}
