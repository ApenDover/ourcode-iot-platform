package ports

import (
	"context"
	"router-manager-service/internal/core/domain"
)

type RouterPort interface {
	EnsureRoutersExist(ctx context.Context, serials []string) error
	// GetBySerial возвращает (nil, nil), если роутера с таким serial нет
	GetBySerial(ctx context.Context, serial string) (*domain.Router, error)
	GetAllRoutersBySerials(ctx context.Context, serials []string) ([]*domain.Router, error)
	UpdateSeenAt(ctx context.Context, serials []string) error
	GetAllRouters(ctx context.Context) ([]*domain.Router, error)
	// Save регистрирует роутер; если serial уже есть, возвращает существующую запись (её id, а не переданный)
	Save(ctx context.Context, router domain.Router) (*domain.Router, error)
}
