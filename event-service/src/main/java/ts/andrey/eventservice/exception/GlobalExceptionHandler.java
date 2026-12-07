package ts.andrey.eventservice.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import ts.andrey.eventservice.model.ResponseError;

import java.util.Objects;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String TRACE = "traceId";

    @ExceptionHandler(EventServiceException.class)
    public ResponseEntity<ResponseError> handleEventServiceException(EventServiceException ex,
                                                                     HttpServletRequest request) {
        log.info(ex.getMessage(), ex);
        return buildDeviceError(
                ex.getStatus(),
                "Entity not found",
                ex.getMessage(),
                request.getRequestURI()
        );
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ResponseError> handleIllegalArgument(IllegalArgumentException ex,
                                                               HttpServletRequest request) {
        log.error(ex.getMessage(), ex);
        return buildDeviceError(
                HttpStatus.BAD_REQUEST,
                "Invalid argument",
                ex.getMessage(),
                request.getRequestURI()
        );
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HandlerMethodValidationException.class,
            ConstraintViolationException.class
    })
    public ResponseEntity<ResponseError> handleBadRequest(Exception ex, HttpServletRequest request) {
        log.warn("Некорректный запрос: {}", ex.getMessage());
        return buildDeviceError(
                HttpStatus.BAD_REQUEST,
                "Bad request",
                ex.getMessage(),
                request.getRequestURI()
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ResponseError> handleException(Exception ex, HttpServletRequest request) {
        log.error(ex.getMessage(), ex);
        return buildDeviceError(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Unexpected error",
                "Внутренняя ошибка сервиса, подробности в логах по trace",
                request.getRequestURI()
        );
    }

    @ExceptionHandler({
            DataAccessException.class,
            TransactionSystemException.class
    })
    public ResponseEntity<ResponseError> handleDatabaseExceptions(Exception ex, WebRequest request) {
        log.error(ex.getMessage(), ex);
        return buildDeviceError(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Database Error",
                "Ошибка базы данных, подробности в логах по trace",
                request.getDescription(false)
        );
    }

    private ResponseEntity<ResponseError> buildDeviceError(
            HttpStatus status, String title,
            String detail, String instance
    ) {
        if (Objects.isNull(status)) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        final var error = ResponseError.builder()
                .title(title)
                .status(status.value())
                .detail(detail)
                .instance(instance)
                .trace(MDC.get(TRACE))
                .build();
        return ResponseEntity.status(status).body(error);
    }

}
