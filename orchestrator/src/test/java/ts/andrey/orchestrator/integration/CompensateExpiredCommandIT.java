package ts.andrey.orchestrator.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.nashkod.avro.CommandExpired;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import ts.andrey.orchestrator.infrastructure.adapter.messaging.CommandExpiredListener;
import ts.andrey.orchestrator.testutils.ReadJsonFileUtil;

import java.time.Instant;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * Событие command-expired от router-manager-service откатывает устройство. Пользователя в этом
 * потоке нет — запрос в device-service идёт с токеном сервисного аккаунта orchestrator.
 */
class CompensateExpiredCommandIT extends BaseIntegrationTest {

    private static final String ROLLBACK_URL = "/api/v1/devices/DEV-001/version/rollback";

    @Autowired
    private WireMockServer wireMockServer;

    @Autowired
    private CommandExpiredListener commandExpiredListener;

    @AfterEach
    void tearDown() {
        wireMockServer.resetAll();
    }

    @Test
    void expiredUpdateVersionRollsBackDeviceWithServiceToken() {
        stubFor(post(urlEqualTo(ROLLBACK_URL))
                .withHeader("Authorization", containing("Bearer"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                        .withBody(ReadJsonFileUtil.readStringFromFile(
                                "wiremock/device/SuccessRollbackVersionResponse.json"))));

        commandExpiredListener.onCommandExpired(event("UPDATE_VERSION",
                "{\"targetVersion\":\"1.1.1\",\"prevVersion\":\"0.0.0\",\"rollbackEtag\":4}"));

        verify(1, postRequestedFor(urlEqualTo(ROLLBACK_URL))
                .withHeader("Authorization", containing("Bearer"))
                .withRequestBody(equalToJson("{\"rollbackVersion\":\"0.0.0\",\"etag\":4,\"status\":\"READY\"}",
                        true, true)));
    }

    @Test
    void conflictMeansDeviceAlreadyLeftUpdatingAndIsNotRetried() {
        stubFor(post(urlEqualTo(ROLLBACK_URL))
                .willReturn(aResponse().withStatus(409)));

        assertDoesNotThrow(() -> commandExpiredListener.onCommandExpired(event("UPDATE_VERSION",
                "{\"targetVersion\":\"1.1.1\",\"prevVersion\":\"0.0.0\",\"rollbackEtag\":4}")));

        verify(1, postRequestedFor(urlEqualTo(ROLLBACK_URL)));
    }

    @Test
    void commandsWithoutRollbackDataAreSkipped() {
        commandExpiredListener.onCommandExpired(event("UPDATE_VERSION", "{\"updateVersion\":\"1.1.1\"}"));
        commandExpiredListener.onCommandExpired(event("REBOOT", "{}"));

        verify(0, postRequestedFor(urlEqualTo(ROLLBACK_URL)));
    }

    private static CommandExpired event(String commandType, String payload) {
        return CommandExpired.newBuilder()
                .setCommandId("0b8f3a52-4f4c-4a7e-9d4a-3c1f7e2b9a10")
                .setRouterSerial("DEV-001")
                .setCommandType(commandType)
                .setPayload(payload)
                .setPreviousStatus("SENT")
                .setExpiredAt(Instant.now())
                .build();
    }

}
