package app

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	routermanager "router-manager-service/internal/ports/genproto"
	"sync"
	"time"

	"go.opentelemetry.io/contrib/instrumentation/google.golang.org/grpc/otelgrpc"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/attribute"
	otelcodes "go.opentelemetry.io/otel/codes"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/reflection"
	"google.golang.org/grpc/status"

	"router-manager-service/config"
	"router-manager-service/internal/adapters/innergrpc"
	"router-manager-service/internal/conf/util"
	"router-manager-service/internal/ports"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/prometheus/client_golang/prometheus/promhttp"
	"github.com/redis/go-redis/v9"
	"google.golang.org/grpc"
)

type Dependencies struct {
	DBPool      *pgxpool.Pool
	RedisClient *redis.Client
	Events      ports.CommandEventPort
	Config      *config.Config
}

type App struct {
	ctx            context.Context
	cancel         context.CancelFunc
	wg             sync.WaitGroup
	grpcServer     *grpc.Server
	grpcListener   net.Listener
	metricsServer  *http.Server
	managerService *innergrpc.Server
	deps           *Dependencies
	shutdownOnce   sync.Once
}

func New(ctx context.Context, deps *Dependencies) *App {
	ctx, cancel := context.WithCancel(ctx)

	return &App{
		ctx:    ctx,
		cancel: cancel,
		deps:   deps,
	}
}

func (a *App) Start() error {

	if err := a.initGRPCServer(); err != nil {
		return fmt.Errorf("ошибка инициализации gRPC сервера: %w", err)
	}

	if err := a.initMetricsServer(); err != nil {
		return fmt.Errorf("ошибка инициализации metrics сервера: %w", err)
	}

	a.startBackgroundTasks()

	if err := a.startServers(); err != nil {
		return fmt.Errorf("ошибка старта серверов: %w", err)
	}

	return nil
}

func (a *App) initGRPCServer() error {
	a.managerService = innergrpc.NewServer(a.deps.DBPool, a.deps.RedisClient, a.deps.Events)

	port := a.deps.Config.GRPCPort

	listener, err := net.Listen("tcp", ":"+port)
	if err != nil {
		return fmt.Errorf("ошибка создания gRPC listener: %w", err)
	}
	a.grpcListener = listener
	a.grpcServer = a.createGRPCServer()

	routermanager.RegisterRouterManagerServiceServer(a.grpcServer, a.managerService)
	reflection.Register(a.grpcServer)

	log := util.GetLogger(a.ctx)
	log.Info("gRPC сервер инициализирован с рефлексией",
		slog.String("port", port),
		slog.String("address", listener.Addr().String()),
	)

	return nil
}

func (a *App) createGRPCServer() *grpc.Server {
	return grpc.NewServer(
		grpc.StatsHandler(otelgrpc.NewServerHandler()),
		grpc.ChainUnaryInterceptor(
			a.loggingInterceptor(),
			a.recoveryInterceptor(),
		),
	)
}

func (a *App) loggingInterceptor() grpc.UnaryServerInterceptor {
	return func(
		ctx context.Context,
		req interface{},
		info *grpc.UnaryServerInfo,
		handler grpc.UnaryHandler,
	) (interface{}, error) {
		log := util.GetLogger(ctx)
		startTime := time.Now()

		log.Debug("gRPC request started",
			slog.String("method", info.FullMethod),
			slog.String("start_time", startTime.Format(time.RFC3339)),
		)

		resp, err := handler(ctx, req)
		duration := time.Since(startTime)

		level := slog.LevelDebug
		if err != nil {
			level = slog.LevelError
		}

		log.Log(ctx, level, "gRPC request completed",
			slog.String("method", info.FullMethod),
			slog.String("duration", duration.String()),
			slog.String("error", fmt.Sprintf("%v", err)),
		)

		return resp, err
	}
}

func (a *App) recoveryInterceptor() grpc.UnaryServerInterceptor {
	return func(
		ctx context.Context,
		req interface{},
		info *grpc.UnaryServerInfo,
		handler grpc.UnaryHandler,
	) (resp interface{}, err error) {
		defer func() {
			if r := recover(); r != nil {
				log := util.GetLogger(ctx)
				log.Error("gRPC server panic recovered",
					slog.String("method", info.FullMethod),
					slog.Any("panic", r),
				)
				err = status.Errorf(codes.Internal, "internal server error")
			}
		}()

		return handler(ctx, req)
	}
}

func (a *App) initMetricsServer() error {
	port := a.deps.Config.MetricsPort
	if port == "" {
		port = "9090"
	}

	a.metricsServer = &http.Server{
		Addr:         fmt.Sprintf(":%s", port),
		Handler:      promhttp.Handler(),
		ReadTimeout:  5 * time.Second,
		WriteTimeout: 10 * time.Second,
		IdleTimeout:  15 * time.Second,
	}
	return nil
}

