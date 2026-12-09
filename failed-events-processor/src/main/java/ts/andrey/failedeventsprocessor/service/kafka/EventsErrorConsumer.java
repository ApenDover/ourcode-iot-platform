package ts.andrey.failedeventsprocessor.service.kafka;

import com.nashkod.avro.DeviceEventError;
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
public class EventsErrorConsumer {

    private final KafkaBatchTracing kafkaBatchTracing;
    private final ErrorProcessor<DeviceEventError> errorProcessor;

    @KafkaListener(
            topics = "${spring.kafka.template.events.dlt}",
            groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "kafkaBatchEventsErrorListenerContainerFactory"
    )
    public void handleEvents(ConsumerRecords<String, DeviceEventError> records) {
        kafkaBatchTracing.inBatchSpan(records, this::process);
    }

    private void process(ConsumerRecords<String, DeviceEventError> records) {
        final var eventsErrors = new ArrayList<ConsumerRecord<String, DeviceEventError>>();
        records.forEach(message -> {
            if (message.value() == null) {
                log.error("Сообщение {}-{}@{} не десериализовано, пропускаю",
                        message.topic(), message.partition(), message.offset());
                return;
            }
            eventsErrors.add(message);
        });
        log.info("Получена пачка из [{}] ошибок по Events", eventsErrors.size());
        log.debug("Получены ошибки по Events: [{}]", eventsErrors.stream().map(ConsumerRecord::value).toList());
        eventsErrors.forEach(errorProcessor::start);
    }

}
