package ts.andrey.iotcommon.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KafkaBatchTracingTest {

    private static final String TOPIC = "events";
    private static final String TRACE_A = "0af7651916cd43dd8448eb211c80319c";
    private static final String TRACE_B = "4bf92f3577b34da6a3ce929d0e0e4736";

    private InMemorySpanExporter exporter;
    private KafkaBatchTracing tracing;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        exporter = InMemorySpanExporter.create();
        final OpenTelemetry openTelemetry = OpenTelemetrySdk.builder()
                .setTracerProvider(SdkTracerProvider.builder()
                        .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                        .build())
                .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
                .build();
        final ObjectProvider<OpenTelemetry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(any())).thenReturn(openTelemetry);
        tracing = new KafkaBatchTracing(provider);
    }

    @Test
    void batchFromOneTraceContinuesIt() {
        final var current = new AtomicReference<String>();

        tracing.inBatchSpan(records(traceparent(TRACE_A, "00f067aa0ba902b7"),
                        traceparent(TRACE_A, "00f067aa0ba902b8")),
                batch -> current.set(Span.current().getSpanContext().getTraceId()));

        final var span = exporter.getFinishedSpanItems().getFirst();
        assertEquals(TRACE_A, span.getTraceId(), "пачка из одного трейса продолжает его");
        assertEquals(TRACE_A, current.get(), "внутри обработчика span текущий — вложенные span станут его детьми");
        assertEquals(SpanKind.CONSUMER, span.getKind());
        assertEquals(2, span.getLinks().size());
        assertEquals(TOPIC + " process", span.getName());
    }

    @Test
    void mixedBatchStartsNewTraceWithLinksToEveryMessage() {
        tracing.inBatchSpan(records(traceparent(TRACE_A, "00f067aa0ba902b7"),
                traceparent(TRACE_B, "00f067aa0ba902b9"), null), batch -> { });

        final var span = exporter.getFinishedSpanItems().getFirst();
        assertFalse(List.of(TRACE_A, TRACE_B).contains(span.getTraceId()));
        assertEquals(2, span.getLinks().size(), "по ссылке на каждый входящий трейс, без заголовка — пропуск");
        assertTrue(span.getLinks().stream().anyMatch(l -> l.getSpanContext().getTraceId().equals(TRACE_B)));
    }

    @Test
    void handlerErrorMarksSpan() {
        try {
            tracing.inBatchSpan(records((String) null), batch -> {
                throw new IllegalStateException("db down");
            });
        } catch (IllegalStateException ignored) {
            // ожидаемо: исключение пробрасывается слушателю
        }

        final var span = exporter.getFinishedSpanItems().getFirst();
        assertEquals(io.opentelemetry.api.trace.StatusCode.ERROR, span.getStatus().getStatusCode());
        assertEquals(1, span.getEvents().size());
    }

    private static String traceparent(String traceId, String spanId) {
        return "00-" + traceId + "-" + spanId + "-01";
    }

    private static ConsumerRecords<String, String> records(String... traceparents) {
        final var partition = new TopicPartition(TOPIC, 0);
        final var list = new java.util.ArrayList<ConsumerRecord<String, String>>();
        long offset = 0;
        for (String traceparent : traceparents) {
            final var headers = new RecordHeaders();
            Optional.ofNullable(traceparent).ifPresent(tp ->
                    headers.add("traceparent", tp.getBytes(StandardCharsets.UTF_8)));
            list.add(new ConsumerRecord<>(TOPIC, 0, offset++, ConsumerRecord.NO_TIMESTAMP,
                    org.apache.kafka.common.record.TimestampType.NO_TIMESTAMP_TYPE,
                    ConsumerRecord.NULL_SIZE, ConsumerRecord.NULL_SIZE, "k", "v", headers, Optional.empty()));
        }
        return new ConsumerRecords<>(Map.of(partition, list));
    }

}
