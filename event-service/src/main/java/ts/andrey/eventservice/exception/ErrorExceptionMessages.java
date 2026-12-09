package ts.andrey.eventservice.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ErrorExceptionMessages {

    EVENT_DEVICE_NOT_FOUND("Событие с deviceId [%s] и eventId [%s] не найдено", HttpStatus.NOT_FOUND),
    EVENT_NOT_FOUND("Событие c eventId [%s] не найдено", HttpStatus.NOT_FOUND),
    INVALID_TIME_RANGE("Интервал [%s, %s] пуст или длиннее %s суток", HttpStatus.BAD_REQUEST),
    INVALID_PAGE_TOKEN("Неверный page_token", HttpStatus.BAD_REQUEST);

    private final String description;
    private final HttpStatus httpStatus;

    public String format(Object... args) {
        return String.format(description, args);
    }

}
