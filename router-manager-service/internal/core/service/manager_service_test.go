package service

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"router-manager-service/internal/core/domain"
)

type fakeCache struct {
	routers map[string]domain.Router
	err     error
}

func (f *fakeCache) GetRouter(_ context.Context, serial string) (*domain.Router, error) {
	if f.err != nil {
		return nil, f.err
	}
	if r, ok := f.routers[serial]; ok {
		return &r, nil
	}
	return nil, nil
}
func (f *fakeCache) GetRouters(context.Context, []string) ([]*domain.Router, error) { return nil, nil }
func (f *fakeCache) SetRouter(_ context.Context, r domain.Router, _ time.Duration) error {
	if f.err != nil {
		return f.err
	}
	f.routers[r.SerialNumber] = r
	return nil
}
func (f *fakeCache) SetRouters(context.Context, []domain.Router, time.Duration) error { return nil }

type fakeRouters struct {
	bySerial map[string]domain.Router
	saves    int
	saveErr  error
}

func (f *fakeRouters) EnsureRoutersExist(context.Context, []string) error { return nil }
func (f *fakeRouters) GetBySerial(_ context.Context, serial string) (*domain.Router, error) {
	if r, ok := f.bySerial[serial]; ok {
		return &r, nil
	}
	return nil, nil
}
func (f *fakeRouters) GetAllRoutersBySerials(context.Context, []string) ([]*domain.Router, error) {
	return nil, nil
}
func (f *fakeRouters) UpdateSeenAt(context.Context, []string) error { return nil }
func (f *fakeRouters) GetAllRouters(context.Context) ([]*domain.Router, error) {
	all := make([]*domain.Router, 0, len(f.bySerial))
	for _, r := range f.bySerial {
		r := r
		all = append(all, &r)
	}
	return all, nil
}
func (f *fakeRouters) Save(_ context.Context, r domain.Router) (*domain.Router, error) {
	f.saves++
	if f.saveErr != nil {
		return nil, f.saveErr
	}
	// как ON CONFLICT ... RETURNING: при конфликте возвращается уже сохранённая строка
	if existing, ok := f.bySerial[r.SerialNumber]; ok {
		return &existing, nil
	}
	f.bySerial[r.SerialNumber] = r
	return &r, nil
}

type fakeData struct {
	created []domain.Command
	// expirable — сколько протухших команд «лежит в БД»; каждая пачка забирает до limit
	expirable int
	expired   int
}

func (f *fakeData) CreateCommands(_ context.Context, cmds []domain.Command) error {
	f.created = append(f.created, cmds...)
	return nil
}
func (f *fakeData) PollCommands(context.Context, string) ([]domain.Command, error) { return nil, nil }
func (f *fakeData) AckCommand(context.Context, string, uuid.UUID) error            { return nil }
func (f *fakeData) ExpireCommands(ctx context.Context, _, _ time.Duration, limit int,
	publish func(context.Context, []domain.ExpiredCommand) error) (int, error) {
	n := min(limit, f.expirable)
	if n == 0 {
		return 0, nil
	}
	batch := make([]domain.ExpiredCommand, n)
	for i := range batch {
		batch[i] = domain.ExpiredCommand{ID: uuid.New(), RouterSerial: "SN", CommandType: "UPDATE_VERSION"}
	}
	if err := publish(ctx, batch); err != nil {
		return 0, err // транзакция откатилась: команды остаются протухшими
	}
	f.expirable -= n
	f.expired += n
	return n, nil
}

type fakeEvents struct {
	published []domain.ExpiredCommand
	err       error
}

func (f *fakeEvents) PublishExpired(_ context.Context, cmds []domain.ExpiredCommand) error {
	if f.err != nil {
		return f.err
	}
	f.published = append(f.published, cmds...)
	return nil
}

func TestExpireCommandsPublishesAllBatches(t *testing.T) {
	data := &fakeData{expirable: 2*ExpireBatchSize + 3}
	events := &fakeEvents{}
	svc := NewManagerService(data, &fakeRouters{}, &fakeCache{}, events)

	n, err := svc.ExpireCommands(context.Background(), time.Minute, time.Hour)

	require.NoError(t, err)
	assert.Equal(t, 2*ExpireBatchSize+3, n)
	assert.Len(t, events.published, n, "о каждой протухшей команде должно уйти событие на откат")
	assert.Zero(t, data.expirable)
}

