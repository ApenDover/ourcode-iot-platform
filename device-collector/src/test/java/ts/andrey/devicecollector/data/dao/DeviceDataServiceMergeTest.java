package ts.andrey.devicecollector.data.dao;

import com.nashkod.avro.Device;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeviceDataServiceMergeTest {

    private static Device device(String id, String meta, boolean update) {
        return new Device(id, "ROUTER", meta, update, Instant.ofEpochMilli(100L));
    }

    @Test
    void keepsOneRecordPerDeviceIdAndLastValues() {
        final var merged = DeviceDataService.mergeByDeviceId(List.of(
                device("a", "first", false),
                device("b", "only", false),
                device("a", "last", false)
        ));

        assertEquals(2, merged.size());
        final var a = merged.stream().filter(d -> d.getDeviceId().equals("a")).findFirst().orElseThrow();
        assertEquals("last", a.getMeta());
    }

    @Test
    void techSignalSurvivesLaterRegularEvent() {
        // TECH (update=true) и следом обычное событие того же роутера в одном батче:
        // сага должна закрыться, флаг update терять нельзя
        final var merged = DeviceDataService.mergeByDeviceId(List.of(
                device("router", "SUCCESS_UPDATED", true),
                device("router", "Office A", false)
        ));

        assertEquals(1, merged.size());
        assertTrue(merged.getFirst().getUpdate());
        assertEquals("Office A", merged.getFirst().getMeta());
    }

}
