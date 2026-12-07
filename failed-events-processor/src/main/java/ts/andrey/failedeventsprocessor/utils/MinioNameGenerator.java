package ts.andrey.failedeventsprocessor.utils;

import lombok.experimental.UtilityClass;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Имя объекта в MinIO однозначно определяется положением записи в DLT (topic-partition-offset):
 * разные ошибки не перезаписывают друг друга, а повторная доставка той же записи перезапишет тот же файл.
 */
@UtilityClass
public class MinioNameGenerator {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    public String generateName(long receivedAt, String errorType, String errorSource,
                               String topic, int partition, long offset) {
        final LocalDate date = Instant.ofEpochMilli(receivedAt).atZone(ZoneOffset.UTC).toLocalDate();
        return String.join("_",
                date.format(DATE_FMT),
                errorType,
                errorSource,
                topic + "-" + partition + "-" + offset
        ) + ".json";
    }

}
