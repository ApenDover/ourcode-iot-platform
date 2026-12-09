package app

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"net/http"
	genproto "router-manager-service/internal/ports/genproto"
	"sync"
	"time"

	"router-manager-service/config"
	"router-manager-service/internal/adapters/innergrpc"
	"router-manager-service/internal/adapters/innerkafka"
	"router-manager-service/internal/conf/util"

	"github.com/google/uuid"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
	"google.golang.org/protobuf/encoding/protojson"
	"google.golang.org/protobuf/types/known/structpb"
)

const kafkaSendTimeout = 10 * time.Second

type Dependencies struct {
	Config *config.Config
}

type App struct {
	ctx           context.Context
	cancel        context.CancelFunc
	wg            sync.WaitGroup
	deps          *Dependencies
	gClient       *innergrpc.Client
	kafkaProducer *innerkafka.Producer
	shutdownOnce  sync.Once
}

func New(ctx context.Context, deps *Dependencies) (*App, error) {
	ctx, cancel := context.WithCancel(ctx)

	grpcClient, err := innergrpc.New(ctx, deps.Config.GRPCServerAddress+":"+deps.Config.GRPCPort)
	if err != nil {
		cancel()
		return nil, fmt.Errorf("failed to create gRPC client: %w", err)
	}

	app := &App{
		ctx:     ctx,
		cancel:  cancel,
		deps:    deps,
		gClient: grpcClient,
	}

	if err := app.initKafka(); err != nil {
		cancel()
		return nil, fmt.Errorf("failed to init Kafka: %w", err)
	}

	return app, nil
}

func (a *App) initKafka() error {
	log := util.GetLogger(a.ctx)

	if a.deps.Config.BootstrapServers == "" || a.deps.Config.Topic == "" {
		log.Info("Kafka config not provided, skipping Kafka initialization")
		return nil
	}

	if a.deps.Config.SchemaRegistryURL != "" {
		resp, err := http.Get(a.deps.Config.SchemaRegistryURL + "/config")
		if err != nil {
			log.Warn("Cannot connect to Schema Registry", slog.String("error", err.Error()))
		} else {
			defer resp.Body.Close()
			log.Info("Successfully connected to Schema Registry")
		}
	}

	kafkaProducer, err := innerkafka.NewProducer(a.deps.Config, log)
	if err != nil {
		return fmt.Errorf("failed to create kafka producer: %w", err)
	}

	a.kafkaProducer = kafkaProducer
	log.Info("Kafka producer with Schema Registry initialized",
		slog.String("bootstrap_servers", a.deps.Config.BootstrapServers),
		slog.String("topic", a.deps.Config.Topic),
		slog.String("schema_registry", a.deps.Config.SchemaRegistryURL),
	)

	return nil
}

func (a *App) Start() error {
	a.startBackgroundTasks()

	log := util.GetLogger(a.ctx)

	fields := []any{
		slog.String("server_address", a.deps.Config.GRPCServerAddress),
		slog.String("router_serial", a.deps.Config.RouterSerial),
	}

	if a.kafkaProducer != nil {
		fields = append(fields, slog.Bool("kafka_enabled", true))
	}

	log.Info("App started with gRPC client", fields...)

	return nil
}

func (a *App) startBackgroundTasks() {
	a.wg.Add(1)
	go func() {
		defer a.wg.Done()
		a.scheduledRequestWorker()
	}()
}

func (a *App) scheduledRequestWorker() {
	ticker := time.NewTicker(a.deps.Config.PollInterval)
	defer ticker.Stop()

	log := util.GetLogger(a.ctx)
	log.Info("Запущен worker для отправки запросов по расписанию",
		slog.String("poll_interval", a.deps.Config.PollInterval.String()),
	)

	a.pollAndReportStatus()
	for {
		select {
		case <-a.ctx.Done():
			log.Info("Worker остановлен")
			return
		case <-ticker.C:
			a.pollAndReportStatus()
		}
	}
}

var tracer = otel.Tracer("router")

// pollAndReportStatus забирает команды и отправляет heartbeat-событие STATUS.
// Каждый цикл — отдельный трейс: poll (gRPC) → команды → события в Kafka.
func (a *App) pollAndReportStatus() {
	ctx, span := tracer.Start(a.ctx, "router poll cycle",
		trace.WithAttributes(attribute.String("router.serial", a.deps.Config.RouterSerial)))
	defer span.End()

	a.sendGRPCRequests(ctx)
	if err := a.sendDeviceEvents(ctx, a.newDeviceEvent("STATUS", `{"STATUS": "online"}`, "Office A", false)); err != nil {
		span.RecordError(err)
		util.GetLogger(ctx).Warn("Не удалось отправить STATUS событие", slog.String("error", err.Error()))
	}
}

func (a *App) newDeviceEvent(eventType, payload, meta string, update bool) innerkafka.DeviceEvent {
	now := time.Now()
	return innerkafka.DeviceEvent{
		EventID:   uuid.New().String(),
		Timestamp: now,
		Type:      eventType,
		Payload:   payload,
		Device: innerkafka.Device{
			DeviceId:   a.deps.Config.RouterSerial,
			DeviceType: "ROUTER",
			Meta:       meta,
			CreatedAt:  now,
			Update:     update,
		},
	}
}

