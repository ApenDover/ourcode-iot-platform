package ports

import (
	"context"
	"github.com/google/uuid"
	"router-manager-service/internal/core/domain"
	"time"
)

type DataPort interface {
	CreateCommands(ctx context.Context, cmds []domain.Command) error
	PollCommands(ctx context.Context, routerSerial string) ([]domain.Command, error)
	AckCommand(ctx context.Context, routerSerial string, commandId uuid.UUID) error
	// ExpireCommands берёт до limit протухших команд под блокировку, вызывает publish и только после
	// его успеха переводит их в ERROR. Возвращает число обработанных команд.
	ExpireCommands(ctx context.Context, sentTimeout, pendingTimeout time.Duration, limit int,
		publish func(ctx context.Context, cmds []domain.ExpiredCommand) error) (int, error)
}
