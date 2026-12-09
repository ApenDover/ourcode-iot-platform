package ts.andrey.iotcommon.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.stream.StreamSupport;

/**
 * Трейсинг batch-слушателей Kafka. Observation spring-kafka работает только для record-слушателей,
 * поэтому без этого обработка пачки (запись в БД, отправка дальше) начинала новый трейс.
 * <p>
 * Пачка — это много входящих трейсов, у span один родитель. По семантике OpenTelemetry для
 * messaging создаётся span CONSUMER с link на трейс каждого сообщения; если пачка целиком из одного
 * трейса — он становится родителем. Внутри span текущий, и все вложенные observation — его дети.
 */
@Component
public class KafkaBatchTracing {

    /** У OTel SDK лимит по умолчанию 128 link на span — остальные всё равно отбросятся. */
    private static final int MAX_LINKS = 128;

    private static final TextMapGetter<Headers> HEADERS_GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Headers headers) {
            return StreamSupport.stream(headers.spliterator(), false).map(Header::key).toList();
        }

        @Override
        public String get(Headers headers, String key) {
            if (headers == null) {
                return null;
            }
            final var header = headers.lastHeader(key);
            return header == null || header.value() == null
                    ? null : new String(header.value(), StandardCharsets.UTF_8);
        }
    };

    private final OpenTelemetry openTelemetry;

    public KafkaBatchTracing(ObjectProvider<OpenTelemetry> openTelemetry) {
        this.openTelemetry = openTelemetry.getIfAvailable(OpenTelemetry::noop);
    }

    public <K, V> void inBatchSpan(ConsumerRecords<K, V> records, Consumer<ConsumerRecords<K, V>> handler) {
        final var topic = records.partitions().isEmpty()
                ? "kafka" : records.partitions().iterator().next().topic();
        final var propagator = openTelemetry.getPropagators().getTextMapPropagator();
        final var builder = openTelemetry.getTracer("ts.andrey.iotcommon.kafka")
                .spanBuilder(topic + " process")
                .setSpanKind(SpanKind.CONSUMER)
                .setAttribute("messaging.system", "kafka")
                .setAttribute("messaging.destination.name", topic)
                .setAttribute(AttributeKey.longKey("messaging.batch.message_count"), (long) records.count());

        String singleTraceId = null;
        boolean sameTrace = true;
        Context firstContext = null;
        int links = 0;
        for (ConsumerRecord<K, V> consumerRecord : records) {
            final var extracted = propagator.extract(Context.root(), consumerRecord.headers(), HEADERS_GETTER);
            final var spanContext = Span.fromContext(extracted).getSpanContext();
            if (!spanContext.isValid()) {
                sameTrace = false;
                continue;
            }
            if (firstContext == null) {
                firstContext = extracted;
                singleTraceId = spanContext.getTraceId();
            } else if (!spanContext.getTraceId().equals(singleTraceId)) {
                sameTrace = false;
            }
            if (links < MAX_LINKS) {
                builder.addLink(spanContext);
                links++;
            }
        }
        builder.setParent(sameTrace && firstContext != null ? firstContext : Context.root());

        final var span = builder.startSpan();
        try (var ignored = span.makeCurrent()) {
            handler.accept(records);
        } catch (RuntimeException ex) {
            span.recordException(ex);
            span.setStatus(StatusCode.ERROR);
            throw ex;
        } finally {
            span.end();
        }
    }

}
