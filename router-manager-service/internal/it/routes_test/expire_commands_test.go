package routes

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"router-manager-service/internal/adapters/db"
	"router-manager-service/internal/core/domain"
)

func TestExpireCommandsPublishesBeforeMarkingError(t *testing.T) {
	_, pool, terminate, err := SetupPostgresContainerPool(t)
	require.NoError(t, err)
	defer terminate()

	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()

	routerID := uuid.New()
	_, err = pool.Exec(ctx, `INSERT INTO routers (id, serial_number) VALUES ($1, 'SN-EXP')`, routerID)
	require.NoError(t, err)

	now := time.Now()
	sentExpired := insertCommand(t, ctx, pool, routerID, domain.CommandStatusSent, now.Add(-2*time.Hour), ptr(now.Add(-time.Hour)))
	pendingExpired := insertCommand(t, ctx, pool, routerID, domain.CommandStatusPending, now.Add(-48*time.Hour), nil)
	sentFresh := insertCommand(t, ctx, pool, routerID, domain.CommandStatusSent, now, ptr(now))
	pendingFresh := insertCommand(t, ctx, pool, routerID, domain.CommandStatusPending, now, nil)
	acked := insertCommand(t, ctx, pool, routerID, domain.CommandStatusAcked, now.Add(-48*time.Hour), ptr(now.Add(-48*time.Hour)))

	adapter := db.NewPostgresCommonAdapter(pool)

	// Kafka недоступна — статусы не меняются, иначе откат потеряется
	n, err := adapter.ExpireCommands(ctx, time.Minute, 24*time.Hour, 100,
		func(context.Context, []domain.ExpiredCommand) error { return errors.New("kafka down") })
	require.Error(t, err)
	assert.Zero(t, n)
	assert.Equal(t, domain.CommandStatusSent, statusOf(t, ctx, pool, sentExpired))
	assert.Equal(t, domain.CommandStatusPending, statusOf(t, ctx, pool, pendingExpired))

	var published []domain.ExpiredCommand
	n, err = adapter.ExpireCommands(ctx, time.Minute, 24*time.Hour, 100,
		func(_ context.Context, cmds []domain.ExpiredCommand) error {
			published = append(published, cmds...)
			return nil
		})
	require.NoError(t, err)
	assert.Equal(t, 2, n)
	require.Len(t, published, 2)
	assert.Equal(t, pendingExpired, published[0].ID, "сортировка по created_at")
	assert.Equal(t, domain.CommandStatusPending, published[0].PreviousStatus)
	assert.Equal(t, sentExpired, published[1].ID)
	assert.Equal(t, domain.CommandStatusSent, published[1].PreviousStatus)
	assert.Equal(t, "SN-EXP", published[1].RouterSerial)
	assert.Equal(t, "1.2.3", published[1].Payload["targetVersion"])

	assert.Equal(t, domain.CommandStatusError, statusOf(t, ctx, pool, sentExpired))
	assert.Equal(t, domain.CommandStatusError, statusOf(t, ctx, pool, pendingExpired))
	assert.Equal(t, domain.CommandStatusSent, statusOf(t, ctx, pool, sentFresh))
	assert.Equal(t, domain.CommandStatusPending, statusOf(t, ctx, pool, pendingFresh))
	assert.Equal(t, domain.CommandStatusAcked, statusOf(t, ctx, pool, acked))

	// повторная проверка ничего не публикует
	n, err = adapter.ExpireCommands(ctx, time.Minute, 24*time.Hour, 100,
		func(context.Context, []domain.ExpiredCommand) error {
			t.Fatal("нечего публиковать")
			return nil
		})
	require.NoError(t, err)
	assert.Zero(t, n)
}

func insertCommand(t *testing.T, ctx context.Context, pool *pgxpool.Pool, routerID uuid.UUID,
	status domain.CommandStatus, createdAt time.Time, sentAt *time.Time) uuid.UUID {
	t.Helper()
	id := uuid.New()
	_, err := pool.Exec(ctx, `
		INSERT INTO commands (id, router_id, command_type, payload, status, created_at, sent_at)
		VALUES ($1, $2, 'UPDATE_VERSION', '{"targetVersion": "1.2.3"}', $3, $4, $5)
	`, id, routerID, status, createdAt, sentAt)
	require.NoError(t, err)
	return id
}

func statusOf(t *testing.T, ctx context.Context, pool *pgxpool.Pool, id uuid.UUID) domain.CommandStatus {
	t.Helper()
	var status domain.CommandStatus
	require.NoError(t, pool.QueryRow(ctx, `SELECT status FROM commands WHERE id = $1`, id).Scan(&status))
	return status
}

func ptr[T any](v T) *T { return &v }
