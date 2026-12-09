package service

import (
	"context"
	"fmt"
	"log/slog"
	"router-manager-service/internal/conf/util"
	"router-manager-service/internal/core/domain"
	"time"

	"router-manager-service/internal/metrics"
	"router-manager-service/internal/ports"

	"github.com/google/uuid"
	"github.com/prometheus/client_golang/prometheus"
)

type ManagerService struct {
	dataPort         ports.DataPort
	routerRepository ports.RouterPort
	redisRouters     ports.CachePort
	events           ports.CommandEventPort
}

func NewManagerService(dataPort ports.DataPort, routerPort ports.RouterPort, cachePort ports.CachePort,
	events ports.CommandEventPort) *ManagerService {
	return &ManagerService{
		dataPort:         dataPort,
		routerRepository: routerPort,
		redisRouters:     cachePort,
		events:           events,
	}
}

func (m *ManagerService) CreateCommand(ctx context.Context, serial string, commandType string, payload map[string]any) (domain.CommandOut, error) {
	log := util.GetLogger(ctx)
	timer := prometheus.NewTimer(metrics.MethodDuration.WithLabelValues("CreateCommand"))
	defer timer.ObserveDuration()

	router, err := m.resolveRouter(ctx, serial)
	if err != nil {
		metrics.CommandErrors.WithLabelValues("CreateCommands").Inc()
		return domain.CommandOut{}, fmt.Errorf("не удалось получить роутер %s: %w", serial, err)
	}

	cmd := domain.Command{
		ID:          uuid.New(),
		RouterID:    router.ID,
		CommandType: commandType,
		Payload:     payload,
		Status:      domain.CommandStatusPending,
		CreatedAt:   time.Now(),
	}

	log.Info("Создание команды: " + cmd.String())

	if errCreateCommand := m.dataPort.CreateCommands(ctx, []domain.Command{cmd}); errCreateCommand != nil {
		log.Error("Не смог создать команду для роутера",
			slog.String("router-serial", router.SerialNumber),
			slog.String("router-uuid", router.ID.String()),
			slog.String("error", errCreateCommand.Error()))
		metrics.CommandErrors.WithLabelValues("CreateCommands").Inc()
		return domain.CommandOut{}, errCreateCommand
	}

	metrics.CommandsSent.WithLabelValues("CreateCommand").Inc()
	return domain.CommandOut{
		ID:           cmd.ID,
		SerialNumber: serial,
		CommandType:  cmd.CommandType,
		Payload:      cmd.Payload,
		Status:       cmd.Status,
		CreatedAt:    cmd.CreatedAt,
	}, nil
}

func (m *ManagerService) CreateCommandForAll(ctx context.Context, commandType string, payload map[string]any) ([]domain.CommandOut, error) {
	timer := prometheus.NewTimer(metrics.MethodDuration.WithLabelValues("CreateCommandForAll"))
	defer timer.ObserveDuration()

	routers, errGetAll := m.routerRepository.GetAllRouters(ctx)
	if errGetAll != nil {
		return nil, errGetAll
	}

	now := time.Now()
	cmds := make([]domain.Command, 0, len(routers))
	results := make([]domain.CommandOut, 0, len(routers))
	for _, r := range routers {
		cmd := domain.Command{
			ID:          uuid.New(),
			RouterID:    r.ID,
			CommandType: commandType,
			Payload:     payload,
			Status:      domain.CommandStatusPending,
			CreatedAt:   now,
		}
		cmds = append(cmds, cmd)
		results = append(results, domain.CommandOut{
			ID:           cmd.ID,
			SerialNumber: r.SerialNumber,
			CommandType:  cmd.CommandType,
			Payload:      cmd.Payload,
			Status:       cmd.Status,
			CreatedAt:    cmd.CreatedAt,
		})
	}

	if err := m.dataPort.CreateCommands(ctx, cmds); err != nil {
		metrics.CommandErrors.WithLabelValues("CreateCommandForAll").Inc()
		return nil, err
	}

	metrics.CommandsSent.WithLabelValues("CreateCommandForAll").Add(float64(len(cmds)))
	return results, nil
}

