package ts.andrey.failedeventsprocessor.service;

import org.apache.avro.specific.SpecificRecordBase;
import org.apache.kafka.clients.consumer.ConsumerRecord;

public interface ErrorProcessor<T extends SpecificRecordBase> {

    void start(ConsumerRecord<String, T> record);

}