func (a *App) startBackgroundTasks() {
	a.wg.Add(1)
	go a.runExpiredCommandsChecker()
}

func (a *App) runExpiredCommandsChecker() {
	defer a.wg.Done()

	log := util.GetLogger(a.ctx)
	period := a.deps.Config.CheckExpiredInterval
	expiredTime := a.deps.Config.TimeExpired

	if period <= 0 {
		log.Info("Отключена проверка просроченных команд")
		return
	}

	log.Info("Запускаю scheduller проверки просроченных команд",
		slog.String("period", period.String()),
		slog.String("expired_time", expiredTime.String()),
		slog.String("pending_expired_time", a.deps.Config.PendingExpired.String()),
	)

	ticker := time.NewTicker(period)
	defer ticker.Stop()

	for {
		select {
		case <-a.ctx.Done():
			log.Info("Останавливаю scheduller проверки просроченных команд")
			return
		case <-ticker.C:
			a.checkExpiredCommands(period, expiredTime, log)
		}
	}
}

func (a *App) checkExpiredCommands(period, expiredTime time.Duration, log *slog.Logger) {
	ctx, span := otel.Tracer("router-manager-service").Start(a.ctx, "ExpireCommands")
	defer span.End()
	ctx, cancel := context.WithTimeout(ctx, period/2)
	defer cancel()

	startTime := time.Now()
	expired, err := a.managerService.ManagerService.ExpireCommands(ctx, expiredTime, a.deps.Config.PendingExpired)
	duration := time.Since(startTime)
	span.SetAttributes(attribute.Int("commands.expired", expired))

	if err != nil {
		span.RecordError(err)
		span.SetStatus(otelcodes.Error, err.Error())
		if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
			log.Warn("проверка протухших команд не уложилась в интервал, продолжу на следующем тике",
				slog.Int("expired", expired), slog.String("reason", err.Error()))
		} else {
			log.Error("ошибка при обработке протухших команд",
				slog.Int("expired", expired), slog.String("error", err.Error()))
		}
		return
	}
	if expired > 0 {
		log.Info("протухшие команды переведены в ERROR и отправлены на откат",
			slog.Int("expired", expired), slog.Duration("duration", duration))
	}
}

func (a *App) startServers() error {
	serverErrors := make(chan error, 2)

	a.wg.Add(1)
	go func() {
		defer a.wg.Done()
		log := util.GetLogger(a.ctx)

		log.Info("Запускаю gRPC сервер", slog.String("address", a.grpcListener.Addr().String()))

		if err := a.grpcServer.Serve(a.grpcListener); err != nil && !errors.Is(err, grpc.ErrServerStopped) {
			log.Error("Ошибка gRPC сервера", slog.String("error", err.Error()))
			serverErrors <- fmt.Errorf("gRPC server failed: %w", err)
		}
	}()

	a.wg.Add(1)
	go func() {
		defer a.wg.Done()
		log := util.GetLogger(a.ctx)

		log.Info("Запускаю metrics сервер", slog.String("address", a.metricsServer.Addr))

		if err := a.metricsServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Error("Ошибка metrics сервера", slog.String("error", err.Error()))
			serverErrors <- fmt.Errorf("metrics server failed: %w", err)
		}
	}()

	time.Sleep(100 * time.Millisecond)

	select {
	case err := <-serverErrors:
		return err
	default:
		log := util.GetLogger(a.ctx)
		log.Info("Оба сервера запущены успешно")
		return nil
	}
}

func (a *App) Stop() {
	a.shutdownOnce.Do(a.gracefulShutdown)
}

func (a *App) gracefulShutdown() {
	log := util.GetLogger(a.ctx)
	log.Info("Начинаю graceful shutdown")

	a.cancel()
	a.stopServers(log)
	a.waitForShutdown(log)

	log.Info("Graceful shutdown завершен")
}

func (a *App) stopServers(log *slog.Logger) {
	if a.grpcServer != nil {
		log.Info("Stopping gRPC server")
		a.grpcServer.GracefulStop()
		log.Info("gRPC server stopped")
	}

	if a.metricsServer != nil {
		log.Info("останавливаю metrics сервер")
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()

		if err := a.metricsServer.Shutdown(ctx); err != nil {
			log.Error("не получилось остановить metrics сервер", slog.String("error", err.Error()))
		} else {
			log.Info("metrics сервер остановлен")
		}
	}
}

func (a *App) waitForShutdown(log *slog.Logger) {
	shutdownChan := make(chan struct{})

	go func() {
		a.wg.Wait()
		close(shutdownChan)
	}()

	select {
	case <-shutdownChan:
		log.Info("все горутинки завершены")
	case <-time.After(30 * time.Second):
		log.Warn("аккуратно завершиться не удалось, таймаут истек")
	}
}

func (a *App) GetGRPCAddress() string {
	if a.grpcListener == nil {
		return ""
	}
	return a.grpcListener.Addr().String()
}