func (a *App) sendGRPCRequests(ctx context.Context) {
	log := util.GetLogger(ctx)

	routerSerial := a.deps.Config.RouterSerial
	log.Debug("Poll process start", slog.String("router-serial", routerSerial))
	resp, err := a.gClient.PollCommands(ctx, routerSerial)
	if err != nil {
		trace.SpanFromContext(ctx).RecordError(err)
		log.Error("Poll commands failed",
			slog.String("router_serial", routerSerial),
			slog.String("error", err.Error()),
		)
		return
	}

	processedCount := 0
	for _, cmd := range resp.Commands {
		if a.handleCommand(ctx, cmd) {
			processedCount++
		}
	}

	if processedCount > 0 {
		log.Info("Successfully processed commands",
			slog.Int("processed_count", processedCount),
			slog.Int("total_commands", len(resp.Commands)),
		)
	}
}

// handleCommand выполняет команду и подтверждает её. Без ACK команда останется SENT
// и router-manager-service переведёт её в ERROR по таймауту, а сага откатит изменения.
func (a *App) handleCommand(ctx context.Context, cmd *genproto.Command) bool {
	ctx, span := tracer.Start(ctx, "router command "+cmd.CommandType,
		trace.WithAttributes(
			attribute.String("command.id", cmd.Id),
			attribute.String("command.type", cmd.CommandType),
		))
	defer span.End()

	log := util.GetLogger(ctx)
	log.Info("Received command",
		slog.String("command_id", cmd.Id),
		slog.String("command_type", cmd.CommandType),
		slog.String("router_serial", cmd.RouterSerial),
	)

	if err := a.processCommand(ctx, cmd); err != nil {
		span.RecordError(err)
		span.SetStatus(codes.Error, err.Error())
		log.Error("Failed to process command, не подтверждаю её",
			slog.String("command_id", cmd.Id),
			slog.String("error", err.Error()),
		)
		return false
	}

	if _, err := a.gClient.AckCommand(ctx, a.deps.Config.RouterSerial, cmd.Id); err != nil {
		span.RecordError(err)
		span.SetStatus(codes.Error, err.Error())
		log.Error("Failed to ack command",
			slog.String("command_id", cmd.Id),
			slog.String("error", err.Error()),
		)
		return false
	}
	return true
}

func (a *App) sendDeviceEvents(ctx context.Context, deviceEvent innerkafka.DeviceEvent) error {
	if a.kafkaProducer == nil {
		return fmt.Errorf("kafka producer не инициализирован")
	}
	ctx, cancel := context.WithTimeout(ctx, kafkaSendTimeout)
	defer cancel()
	if err := a.kafkaProducer.SendDeviceEvent(ctx, &deviceEvent); err != nil {
		return fmt.Errorf("event %s: %w", deviceEvent.EventID, err)
	}

	util.GetLogger(ctx).Debug("Device event sent to Kafka",
		slog.String("eventId", deviceEvent.EventID),
		slog.String("deviceId", deviceEvent.Device.DeviceId),
		slog.String("type", deviceEvent.Type),
	)
	return nil
}

// processCommand выполняет команду и сообщает результат TECH-событием.
// TECH-событие с update=true закрывает сагу: device-collector переводит устройство в READY.
func (a *App) processCommand(ctx context.Context, cmd *genproto.Command) error {
	payload := structToJSON(cmd.GetPayload())
	meta := payload
	if cmd.CommandType == "UPDATE_VERSION" {
		meta = "SUCCESS_UPDATED"
	}
	eventPayload := fmt.Sprintf(`{"success": "true", "command_id": %q, "command_type": %q, "payload": %s}`,
		cmd.Id, cmd.CommandType, payload)

	return a.sendDeviceEvents(ctx, a.newDeviceEvent("TECH", eventPayload, meta, true))
}

func (a *App) Stop() {
	a.shutdownOnce.Do(a.gracefulShutdown)
}

func (a *App) gracefulShutdown() {
	log := util.GetLogger(a.ctx)
	log.Info("Начинаю graceful shutdown")

	if a.gClient != nil {
		if err := a.gClient.Close(); err != nil {
			log.Error("Failed to close gRPC client", slog.String("error", err.Error()))
		} else {
			log.Info("gRPC client closed")
		}
	}

	if a.kafkaProducer != nil {
		a.kafkaProducer.Close()
		log.Info("Kafka producer closed")
	}

	a.cancel()
	a.waitForShutdown(log)

	log.Info("Graceful shutdown завершен")
}

func (a *App) waitForShutdown(log *slog.Logger) {
	shutdownChan := make(chan struct{})

	go func() {
		a.wg.Wait()
		close(shutdownChan)
	}()

	select {
	case <-shutdownChan:
		log.Info("Все горутины завершены")
	case <-time.After(30 * time.Second):
		log.Warn("Таймаут graceful shutdown истек")
	}
}

func structToJSON(s *structpb.Struct) string {
	if s == nil {
		return "{}"
	}

	marshaler := protojson.MarshalOptions{
		EmitUnpopulated: false,
	}

	jsonBytes, err := marshaler.Marshal(s)
	if err != nil {
		if m := s.AsMap(); m != nil {
			if bytes, err := json.Marshal(m); err == nil {
				return string(bytes)
			}
		}
		return "{}"
	}

	return string(jsonBytes)
}
