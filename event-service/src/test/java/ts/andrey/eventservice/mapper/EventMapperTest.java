package ts.andrey.eventservice.mapper;

import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import ts.andrey.eventservice.data.entity.EventKeyEntity;
import ts.andrey.eventservice.data.entity.EventKeyEntityKey;
import ts.andrey.eventservice.tdf.DummyTDF;

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class EventMapperTest {

    EventMapper eventMapper = Mappers.getMapper(EventMapper.class);

    @Test
    void entityToEvent() {
        //GIVEN
        final var entity = DummyTDF.deviceEventEntity.getDefault();

        //WHEN
        final var actual = eventMapper.entityToEvent(entity);

        //THEN
        assertNotNull(actual);
        assertEquals("892dd1da-6f3f-49bc-a60d-a2b282d6efd0", actual.getEventId());
        assertEquals("deviceIdKey", actual.getDeviceId());
        assertEquals(897L, actual.getTimestamp());
        assertEquals("TEMPERATURE", actual.getType());
        assertEquals("payload", actual.getPayload());
    }

    @Test
    void entityToPage() {
        //GIVEN
        final var entities = DummyTDF.deviceEventEntity.getList(10);

        //WHEN
        final var actual = eventMapper.entityListToEventPage(entities, "token-123");

        //THEN
        assertNotNull(actual);
        assertEquals(10, actual.getEvents().size());
        assertEquals("token-123", actual.getNextPageToken().get());
    }

    @Test
    void keyMapping() {
        final var kk = new EventKeyEntityKey();
        kk.setEventId(UUID.fromString("892dd1da-6f3f-49bc-a60d-a2b282d6efd0"));
        final var k = new EventKeyEntity();
        k.setDeviceId("deviceId");
        // полночь UTC — событие уже в следующих сутках
        k.setTimestamp(1759449600000L);
        k.setKey(kk);

        //WHEN
        final var actual = eventMapper.mapFromEntityKey(k);

        assertEquals("deviceId", actual.getDeviceId());
        assertEquals(1759449600000L, actual.getTimestamp());
        assertEquals(LocalDate.of(2025, 10, 3), actual.getDay());
        assertEquals("892dd1da-6f3f-49bc-a60d-a2b282d6efd0", actual.getEventId().toString());
    }

}
