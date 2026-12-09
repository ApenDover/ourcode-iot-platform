package ts.andrey.devicecollector.service;

import com.nashkod.avro.Device;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ts.andrey.devicecollector.metrics.DeviceCollectorMetrics;
import ts.andrey.devicecollector.service.impl.DeviceServiceImpl;
import ts.andrey.iotcommon.tracing.KafkaBatchTracing;

import java.util.ArrayList;

@Slf4j
@Component
@RequiredArgsConstructor
public class KafkaDeviceConsumer {

    private final KafkaBatchTracing kafkaBatchTracing;
    private final DeviceServiceImpl deviceService;
    private final DeviceCollectorMetrics deviceCollectorMetrics;

    @KafkaListener(
            topics = "${spring.kafka.template.device.topic}",
            groupId = "${spring.kafka.consumer.group-id}",
            batch = "true",
            containerFactory = "kafkaBatchDeviceListenerContainerFactory"
    )
    public void handleEvents(ConsumerRecords<String, Device> records) {
        kafkaBatchTracing.inBatchSpan(records, this::process);
    }

    private void process(ConsumerRecords<String, Device> records) {
        final var start = System.nanoTime();
        try {
            final var devices = new ArrayList<Device>();
            records.forEach(message -> {
                if (message.value() == null) {
                    log.error("Сообщение {}-{}@{} не десериализовано, пропускаю",
                            message.topic(), message.partition(), message.offset());
                    return;
                }
                devices.add(message.value());
            });
            log.info("Получена пачка из [{}] девайсов", devices.size());
            log.debug("Получены девайсы: [{}]", devices);
            deviceService.createOrUpdateDevice(devices);
        } finally {
            final var durationNs = System.nanoTime() - start;
            deviceCollectorMetrics.recordTime(durationNs);
        }
    }

}