func TestExpireCommandsKeepsCommandsWhenKafkaIsDown(t *testing.T) {
	data := &fakeData{expirable: 3}
	svc := NewManagerService(data, &fakeRouters{}, &fakeCache{}, &fakeEvents{err: errors.New("kafka down")})

	n, err := svc.ExpireCommands(context.Background(), time.Minute, time.Hour)

	require.Error(t, err)
	assert.Zero(t, n)
	assert.Equal(t, 3, data.expirable, "без публикации команды не должны уходить в ERROR — иначе откат потеряется")
}

func TestCreateCommandUsesExistingRouterOnCacheMiss(t *testing.T) {
	existing := domain.Router{ID: uuid.New(), SerialNumber: "SN-1"}
	routers := &fakeRouters{bySerial: map[string]domain.Router{"SN-1": existing}}
	data := &fakeData{}
	svc := NewManagerService(data, routers, &fakeCache{routers: map[string]domain.Router{}}, &fakeEvents{})

	out, err := svc.CreateCommand(context.Background(), "SN-1", "UPDATE_VERSION", map[string]any{"v": "1"})

	require.NoError(t, err)
	require.Len(t, data.created, 1)
	assert.Equal(t, existing.ID, data.created[0].RouterID, "команда должна ссылаться на существующий роутер")
	assert.Equal(t, 0, routers.saves, "существующий роутер не регистрируется заново")
	assert.Equal(t, data.created[0].ID, out.ID)
}

func TestCreateCommandWorksWhenRedisIsDown(t *testing.T) {
	existing := domain.Router{ID: uuid.New(), SerialNumber: "SN-2"}
	routers := &fakeRouters{bySerial: map[string]domain.Router{"SN-2": existing}}
	data := &fakeData{}
	svc := NewManagerService(data, routers, &fakeCache{routers: map[string]domain.Router{}, err: errors.New("redis down")}, &fakeEvents{})

	_, err := svc.CreateCommand(context.Background(), "SN-2", "UPDATE_VERSION", nil)

	require.NoError(t, err)
	assert.Equal(t, existing.ID, data.created[0].RouterID)
}

func TestCreateCommandRegistersNewRouter(t *testing.T) {
	routers := &fakeRouters{bySerial: map[string]domain.Router{}}
	data := &fakeData{}
	svc := NewManagerService(data, routers, &fakeCache{routers: map[string]domain.Router{}}, &fakeEvents{})

	_, err := svc.CreateCommand(context.Background(), "SN-NEW", "REBOOT", nil)

	require.NoError(t, err)
	assert.Equal(t, 1, routers.saves)
	assert.Equal(t, routers.bySerial["SN-NEW"].ID, data.created[0].RouterID)
}

func TestCreateCommandReturnsErrorInsteadOfPanicWhenSaveFails(t *testing.T) {
	routers := &fakeRouters{bySerial: map[string]domain.Router{}, saveErr: errors.New("db down")}
	data := &fakeData{}
	svc := NewManagerService(data, routers, &fakeCache{routers: map[string]domain.Router{}}, &fakeEvents{})

	_, err := svc.CreateCommand(context.Background(), "SN-X", "REBOOT", nil)

	require.Error(t, err)
	assert.Empty(t, data.created)
}

func TestCreateCommandForAllSetsCreatedAtAndInsertsOnce(t *testing.T) {
	routers := &fakeRouters{bySerial: map[string]domain.Router{
		"A": {ID: uuid.New(), SerialNumber: "A"},
		"B": {ID: uuid.New(), SerialNumber: "B"},
	}}
	data := &fakeData{}
	svc := NewManagerService(data, routers, &fakeCache{routers: map[string]domain.Router{}}, &fakeEvents{})

	out, err := svc.CreateCommandForAll(context.Background(), "REBOOT", nil)

	require.NoError(t, err)
	assert.Len(t, out, 2)
	for _, c := range data.created {
		assert.False(t, c.CreatedAt.IsZero(), "created_at должен быть заполнен")
	}
}
