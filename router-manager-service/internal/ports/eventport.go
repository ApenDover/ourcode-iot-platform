package ports

import (
	"context"
	"router-manager-service/internal/core/domain"
)

// CommandEventPort публикует события о жизненном цикле команд.
type CommandEventPort interface {
	PublishExpired(ctx context.Context, cmds []domain.ExpiredCommand) error
}
