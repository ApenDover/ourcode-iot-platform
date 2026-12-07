package ts.andrey.iotcommon.configuration;

import com.nashkod.avro.Device;
import com.nashkod.avro.DeviceError;
import com.nashkod.avro.DeviceEvent;
import com.nashkod.avro.DeviceEventError;
import com.nashkod.avro.ErrorMeta;
import com.nashkod.avro.ErrorSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.avro.specific.SpecificRecordBase;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.springframework.kafka.listener.BatchListenerFailedException;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import ts.andrey.iotcommon.service.KafkaProducer;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Ошибка, вылетевшая из batch-listener'а: весь батч уходит в DLT, offset коммитится.
 * Записи, которые не удалось десериализовать (value == null из ErrorHandlingDeserializer), в DLT не попадут —
 * их тела нет, они только логируются.
 */
@Slf4j
@RequiredArgsConstructor
class SimpleBatchErrorHandler implements CommonErrorHandler {

    private final KafkaProducer kafkaDltProducerImpl;
    private final ErrorSource applicationErrorSource;

    @Override
    public void handleBatch(Exception thrownException, ConsumerRecords<?, ?> data,
                            Consumer<?, ?> consumer, MessageListenerContainer container,
                            Runnable invokeListener) {

        final var rootCause = getRootCause(thrownException);
        final var rootMessage = rootCause.getMessage();
        final var rootStackTrace = getStackTraceAsString(rootCause);

        final List<ConsumerRecord<?, ?>> failed = new ArrayList<>();
        if (thrownException instanceof BatchListenerFailedException blfe && blfe.getRecord() != null) {
            failed.add(blfe.getRecord());
        } else {
            data.forEach(failed::add);
        }

        final var errorMessages = new ArrayList<SpecificRecordBase>();
        for (ConsumerRecord<?, ?> record : failed) {
            final var errorMessage = createDltMessage(record, rootMessage, rootStackTrace);
            if (errorMessage != null) {
                errorMessages.add(errorMessage);
            }
        }

        try {
            kafkaDltProducerImpl.send(errorMessages).join();
            log.info("Отправлено {} сообщений в DLT topic", errorMessages.size());
        } catch (Exception e) {
            log.error("Не удалось отправить батч из {} сообщений в DLT", errorMessages.size(), e);
        }
    }

    private SpecificRecordBase createDltMessage(ConsumerRecord<?, ?> record, String message, String stackTrace) {
        final var originalMessage = record.value();
        if (originalMessage == null) {
            log.error("Запись {}-{}@{} без тела (не десериализована), в DLT не отправляется",
                    record.topic(), record.partition(), record.offset());
            return null;
        }
        final var errorMeta = ErrorMeta.newBuilder()
                .setErrorSource(resolveErrorSource(stackTrace))
                .setReason(message != null && !message.isBlank() ? message : "Unknown error")
                .setStackTrace(stackTrace)
                .build();

        final long receivedAt = System.currentTimeMillis();

        if (originalMessage instanceof Device avroDevice) {
            return DeviceError.newBuilder()
                    .setFailedEvent(avroDevice)
                    .setErrorMeta(errorMeta)
                    .setReceivedAt(receivedAt)
                    .build();
        }
        if (originalMessage instanceof DeviceEvent avroEvent) {
            return DeviceEventError.newBuilder()
                    .setFailedEvent(avroEvent)
                    .setErrorMeta(errorMeta)
                    .setReceivedAt(receivedAt)
                    .build();
        }
        log.error("Неподдерживаемый тип сообщения для DLT: {}", originalMessage.getClass());
        return null;
    }

    private Throwable getRootCause(Throwable throwable) {
        Throwable rootCause = throwable;
        while (rootCause.getCause() != null && rootCause.getCause() != rootCause) {
            rootCause = rootCause.getCause();
        }
        return rootCause;
    }

    private String getStackTraceAsString(Throwable throwable) {
        final var sw = new StringWriter();
        final var pw = new PrintWriter(sw);
        throwable.printStackTrace(pw);
        return sw.toString();
    }

    private ErrorSource resolveErrorSource(String stackTrace) {
        if (applicationErrorSource != ErrorSource.UNKNOWN) {
            return applicationErrorSource;
        }
        if (stackTrace.contains("devicecollector")) {
            return ErrorSource.DEVICE_COLLECTOR;
        }
        if (stackTrace.contains("eventcollector")) {
            return ErrorSource.EVENT_COLLECTOR;
        }
        if (stackTrace.contains("deviceservice")) {
            return ErrorSource.DEVICE_SERVICE;
        }
        return ErrorSource.UNKNOWN;
    }

}
