package ts.andrey.eventservice.service.impl;

import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.cassandra.core.query.CassandraPageRequest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.openapitools.jackson.nullable.JsonNullable;
import ts.andrey.dto.Event;
import ts.andrey.dto.EventPage;
import ts.andrey.eventservice.data.dao.DeviceEventDataService;
import ts.andrey.eventservice.data.entity.DeviceEventEntity;
import ts.andrey.eventservice.exception.ErrorExceptionMessages;
import ts.andrey.eventservice.exception.EventServiceException;
import ts.andrey.eventservice.mapper.EventMapper;
import ts.andrey.eventservice.model.EventFilterRequest;
import ts.andrey.eventservice.service.CassandraService;
import ts.andrey.iotavro.EventDay;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;

@Slf4j
@Service
@RequiredArgsConstructor
public class CassandraServiceImpl implements CassandraService {

    private final DeviceEventDataService deviceEventDataService;

    private final EventMapper eventMapper;

    private final Clock clock;

    @Value("${app.events.page-size:100}")
    private int pageSize;

    @Value("${app.events.max-range-days:31}")
    private int maxRangeDays;

    @Override
    @Observed(name = "CassandraGetEvent")
    public Event getEvent(String deviceId, String eventId) {
        final var eventEntity = deviceEventDataService.getEvent(deviceId, eventId);
        return eventMapper.entityToEvent(eventEntity);
    }

    /**
     * События хранятся по суткам ({@code (device_id, day)}), поэтому страница собирается проходом по дням
     * от to к from, в каждом дне — по убыванию времени. page_token = текущий день + позиция Cassandra
     * внутри него.
     */
    @Override
    @Observed(name = "CassandraGetEventByFilter")
    public EventPage getEventByFilter(EventFilterRequest eventFilterRequest) {
        final var filter = resolveRange(eventFilterRequest);
        final var firstDay = EventDay.of(filter.getFromTimestamp());
        final var cursor = decodeToken(eventFilterRequest.getPageToken(), firstDay,
                EventDay.of(filter.getToTimestamp()));

        final var events = new ArrayList<DeviceEventEntity>(pageSize);
        var day = cursor.day();
        var pagingState = cursor.pagingState();
        while (!day.isBefore(firstDay) && events.size() < pageSize) {
            final var slice = deviceEventDataService.getDaySlice(filter, day,
                    buildPageRequest(pageSize - events.size(), pagingState));
            events.addAll(slice.getContent());
            if (slice.hasNext()) {
                pagingState = extractPagingState(slice);
            } else {
                day = day.minusDays(1);
                pagingState = null;
            }
        }
        final var nextToken = day.isBefore(firstDay) ? null : encodeToken(day, pagingState);
        final var page = eventMapper.entityListToEventPage(events, nextToken);

        // total считается один раз — на первой странице; на следующих клиент уже его знает,
        // а COUNT по всем дням на каждый переход страницы — лишняя нагрузка на Cassandra
        if (eventFilterRequest.getPageToken() == null || eventFilterRequest.getPageToken().isBlank()) {
            final var total = countEvents(filter, firstDay);
            page.setTotal((int) Math.min(total, Integer.MAX_VALUE));
            page.setTotalPages(total == 0 ? 0 : (int) Math.ceil((double) total / pageSize));
            page.setPageNumber(total > 0 ? JsonNullable.of(1) : JsonNullable.undefined());
        } else {
            page.setPageNumber(JsonNullable.undefined());
        }
        return page;
    }

    /**
     * Без to — до текущего момента, без from — {@code maxRangeDays} суток назад: запрос без границ
     * прошёл бы по всем дням с начала времён.
     */
    private EventFilterRequest resolveRange(EventFilterRequest filter) {
        final long to = filter.getToTimestamp() != null ? filter.getToTimestamp() : clock.millis();
        final long from = filter.getFromTimestamp() != null
                ? filter.getFromTimestamp()
                : EventDay.startMillis(EventDay.of(to).minusDays(maxRangeDays - 1L));
        final var days = ChronoUnit.DAYS.between(EventDay.of(from), EventDay.of(to)) + 1;
        if (from > to || days > maxRangeDays) {
            throw new EventServiceException(ErrorExceptionMessages.INVALID_TIME_RANGE, from, to, maxRangeDays);
        }
        return EventFilterRequest.builder()
                .deviceId(filter.getDeviceId())
                .fromTimestamp(from)
                .toTimestamp(to)
                .type(filter.getType())
                .build();
    }

    private long countEvents(EventFilterRequest filter, LocalDate firstDay) {
        long total = 0;
        for (var day = EventDay.of(filter.getToTimestamp()); !day.isBefore(firstDay); day = day.minusDays(1)) {
            total += deviceEventDataService.countDay(filter, day);
        }
        return total;
    }

    private CassandraPageRequest buildPageRequest(int size, ByteBuffer pagingState) {
        if (pagingState == null) {
            return CassandraPageRequest.first(size);
        }
        return CassandraPageRequest.of(PageRequest.of(0, size), pagingState);
    }

    private ByteBuffer extractPagingState(Slice<DeviceEventEntity> slice) {
        if (!(slice.getPageable() instanceof CassandraPageRequest cassandraPageRequest)) {
            return null;
        }
        return cassandraPageRequest.getPagingState();
    }

    /**
     * Токен: 8 байт — день (epoch day), дальше paging state Cassandra внутри дня (пусто — день с начала).
     * URL-safe Base64: токен передаётся в query-параметре, где «+» превратился бы в пробел.
     */
    private String encodeToken(LocalDate day, ByteBuffer pagingState) {
        final var stateSize = pagingState == null ? 0 : pagingState.remaining();
        final var buffer = ByteBuffer.allocate(Long.BYTES + stateSize).putLong(day.toEpochDay());
        if (pagingState != null) {
            buffer.put(pagingState.duplicate());
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer.array());
    }

    private PageCursor decodeToken(String token, LocalDate firstDay, LocalDate lastDay) {
        if (token == null || token.isBlank()) {
            return new PageCursor(lastDay, null);
        }
        try {
            final var buffer = ByteBuffer.wrap(Base64.getUrlDecoder().decode(token));
            final var day = LocalDate.ofEpochDay(buffer.getLong());
            if (day.isBefore(firstDay) || day.isAfter(lastDay)) {
                throw new EventServiceException(ErrorExceptionMessages.INVALID_PAGE_TOKEN);
            }
            return new PageCursor(day, buffer.hasRemaining() ? buffer.slice() : null);
        } catch (IllegalArgumentException | BufferUnderflowException | DateTimeException e) {
            throw new EventServiceException(ErrorExceptionMessages.INVALID_PAGE_TOKEN);
        }
    }

    private record PageCursor(LocalDate day, ByteBuffer pagingState) {
    }

}
