package ts.andrey.orchestrator.domain.exception;

/**
 * device-service отказал из-за состояния устройства (409): etag уже другой или устройство
 * не в том статусе. Повтор запроса результата не изменит.
 */
public class DeviceStateConflictException extends RuntimeException {

    public DeviceStateConflictException(String message, Throwable cause) {
        super(message, cause);
    }

}
