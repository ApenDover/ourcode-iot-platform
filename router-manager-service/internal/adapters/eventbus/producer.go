package eventbus

import (
	"context"
	_ "embed"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"router-manager-service/internal/core/domain"
	"router-manager-service/internal/ports"
	"time"

	"github.com/linkedin/goavro/v2"
	"github.com/riferrei/srclient"
	"github.com/segmentio/kafka-go"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/propagation"
	"go.opentelemetry.io/otel/trace"
)

// Копия iot-avro/src/main/avro/CommandExpired.avsc — схема одна на продюсера и консьюмеров.
//
//go:embed avro/CommandExpired.avsc
var commandExpiredSchema string

const avroMagicByte = 0

type Config struct {
	BootstrapServers  string
	SchemaRegistryURL string
	Topic             string
}

// Producer пишет CommandExpired в Kafka в формате Confluent (magic byte + id схемы + Avro).
type Producer struct {
	writer   *kafka.Writer
	codec    *goavro.Codec
	schemaID int
	topic    string
}

var _ ports.CommandEventPort = (*Producer)(nil)

func NewProducer(cfg Config) (*Producer, error) {
	codec, err := goavro.NewCodec(commandExpiredSchema)
	if err != nil {
		return nil, fmt.Errorf("avro-схема CommandExpired: %w", err)
	}
	// регистрация идемпотентна: для уже известной схемы Schema Registry вернёт её id
	schema, err := srclient.NewSchemaRegistryClient(cfg.SchemaRegistryURL).
		CreateSchema(cfg.Topic+"-value", commandExpiredSchema, srclient.Avro)
	if err != nil {
		return nil, fmt.Errorf("регистрация схемы %s-value: %w", cfg.Topic, err)
	}

	return &Producer{
		writer: &kafka.Writer{
			Addr:                   kafka.TCP(cfg.BootstrapServers),
			Topic:                  cfg.Topic,
			Balancer:               &kafka.Hash{}, // ключ — серийник роутера: события одного устройства по порядку
			RequiredAcks:           kafka.RequireAll,
			BatchTimeout:           10 * time.Millisecond,
			AllowAutoTopicCreation: true,
		},
		codec:    codec,
		schemaID: schema.ID(),
		topic:    cfg.Topic,
	}, nil
}

func (p *Producer) PublishExpired(ctx context.Context, cmds []domain.ExpiredCommand) error {
	ctx, span := otel.Tracer("router-manager-service").Start(ctx, p.topic+" publish",
		trace.WithSpanKind(trace.SpanKindProducer),
		trace.WithAttributes(
			attribute.String("messaging.system", "kafka"),
			attribute.String("messaging.destination.name", p.topic),
			attribute.Int("messaging.batch.message_count", len(cmds)),
		))
	defer span.End()

	msgs := make([]kafka.Message, 0, len(cmds))
	for _, cmd := range cmds {
		value, err := p.encode(cmd)
		if err != nil {
			span.RecordError(err)
			span.SetStatus(codes.Error, err.Error())
			return fmt.Errorf("команда %s: %w", cmd.ID, err)
		}
		msgs = append(msgs, kafka.Message{
			Key:     []byte(cmd.RouterSerial),
			Value:   value,
			Headers: traceHeaders(ctx),
		})
	}

	if err := p.writer.WriteMessages(ctx, msgs...); err != nil {
		span.RecordError(err)
		span.SetStatus(codes.Error, err.Error())
		return err
	}
	return nil
}

func (p *Producer) encode(cmd domain.ExpiredCommand) ([]byte, error) {
	payload := "{}"
	if cmd.Payload != nil {
		b, err := json.Marshal(cmd.Payload)
		if err != nil {
			return nil, err
		}
		payload = string(b)
	}
	avroData, err := p.codec.BinaryFromNative(nil, map[string]any{
		"commandId":      cmd.ID.String(),
		"routerSerial":   cmd.RouterSerial,
		"commandType":    cmd.CommandType,
		"payload":        payload,
		"previousStatus": string(cmd.PreviousStatus),
		"expiredAt":      cmd.ExpiredAt,
	})
	if err != nil {
		return nil, err
	}

	value := make([]byte, 5, 5+len(avroData))
	value[0] = avroMagicByte
	binary.BigEndian.PutUint32(value[1:5], uint32(p.schemaID))
	return append(value, avroData...), nil
}

// traceHeaders кладёт traceparent/baggage в заголовки: так обработка события в orchestrator
// продолжит трейс проверки протухших команд.
func traceHeaders(ctx context.Context) []kafka.Header {
	carrier := propagation.MapCarrier{}
	otel.GetTextMapPropagator().Inject(ctx, carrier)
	headers := make([]kafka.Header, 0, len(carrier))
	for k, v := range carrier {
		headers = append(headers, kafka.Header{Key: k, Value: []byte(v)})
	}
	return headers
}

func (p *Producer) Close() error {
	return p.writer.Close()
}
