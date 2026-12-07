package ts.andrey.devicecollector.data.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ts.andrey.devicecollector.data.entity.DeviceEntity;
import ts.andrey.devicecollector.metrics.PostgresMetrics;
import ts.andrey.devicecollector.utils.ShardUtil;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Repository
@RequiredArgsConstructor
public class DeviceBatchRepository {

    private static final String READY_STATE = "READY";

    private static final String INSERT = """
            INSERT INTO public.t_device (id, device_id, device_type, created_at, meta, application, status, etag)
            VALUES %s
            ON CONFLICT (device_id) DO UPDATE SET
                device_type = EXCLUDED.device_type,
                meta        = EXCLUDED.meta,
                application = EXCLUDED.application%s
            """;

    /**
     * Только для TECH-событий (update=true): роутер выполнил команду, сага закрывается.
     * Обычное событие не должно сбрасывать UPDATING, иначе сага «закроется» до выполнения команды.
     */
    private static final String COMPLETE_UPDATE = ",\n    status      = EXCLUDED.status";

    @Value("${app.shardingSphere.shardCount}")
    private Integer shardCount;

    @Value("${spring.application.name}")
    private String appName;

    private final PostgresMetrics postgresMetrics;
    private final JdbcTemplate jdbcTemplate;

    /**
     * Upsert пачки устройств. created_at при обновлении не трогается — это время первой регистрации.
     * Пачка не должна содержать повторяющихся device_id: Postgres не обновляет одну строку дважды за запрос.
     *
     * @param completeUpdate true — пачка из TECH-событий, статус переводится в READY
     */
    public int batchUpsert(List<DeviceEntity> devices, boolean completeUpdate) {
        if (devices == null || devices.isEmpty()) {
            return 0;
        }

        final var placeholders = devices.stream()
                .map(_ -> "(?, ?, ?, ?, ?, ?, ?, 0)")
                .collect(Collectors.joining(", "));

        final var sql = INSERT.formatted(placeholders, completeUpdate ? COMPLETE_UPDATE : "");

        final var params = new ArrayList<>();
        devices.forEach(device -> {
            params.add(Objects.requireNonNullElse(device.getId(), UUID.randomUUID()));
            params.add(device.getDeviceId());
            params.add(device.getDeviceType());
            params.add(Timestamp.from(device.getCreatedAt()));
            params.add(device.getMeta());
            params.add(appName);
            params.add(READY_STATE);
        });
        final var updated = jdbcTemplate.update(sql, params.toArray());

        log.info("сохраняю устройства: [{}], завершение обновления: [{}]", devices.size(), completeUpdate);

        devices.forEach(d -> {
            final var shard = ShardUtil.getShardNameByString(d.getDeviceId(), shardCount);
            postgresMetrics.incrementSuccess(shard);
        });
        return updated;
    }

}