func (m *ManagerService) GetPendingCommandsAndMarkItSent(ctx context.Context, serial string) ([]domain.CommandOut, error) {
	timer := prometheus.NewTimer(metrics.MethodDuration.WithLabelValues("PollCommand"))
	defer timer.ObserveDuration()

	pending, err := m.dataPort.PollCommands(ctx, serial)
	if err != nil {
		metrics.CommandErrors.WithLabelValues("PollCommands").Inc()
		return nil, err
	}

	results := make([]domain.CommandOut, len(pending))
	now := time.Now()
	for i, cmd := range pending {
		results[i] = domain.CommandOut{
			ID:           cmd.ID,
			SerialNumber: serial,
			CommandType:  cmd.CommandType,
			Payload:      cmd.Payload,
			Status:       domain.CommandStatusSent,
			CreatedAt:    cmd.CreatedAt,
			SentAt:       &now,
		}
	}
	metrics.CommandsPolled.Inc()
	return results, nil
}

func (m *ManagerService) AckCommand(ctx context.Context, serial string, commandId uuid.UUID) error {
	timer := prometheus.NewTimer(metrics.MethodDuration.WithLabelValues("AckCommand"))
	defer timer.ObserveDuration()

	if err := m.dataPort.AckCommand(ctx, serial, commandId); err != nil {
		metrics.CommandErrors.WithLabelValues("AckCommand").Inc()
		return err
	}
	metrics.CommandsAcked.Inc()
	return nil
}

// ExpireBatchSize — сколько протухших команд обрабатывается в одной транзакции.
const ExpireBatchSize = 500

// ExpireCommands переводит протухшие команды в ERROR и публикует о них событие, по которому
// инициатор откатывает свои изменения. Работает пачками, пока протухшие не кончатся или не истечёт ctx.
func (m *ManagerService) ExpireCommands(ctx context.Context, sentTimeout, pendingTimeout time.Duration) (int, error) {
	timer := prometheus.NewTimer(metrics.MethodDuration.WithLabelValues("ExpireCommands"))
	defer timer.ObserveDuration()

	total := 0
	for {
		n, err := m.dataPort.ExpireCommands(ctx, sentTimeout, pendingTimeout, ExpireBatchSize, m.events.PublishExpired)
		total += n
		metrics.CommandsExpired.Add(float64(n))
		if err != nil {
			metrics.CommandErrors.WithLabelValues("ExpireCommands").Inc()
			return total, err
		}
		if n < ExpireBatchSize {
			return total, nil
		}
	}
}

// resolveRouter ищет роутер в Redis, затем в Postgres и только если его нет нигде — регистрирует.
// Промах или ошибка Redis не должны порождать новый id для уже существующего роутера.
func (m *ManagerService) resolveRouter(ctx context.Context, serial string) (*domain.Router, error) {
	log := util.GetLogger(ctx)

	router, errRedis := m.redisRouters.GetRouter(ctx, serial)
	if errRedis != nil {
		metrics.RouterErrors.WithLabelValues("get-redis").Inc()
		log.Warn("Redis недоступен, ищу роутер в БД",
			slog.String("router_serial", serial), slog.String("error", errRedis.Error()))
	}
	if router != nil {
		return router, nil
	}

	router, err := m.routerRepository.GetBySerial(ctx, serial)
	if err != nil {
		metrics.RouterErrors.WithLabelValues("get-database").Inc()
		return nil, err
	}
	if router == nil {
		router, err = m.saveRouter(ctx, serial)
		if err != nil {
			return nil, err
		}
		log.Info("роутер зарегистрирован",
			slog.String("router-serial", router.SerialNumber),
			slog.String("router-uuid", router.ID.String()))
	}

	if errSet := m.redisRouters.SetRouter(ctx, *router, 0); errSet != nil {
		metrics.RouterErrors.WithLabelValues("save-redis").Inc()
		log.Error("Ошибка сохранения роутера в редис",
			slog.String("error", errSet.Error()), slog.String("router_serial", serial))
	}
	return router, nil
}

func (m *ManagerService) saveRouter(ctx context.Context, serial string) (*domain.Router, error) {
	timer := prometheus.NewTimer(metrics.MethodDuration.WithLabelValues("SaveRouter"))
	defer timer.ObserveDuration()

	saved, err := m.routerRepository.Save(ctx, domain.Router{
		ID:           uuid.New(),
		SerialNumber: serial,
		CreatedAt:    time.Now(),
	})
	if err != nil {
		metrics.RouterErrors.WithLabelValues("save-database").Inc()
		return nil, err
	}
	return saved, nil
}
