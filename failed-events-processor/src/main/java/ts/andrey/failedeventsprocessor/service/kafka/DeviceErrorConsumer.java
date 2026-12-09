package ts.andrey.failedeventsprocessor.service.kafka;

import com.nashkod.avro.DeviceError;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ts.andrey.failedeventsprocessor.service.ErrorProcessor;
import ts.andrey.iotcommon.tracing.KafkaBatchTracing;

import java.util.ArrayList;

@Slf4j
@Component
@RequiredArgsConstructor
public class DeviceErrorConsumer {

    private final KafkaBatchTracing kafkaBatchTracing;
    private final ErrorProcessor<DeviceError> errorProcessor;

    @KafkaListener(
            topics = "${spring.kafka.template.device.dlt}",
            groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "kafkaBatchDeviceErrorListenerContainerFactory"
    )
    public void handleEvents(ConsumerRecords<String, DeviceError> records) {
        kafkaBatchTracing.inBatchSpan(records, this::process);
    }

    private void process(ConsumerRecords<String, DeviceError> records) {
        final var deviceErrors = new ArrayList<ConsumerRecord<String, DeviceError>>();
        records.forEach(message -> {
            if (message.value() == null) {
                log.error("Сообщение {}-{}@{} не десериализовано, пропускаю",
                        message.topic(), message.partition(), message.offset());
                return;
            }
            deviceErrors.add(message);
        });
        log.info("Получена пачка из [{}] ошибок по Device", deviceErrors.size());
        log.debug("Получены ошибки по Device: [{}]", deviceErrors.stream().map(ConsumerRecord::value).toList());
        deviceErrors.forEach(errorProcessor::start);
    }

}
