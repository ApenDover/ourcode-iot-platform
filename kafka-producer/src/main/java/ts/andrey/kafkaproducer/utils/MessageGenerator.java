package ts.andrey.kafkaproducer.utils;

import com.github.f4b6a3.ulid.UlidCreator;
import com.nashkod.avro.Device;
import com.nashkod.avro.DeviceEvent;
import com.nashkod.avro.EventType;
import lombok.experimental.UtilityClass;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@UtilityClass
public class MessageGenerator {

    private static final List<EventType> EVENT_TYPES =
            List.of(EventType.HUMIDITY, EventType.STATUS, EventType.TEMPERATURE);
    private static final List<String> DEVICE_TYPES = List.of("sensor", "actuator", "controller", "gateway");
    private static final long RANGE_START = -50;
    private static final long RANGE_END = 50;

    private static final int MONTHS_IN_YEAR = 12;

    /**
     * Пул устройств, переиспользуемый между запросами с persist=true. Контроллер вызывается
     * из нескольких потоков Tomcat, поэтому доступ синхронизирован.
     */
    private static final List<String> DEVICE_POOL = new ArrayList<>();

    public List<DeviceEvent> generate(long messageCount, long deviceCount, boolean persist) {
        final List<String> ulidPool = persist ? syncDevicePool(deviceCount) : generateUlidPool(deviceCount);
        final List<DeviceEvent> events = new ArrayList<>();
        for (long i = 0; i < messageCount; i++) {
            events.add(generateRandomMessage(ulidPool));
        }
        return events;
    }

    /**
     * @return снимок пула нужного размера (копия — дальше её можно читать без блокировки)
     */
    private List<String> syncDevicePool(long deviceCount) {
        synchronized (DEVICE_POOL) {
            if (DEVICE_POOL.size() < deviceCount) {
                DEVICE_POOL.addAll(generateUlidPool(deviceCount - DEVICE_POOL.size()));
            }
            return List.copyOf(DEVICE_POOL.subList(0, (int) deviceCount));
        }
    }

    private List<String> generateUlidPool(long count) {
        List<String> ulids = new ArrayList<>((int) count);
        for (long i = 0; i < count; i++) {
            ulids.add(UlidCreator.getUlid().toString());
        }
        return ulids;
    }

    private DeviceEvent generateRandomMessage(List<String> ulidPool) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return new DeviceEvent(
                UUID.randomUUID().toString(),
                generateRandomTimestamp(),
                getRandomElement(EVENT_TYPES),
                String.format("%.2f", random.nextDouble(RANGE_START, RANGE_END)),
                generateDevice(getRandomElement(ulidPool))
        );
    }

    /**
     * Тип устройства — свойство устройства, а не события: для одного deviceId он всегда одинаковый.
     */
    private Device generateDevice(String deviceId) {
        final var deviceType = DEVICE_TYPES.get(Math.abs(deviceId.hashCode() % DEVICE_TYPES.size()));
        return new Device(deviceId, deviceType, "information", false, generateRandomTimestamp());
    }

    @SuppressWarnings("checkstyle:MagicNumber")
    private Instant generateRandomTimestamp() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        LocalDateTime dateTime = LocalDateTime.of(
                2025,
                random.nextInt(1, MONTHS_IN_YEAR + 1),
                random.nextInt(1, 29),
                random.nextInt(0, 24),
                random.nextInt(0, 60),
                random.nextInt(0, 60)
        );
        return dateTime.toInstant(ZoneOffset.UTC);
    }

    private <T> T getRandomElement(List<T> list) {
        return list.get(ThreadLocalRandom.current().nextInt(list.size()));
    }

}
