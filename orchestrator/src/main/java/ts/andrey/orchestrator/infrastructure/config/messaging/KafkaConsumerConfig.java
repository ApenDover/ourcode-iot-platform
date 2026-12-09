package ts.andrey.orchestrator.infrastructure.config.messaging;

import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.util.backoff.ExponentialBackOff;
import ts.andrey.orchestrator.domain.metrics.OrchestratorMetrics;

import java.util.HashMap;

/**
 * Отдельная фабрика для событий саги: по одной записи, коммит после обработки, ретраи с паузой.
 * Общие SPRING_KAFKA_* из .env (batch-режим, max-poll-records для коллекторов) сюда не попадают.
 */
@Slf4j
@Configuration
public class KafkaConsumerConfig {

    public static final String SAGA_LISTENER_FACTORY = "sagaListenerFactory";

    private static final int MAX_POLL_RECORDS = 50;
    private static final long INITIAL_BACKOFF_MS = 1_000;
    private static final double BACKOFF_MULTIPLIER = 2.0;
    private static final long MAX_BACKOFF_MS = 30_000;
    // меньше max.poll.interval.ms (5 мин): ретраи идут в потоке консьюмера
    private static final long MAX_ELAPSED_MS = 120_000;

    @Bean
    public NewTopic commandExpiredTopic(
            @Value("${orchestrator.kafka.command-expired-topic}") String topic,
            @Value("${orchestrator.kafka.command-expired-partitions:3}") int partitions,
            @Value("${orchestrator.kafka.command-expired-replicas:1}") int replicas
    ) {
        return TopicBuilder.name(topic).partitions(partitions).replicas(replicas).build();
    }

    @Bean
    public ConcurrentKafkaListenerContainerFactory<String, Object> sagaListenerFactory(
            KafkaProperties kafkaProperties,
            OrchestratorMetrics orchestratorMetrics,
            @Value("${spring.application.name}") String groupId,
            @Value("${orchestrator.kafka.schema-registry-url}") String schemaRegistryUrl
    ) {
        final var props = new HashMap<>(kafkaProperties.buildConsumerProperties(null));
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, MAX_POLL_RECORDS);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class);
        props.put(ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, KafkaAvroDeserializer.class);
        props.put(KafkaAvroDeserializerConfig.SCHEMA_REGISTRY_URL_CONFIG, schemaRegistryUrl);
        props.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, true);

        final var factory = new ConcurrentKafkaListenerContainerFactory<String, Object>();
        factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(props));
        factory.setBatchListener(false);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        // продолжает трейс router-manager-service из заголовка traceparent
        factory.getContainerProperties().setObservationEnabled(true);

        final var backOff = new ExponentialBackOff(INITIAL_BACKOFF_MS, BACKOFF_MULTIPLIER);
        backOff.setMaxInterval(MAX_BACKOFF_MS);
        backOff.setMaxElapsedTime(MAX_ELAPSED_MS);
        factory.setCommonErrorHandler(new DefaultErrorHandler((consumerRecord, ex) -> {
            log.error("КОМПЕНСАЦИЯ НЕ УДАЛАСЬ после ретраев: {} (key={}, offset={}) — устройство осталось "
                            + "в UPDATING, нужен ручной rollback", consumerRecord.topic(), consumerRecord.key(),
                    consumerRecord.offset(), ex);
            orchestratorMetrics.expiredCommandCompensationFailed();
        }, backOff));
        return factory;
    }

}
