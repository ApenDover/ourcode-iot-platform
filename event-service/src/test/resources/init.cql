CREATE KEYSPACE IF NOT EXISTS iot_service
    WITH replication = {
        'class': 'SimpleStrategy',
        'replication_factor': '1'
        };

CREATE TABLE IF NOT EXISTS iot_service.device_events_by_day
(
    device_id text,
    day       date,
    timestamp bigint,
    event_id  uuid,
    payload   text,
    type      text,
    PRIMARY KEY ((device_id, day), timestamp, event_id)
) WITH CLUSTERING ORDER BY (timestamp DESC, event_id DESC);

CREATE TABLE IF NOT EXISTS iot_service.device_events_key
(
    event_id  uuid,
    device_id text,
    timestamp bigint,
    PRIMARY KEY ((event_id))
);

INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-1', '2025-10-02', 550e8400-e29b-41d4-a716-446655440000, 1759425954000, '{"temp":22.5,"unit":"C"}', 'TEMPERATURE');

INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-1', '2025-10-02', 550e8400-e29b-41d4-a716-446655440001, 1759425954100, '{"status":"online"}', 'STATUS');

INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-2', '2025-10-02', 550e8400-e29b-41d4-a716-446655440002, 1759425954036, '{"error":"low_battery"}', 'HUMIDITY');

INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-2', '2025-10-02', 550e8400-e29b-41d4-a716-446655440003, 1759425954536, '{"temp":18.7,"unit":"C"}', 'TEMPERATURE');

INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-2', '2025-10-02', 550e8400-e29b-41d4-a716-446655440003, 1759425954936, '{"temp":18.7,"unit":"C"}', 'TEMPERATURE');

INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-3', '2025-10-02', 550e8400-e29b-41d4-a716-446655440004, 1759425954200, '{"status":"offline"}', 'STATUS');

INSERT INTO iot_service.device_events_key (event_id, device_id, timestamp)
VALUES (550e8400-e29b-41d4-a716-446655440000, 'device-1', 1759425954000);

INSERT INTO iot_service.device_events_key (event_id, device_id, timestamp)
VALUES (550e8400-e29b-41d4-a716-446655440001, 'device-1', 1759425954100);

INSERT INTO iot_service.device_events_key (event_id, device_id, timestamp)
VALUES (550e8400-e29b-41d4-a716-446655440002, 'device-2', 1759425954036);

INSERT INTO iot_service.device_events_key (event_id, device_id, timestamp)
VALUES (550e8400-e29b-41d4-a716-446655440003, 'device-2', 1759425954536);

INSERT INTO iot_service.device_events_key (event_id, device_id, timestamp)
VALUES (550e8400-e29b-41d4-a716-446655440004, 'device-3', 1759425954200);

-- device-p: события в разных сутках (2025-10-01, 2025-10-03, давнее 2025-08-20) — пагинация по дням
INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-p', '2025-10-01', 660e8400-e29b-41d4-a716-446655440000, 1759320000000, '{"n":"p-1"}', 'STATUS');
INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-p', '2025-10-01', 660e8400-e29b-41d4-a716-446655440001, 1759323600000, '{"n":"p-2"}', 'TEMPERATURE');
INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-p', '2025-10-03', 660e8400-e29b-41d4-a716-446655440002, 1759492800000, '{"n":"p-3"}', 'TEMPERATURE');
INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-p', '2025-10-03', 660e8400-e29b-41d4-a716-446655440003, 1759496400000, '{"n":"p-4"}', 'STATUS');
INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-p', '2025-10-03', 660e8400-e29b-41d4-a716-446655440004, 1759500000000, '{"n":"p-5"}', 'TEMPERATURE');
INSERT INTO iot_service.device_events_by_day (device_id, day, event_id, timestamp, payload, type)
VALUES ('device-p', '2025-08-20', 660e8400-e29b-41d4-a716-446655440005, 1755691200000, '{"n":"p-old"}', 'TEMPERATURE');
