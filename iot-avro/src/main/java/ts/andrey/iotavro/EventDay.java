package ts.andrey.iotavro;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * Суточный бакет партиции событий в Cassandra: {@code PRIMARY KEY ((device_id, day), timestamp, event_id)}.
 * Пишет event-collector, читает event-service — день обязан считаться одинаково, поэтому здесь, в общем модуле.
 * Сутки — по UTC.
 */
public final class EventDay {

    private EventDay() {
    }

    public static LocalDate of(long epochMillis) {
        return LocalDate.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC);
    }

    public static long startMillis(LocalDate day) {
        return day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
    }

}
