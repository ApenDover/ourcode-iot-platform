package ts.andrey.eventservice.integration;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import ts.andrey.dto.Event;
import ts.andrey.dto.EventPage;
import ts.andrey.eventservice.BaseIntegrationTest;
import ts.andrey.eventservice.model.ResponseError;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * События device-p лежат в разных сутках (init.cql): 2025-10-03 — p-5, p-4, p-3; 2025-10-02 — нет;
 * 2025-10-01 — p-2, p-1; 2025-08-20 — p-old. Страница по 2 события собирается через границы дней.
 */
@TestPropertySource(properties = "app.events.page-size=2")
class EventPaginationByDayIT extends BaseIntegrationTest {

    private static final long FROM_2025_10_01 = 1759276800000L;
    private static final long TO_END_OF_2025_10_03 = 1759535999999L;
    private static final long AUGUST_20_NOON = 1755691200000L;

    @Test
    void pagesGoAcrossDaysNewestFirst() {
        final var first = page(FROM_2025_10_01, TO_END_OF_2025_10_03, null, null);
        assertEquals(List.of("p-5", "p-4"), names(first));
        assertEquals(5, first.getTotal());
        assertEquals(3, first.getTotalPages());

        // вторая страница: остаток 2025-10-03, пустые 2025-10-02, начало 2025-10-01
        final var second = page(FROM_2025_10_01, TO_END_OF_2025_10_03, null, token(first));
        assertEquals(List.of("p-3", "p-2"), names(second));

        final var third = page(FROM_2025_10_01, TO_END_OF_2025_10_03, null, token(second));
        assertEquals(List.of("p-1"), names(third));
        assertTrue(third.getNextPageToken() == null || !third.getNextPageToken().isPresent());
    }

    @Test
    void typeFilterAppliesInEveryDay() {
        final var names = new ArrayList<String>();
        var page = page(FROM_2025_10_01, TO_END_OF_2025_10_03, "STATUS", null);
        assertEquals(2, page.getTotal());
        names.addAll(names(page));
        while (token(page) != null) {
            page = page(FROM_2025_10_01, TO_END_OF_2025_10_03, "STATUS", token(page));
            names.addAll(names(page));
        }
        assertEquals(List.of("p-4", "p-1"), names);
    }

    @Test
    void withoutFromOnlyLastMaxRangeDays() {
        final var result = sendGet("/api/v1/events?device_id=device-p&to_timestamp=" + TO_END_OF_2025_10_03,
                EventPage.class);
        assertEquals(200, result.getStatusCode().value());
        // p-old (2025-08-20) старше 31 суток
        assertEquals(5, result.getBody().getTotal());
    }

    @Test
    void rangeLongerThanMaxIsBadRequest() {
        final var result = sendGet("/api/v1/events?device_id=device-p&from_timestamp=" + AUGUST_20_NOON
                + "&to_timestamp=" + TO_END_OF_2025_10_03, ResponseError.class);
        assertEquals(400, result.getStatusCode().value());
    }

    @Test
    void brokenTokenIsBadRequest() {
        final var result = sendGet("/api/v1/events?device_id=device-p&from_timestamp=" + FROM_2025_10_01
                + "&to_timestamp=" + TO_END_OF_2025_10_03 + "&page_token=AA", ResponseError.class);
        assertEquals(400, result.getStatusCode().value());
    }

    private EventPage page(long from, long to, String type, String token) {
        final var url = new StringBuilder("/api/v1/events?device_id=device-p&from_timestamp=").append(from)
                .append("&to_timestamp=").append(to);
        if (type != null) {
            url.append("&type=").append(type);
        }
        if (token != null) {
            url.append("&page_token=").append(token);
        }
        final var result = sendGet(url.toString(), EventPage.class);
        assertEquals(200, result.getStatusCode().value());
        assertNotNull(result.getBody());
        return result.getBody();
    }

    private static String token(EventPage page) {
        return page.getNextPageToken() != null && page.getNextPageToken().isPresent()
                ? page.getNextPageToken().get()
                : null;
    }

    private static List<String> names(EventPage page) {
        return page.getEvents().stream()
                .map(Event::getPayload)
                .map(payload -> payload.replaceAll(".*\"n\":\"([^\"]+)\".*", "$1"))
                .toList();
    }

}
