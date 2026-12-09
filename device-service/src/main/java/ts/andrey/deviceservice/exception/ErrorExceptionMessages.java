package ts.andrey.deviceservice.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ErrorExceptionMessages {

    DEVICE_NOT_FOUND("Устройство с deviceId [%s] не найдено", HttpStatus.NOT_FOUND),
    REDIS_NOT_AVAILABLE("REDIS недоступен: %s", HttpStatus.SERVICE_UNAVAILABLE),
    ETAG_NOT_ACTUAL("Etag не совпал, перечитай устройство и попробуй еще раз (request-etag: %s; real-etag: %s)",
            HttpStatus.CONFLICT),
    DEVICE_UPDATE_IN_PROGRESS("Ошибка обновления: устройство [%s] уже в работе", HttpStatus.CONFLICT),
    DEVICE_ALREADY_READY("Ошибка восстановления: устройство [%s] в статусе READY", HttpStatus.CONFLICT),
    DEVICE_CONCURRENT_UPDATE("Устройство [%s] изменено параллельным запросом, перечитай и попробуй еще раз",
            HttpStatus.CONFLICT);

    private final String description;
    private final HttpStatus httpStatus;

    public String format(Object... args) {
        return String.format(description, args);
    }

}
