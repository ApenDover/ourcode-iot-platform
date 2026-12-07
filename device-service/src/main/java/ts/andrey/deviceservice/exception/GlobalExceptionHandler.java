package ts.andrey.deviceservice.exception;

import jakarta.persistence.EntityNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.SQLGrammarException;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import ts.andrey.dto.DeviceError;

import java.util.Objects;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String TRACE = "traceId";

    @ExceptionHandler(EntityNotFoundException.class)
    public ResponseEntity<DeviceError> handleEntityNotFound(EntityNotFoundException ex, HttpServletRequest request) {
        log.error("Ошибка EntityNotFoundException: {}", ex.getMessage(), ex);
        return buildDeviceError(
                HttpStatus.NOT_FOUND,
                "Entity not found",
                ex.getMessage(),
                request.getRequestURI()
        );
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<DeviceError> handleIllegalArgument(IllegalArgumentException ex, HttpServletRequest request) {
        log.error("Ошибка IllegalArgumentException: {}", ex.getMessage(), ex);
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
            HandlerMethodValidationException.class
    })
    public ResponseEntity<DeviceError> handleBadRequest(Exception ex, HttpServletRequest request) {
        log.warn("Некорректный запрос: {}", ex.getMessage());
        return buildDeviceError(
                HttpStatus.BAD_REQUEST,
                "Bad request",
                ex.getMessage(),
                request.getRequestURI()
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<DeviceError> handleException(Exception ex, HttpServletRequest request) {
        log.error("Ошибка Exception: {}", ex.getMessage(), ex);
        return buildDeviceError(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Unexpected error",
                "Внутренняя ошибка сервиса, подробности в логах по trace",
                request.getRequestURI()
        );
    }

    @ExceptionHandler(DeviceServiceException.class)
    public ResponseEntity<DeviceError> handleException(DeviceServiceException ex, HttpServletRequest request) {
        log.error("Ошибка DeviceServiceException: {}", ex.getMessage(), ex);
        return buildDeviceError(
                ex.getStatus(),
                "Process exception",
                ex.getMessage(),
                request.getRequestURI()
        );
    }

    @ExceptionHandler({
            DataAccessException.class,
            JpaSystemException.class,
            SQLGrammarException.class,
            ConstraintViolationException.class,
            TransactionSystemException.class
    })
    public ResponseEntity<DeviceError> handleDatabaseExceptions(Exception ex, WebRequest request) {
        log.error("Ошибка Базы Данных: {}", ex.getMessage(), ex);
        return buildDeviceError(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Database Error",
                "Ошибка базы данных, подробности в логах по trace",
                request.getDescription(false)
        );
    }

    private ResponseEntity<DeviceError> buildDeviceError(
            HttpStatus status, String title,
            String detail, String instance
    ) {
        final var error = new DeviceError();
        if (Objects.isNull(status)) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        error.setStatus(status.value());
        error.setTitle(title);
        error.setDetail(detail);
        error.setInstance(instance);
        error.setTrace(MDC.get(TRACE));
        return ResponseEntity.status(status).body(error);
    }

}
