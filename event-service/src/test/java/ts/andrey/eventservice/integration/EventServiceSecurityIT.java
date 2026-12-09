package ts.andrey.eventservice.integration;

import org.junit.jupiter.api.Test;
import ts.andrey.eventservice.BaseIntegrationTest;
import ts.andrey.eventservice.testconfig.TestJwt;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Доступ как в device-service: события — только с JWT и ролью deviceapp.user/admin, метрики и health открыты.
 */
class EventServiceSecurityIT extends BaseIntegrationTest {

    private static final String EVENT_URL = "/api/v1/events/550e8400-e29b-41d4-a716-446655440000?device_id=device-1";

    @Test
    void withoutTokenIsUnauthorized() {
        assertEquals(401, sendGet(EVENT_URL, String.class, null).getStatusCode().value());
    }

    @Test
    void withForgedTokenIsUnauthorized() {
        assertEquals(401, sendGet(EVENT_URL, String.class, "not.a.jwt").getStatusCode().value());
    }

    @Test
    void withoutDeviceRoleIsForbidden() {
        assertEquals(403, sendGet(EVENT_URL, String.class, TestJwt.token("ROLE_other")).getStatusCode().value());
    }

    @Test
    void adminRoleIsAllowed() {
        assertEquals(200, sendGet(EVENT_URL, String.class, TestJwt.token("ROLE_deviceapp.admin"))
                .getStatusCode().value());
    }

    @Test
    void metricsAndHealthAreOpen() {
        assertEquals(200, sendGet("/actuator/prometheus", String.class, null).getStatusCode().value());
        assertEquals(200, sendGet("/actuator/health", String.class, null).getStatusCode().value());
    }

}
