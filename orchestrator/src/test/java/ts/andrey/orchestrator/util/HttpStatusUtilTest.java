package ts.andrey.orchestrator.util;

import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import io.grpc.Status;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import ts.andrey.orchestrator.domain.exception.IdempotencyConflictException;
import ts.andrey.orchestrator.infrastructure.util.HttpStatusUtil;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HttpStatusUtilTest {

    private static final Request REQUEST = Request.create(Request.HttpMethod.GET, "http://device-service/x",
            Map.of(), new byte[0], StandardCharsets.UTF_8, null);

    private static FeignException feign(int status) {
        return FeignException.errorStatus("m", feign.Response.builder()
                .status(status)
                .reason("r")
                .request(REQUEST)
                .headers(Map.of())
                .build());
    }

    @Test
    void clientErrorsOfDependencyArePassedThrough() {
        assertEquals(HttpStatus.NOT_FOUND, HttpStatusUtil.resolve(feign(404)));
        assertEquals(HttpStatus.CONFLICT, HttpStatusUtil.resolve(feign(409)));
    }

    @Test
    void dependencyFailuresAreGatewayErrors() {
        assertEquals(HttpStatus.BAD_GATEWAY, HttpStatusUtil.resolve(feign(503)));
        assertEquals(HttpStatus.GATEWAY_TIMEOUT, HttpStatusUtil.resolve(
                new RetryableException(-1, "timeout", Request.HttpMethod.GET, (Long) null, REQUEST)));
        assertEquals(HttpStatus.GATEWAY_TIMEOUT,
                HttpStatusUtil.resolve(Status.DEADLINE_EXCEEDED.asRuntimeException()));
        assertEquals(HttpStatus.BAD_GATEWAY, HttpStatusUtil.resolve(Status.UNAVAILABLE.asRuntimeException()));
    }

    @Test
    void ownErrors() {
        assertEquals(HttpStatus.CONFLICT, HttpStatusUtil.resolve(new IdempotencyConflictException("busy")));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, HttpStatusUtil.resolve(new IllegalStateException()));
    }

}
