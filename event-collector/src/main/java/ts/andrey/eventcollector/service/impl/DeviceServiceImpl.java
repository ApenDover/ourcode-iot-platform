package ts.andrey.eventcollector.service.impl;

import com.nashkod.avro.Device;
import com.nashkod.avro.DeviceEvent;
import com.nashkod.avro.EventType;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ts.andrey.eventcollector.service.DeduplicateService;
import ts.andrey.eventcollector.service.DeviceService;
import ts.andrey.iotcommon.service.KafkaProducer;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DeviceServiceImpl implements DeviceService {

    private final DeduplicateService deduplicateService;
    private final KafkaProducer kafkaProducerImpl;

    /**
     * Отправляем в топик новые device
     *
     * @param deviceEvents список событий
     */
    @Observed(name = "deduplicate-save-send-process")
    public void sendUniqueDeviceids(List<DeviceEvent> deviceEvents) {
        final var devices = deviceEvents.stream()
                .map(DeviceEvent::getDevice)
                .toList();

        final var uniqueDevices = deduplicateService.getUniqueDevices(devices);
        final Set<String> uniqueDeviceIds = uniqueDevices.stream()
                .map(Device::getDeviceId)
                .collect(Collectors.toSet());

        // TECH — сигнал завершения саги от роутера, отправляется даже для уже известного устройства
        final var techDevices = deviceEvents.stream()
                .filter(event -> EventType.TECH.equals(event.getType()))
                .map(DeviceEvent::getDevice)
                .filter(device -> !uniqueDeviceIds.contains(device.getDeviceId()))
                .toList();

        final var readyToSendDevices = new ArrayList<Device>();
        readyToSendDevices.addAll(techDevices);
        readyToSendDevices.addAll(uniqueDevices);

        // ждём отправку (ошибки отправки уходят в DLT внутри producer) и только потом помечаем id известными
        kafkaProducerImpl.send(readyToSendDevices).join();
        deduplicateService.markAsKnown(uniqueDevices);
    }

}
