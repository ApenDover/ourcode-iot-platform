package ts.andrey.failedeventsprocessor.service.impl;

import com.nashkod.avro.DeviceEventError;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ts.andrey.failedeventsprocessor.metrics.ErrorType;
import ts.andrey.failedeventsprocessor.metrics.FailEventMetrics;
import ts.andrey.failedeventsprocessor.service.ErrorProcessor;
import ts.andrey.failedeventsprocessor.service.MinioUploader;
import ts.andrey.failedeventsprocessor.utils.JsonAvroConverter;
import ts.andrey.failedeventsprocessor.utils.MinioNameGenerator;

@Slf4j
@Service
@RequiredArgsConstructor
public class EventsErrorProcessor implements ErrorProcessor<DeviceEventError> {

    private static final String ERROR_TYPE = "event";

    private final MinioUploader minioUploader;

    private final FailEventMetrics metrics;

    @Value("${minio.bucket-name}")
    private String bucketName;

    @Override
    public void start(ConsumerRecord<String, DeviceEventError> record) {
        final var deviceEventError = record.value();
        log.debug("Starting error handler service for {}", deviceEventError);
        final var name = MinioNameGenerator.generateName(deviceEventError.getReceivedAt(),
                ERROR_TYPE,
                deviceEventError.getErrorMeta().getErrorSource().name(),
                record.topic(), record.partition(), record.offset());
        final var bytes = JsonAvroConverter.toJsonAvro(deviceEventError);
        minioUploader.uploadToMinio(name, bytes, bucketName);
        metrics.recordProcessed(ErrorType.EVENTS_ERROR);
    }

}
