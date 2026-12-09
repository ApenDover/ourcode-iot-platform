package ts.andrey.iotcommon.utils;

import com.nashkod.avro.ErrorSource;
import lombok.experimental.UtilityClass;

/**
 * Источник ошибки для DLT определяется по имени сервиса, который её поймал (spring.application.name).
 */
@UtilityClass
public class ErrorSourceUtil {

    public ErrorSource fromApplicationName(String applicationName) {
        if (applicationName == null) {
            return ErrorSource.UNKNOWN;
        }
        return switch (applicationName.toLowerCase().replace("-", "").replace("_", "")) {
            case "devicecollector" -> ErrorSource.DEVICE_COLLECTOR;
            case "eventcollector" -> ErrorSource.EVENT_COLLECTOR;
            case "deviceservice" -> ErrorSource.DEVICE_SERVICE;
            default -> ErrorSource.UNKNOWN;
        };
    }

}
