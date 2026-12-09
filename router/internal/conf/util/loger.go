package util

import (
	"context"
	"log/slog"
	"os"
	"router-manager-service/internal/conf/logutil"
	"sync"

	"go.opentelemetry.io/otel/trace"
)

const envProd = "prod"

// baseLogger создаётся один раз: GetLogger вызывается на каждый запрос и каждую запись в лог,
// пересоздавать handler и перечитывать env на каждом вызове — лишние аллокации под нагрузкой.
var baseLogger = sync.OnceValue(newBaseLogger)

func newBaseLogger() *slog.Logger {
	cfg := logutil.LoadConfig()
	var logLevel slog.Level
	switch cfg.Level {
	case "DEBUG":
		logLevel = slog.LevelDebug
	case "WARN":
		logLevel = slog.LevelWarn
	case "ERROR":
		logLevel = slog.LevelError
	default:
		logLevel = slog.LevelInfo
	}
	opts := &slog.HandlerOptions{Level: logLevel}
	if cfg.Profile == envProd {
		return slog.New(slog.NewJSONHandler(os.Stdout, opts))
	}
	return slog.New(slog.NewTextHandler(os.Stdout, opts))
}

// GetLogger возвращает логгер с traceId/spanId из ctx, если в нём есть span.
func GetLogger(ctx context.Context) *slog.Logger {
	log := baseLogger()
	span := trace.SpanFromContext(ctx)
	sc := span.SpanContext()

	if sc.HasTraceID() && sc.HasSpanID() {
		log = log.With(
			slog.String("traceId", sc.TraceID().String()),
			slog.String("spanId", sc.SpanID().String()),
		)
	}

	return log
}
