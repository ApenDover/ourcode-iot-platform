-- Проверка протухших команд идёт каждые CHECK_EXPIRED_INTERVAL: без этих индексов это seq scan всей таблицы.
CREATE INDEX IF NOT EXISTS idx_commands_sent_at_sent
    ON commands (sent_at) WHERE status = 'SENT';

CREATE INDEX IF NOT EXISTS idx_commands_created_at_pending
    ON commands (created_at) WHERE status = 'PENDING';
