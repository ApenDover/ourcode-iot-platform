package ts.andrey.orchestrator.infrastructure.handler;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import ts.andrey.orchestrator.domain.exception.DeviceServiceRollbackException;
import ts.andrey.orchestrator.domain.exception.ExceptionMessage;
import ts.andrey.orchestrator.domain.exception.RouterManagerRollbackException;
import ts.andrey.orchestrator.domain.metrics.OrchestratorMetrics;
import ts.andrey.orchestrator.dto.ApiV1DevicesDeviceIdVersionPost502Response;
import ts.andrey.orchestrator.infrastructure.metrics.FailMetricsProcessor;
import ts.andrey.orchestrator.infrastructure.util.HttpStatusUtil;

@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class DefaultExceptionHandler {

    private static final String INSTANCE_NAME = "ORCHESTRATOR";
    private static final String TRACE = "traceId";
    private final OrchestratorMetrics orchestratorMetrics;
    private final FailMetricsProcessor failMetricsProcessor;

    @ExceptionHandler(value = RouterManagerRollbackException.class)
    public ResponseEntity<ApiV1DevicesDeviceIdVersionPost502Response> handleException(
            RouterManagerRollbackException ex
    ) {
        log.error("Ошибка RouterManagerRollbackException: {}", ex.getMessage(), ex);
        orchestratorMetrics.sagaUpdateVersionRollback();
        final var errorResult = new ApiV1DevicesDeviceIdVersionPost502Response();
        errorResult.setError(ExceptionMessage.ROUTER_MANAGER_FAILED.name());
        errorResult.setCompensated(true);
        errorResult.setDetails(ex.getMessage());
        return ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(errorResult);
    }

    @ExceptionHandler(value = DeviceServiceRollbackException.class)
    public ResponseEntity<ApiV1DevicesDeviceIdVersionPost502Response> handleException(
            DeviceServiceRollbackException ex
    ) {
        log.error("Ошибка DeviceServiceRollbackException: {}", ex.getMessage(), ex);
        orchestratorMetrics.sagaUpdateVersionFail();
        final var errorResult = new ApiV1DevicesDeviceIdVersionPost502Response();
        errorResult.setError(ExceptionMessage.ROUTER_MANAGER_FAILED.name());
        errorResult.setCompensated(false);
        errorResult.setDetails(ex.getMessage());
        return ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(errorResult);
    }

    @ExceptionHandler(value = Exception.class)
    public ResponseEntity<ts.andrey.orchestrator.dto.Error> handleException(Exception ex, HttpServletRequest request) {
        final var status = HttpStatusUtil.resolve(ex);
        if (status.is5xxServerError()) {
            log.error("Ошибка {}: {}", ex.getClass().getSimpleName(), ex.getMessage(), ex);
        } else {
            log.warn("Ошибка {}: {}", ex.getClass().getSimpleName(), ex.getMessage());
        }
        failMetricsProcessor.sendFail(request.getMethod(), request.getRequestURI(), ex);

        final var errorResult = new ts.andrey.orchestrator.dto.Error();
        errorResult.setInstance(INSTANCE_NAME);
        errorResult.setTitle(status.getReasonPhrase());
        errorResult.setDetail(ex.getMessage());
        errorResult.setTrace(MDC.get(TRACE));
        return ResponseEntity
                .status(status)
                .body(errorResult);
    }

}
