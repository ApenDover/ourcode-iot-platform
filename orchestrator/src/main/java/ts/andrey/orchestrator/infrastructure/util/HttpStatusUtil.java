package ts.andrey.orchestrator.infrastructure.util;

import feign.FeignException;
import feign.RetryableException;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import jakarta.validation.ConstraintViolationException;
import lombok.experimental.UtilityClass;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import ts.andrey.orchestrator.domain.exception.DeviceStateConflictException;
import ts.andrey.orchestrator.domain.exception.IdempotencyConflictException;

/**
 * Единое правило, какой HTTP-статус вернуть клиенту orchestrator по исключению.
 * Ошибки клиента (4xx от device-service/event-service, невалидный запрос) передаются как есть,
 * сбой зависимостей — 502/504, всё прочее — 500.
 */
@UtilityClass
public class HttpStatusUtil {

    private static final int MIN_CLIENT_ERROR = 400;
    private static final int MAX_CLIENT_ERROR = 499;

    public HttpStatus resolve(Throwable ex) {
        if (ex instanceof RetryableException) {
            // таймаут или обрыв соединения с зависимостью
            return HttpStatus.GATEWAY_TIMEOUT;
        }
        if (ex instanceof FeignException feignException) {
            return fromDownstream(feignException.status());
        }
        if (ex instanceof StatusRuntimeException grpcException) {
            return fromGrpc(grpcException.getStatus());
        }
        if (ex instanceof IdempotencyConflictException || ex instanceof DeviceStateConflictException) {
            return HttpStatus.CONFLICT;
        }
        if (ex instanceof MethodArgumentNotValidException
                || ex instanceof HttpMessageNotReadableException
                || ex instanceof MissingServletRequestParameterException
                || ex instanceof MissingRequestHeaderException
                || ex instanceof MethodArgumentTypeMismatchException
                || ex instanceof ConstraintViolationException) {
            return HttpStatus.BAD_REQUEST;
        }
        if (ex instanceof NoResourceFoundException) {
            return HttpStatus.NOT_FOUND;
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private HttpStatus fromDownstream(int status) {
        if (status >= MIN_CLIENT_ERROR && status <= MAX_CLIENT_ERROR) {
            final var resolved = HttpStatus.resolve(status);
            return resolved == null ? HttpStatus.BAD_REQUEST : resolved;
        }
        // status = -1: соединение не установлено / таймаут; 5xx — сбой зависимости
        return HttpStatus.BAD_GATEWAY;
    }

    private HttpStatus fromGrpc(Status status) {
        return switch (status.getCode()) {
            case INVALID_ARGUMENT -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ALREADY_EXISTS, ABORTED, FAILED_PRECONDITION -> HttpStatus.CONFLICT;
            case DEADLINE_EXCEEDED -> HttpStatus.GATEWAY_TIMEOUT;
            default -> HttpStatus.BAD_GATEWAY;
        };
    }

}
