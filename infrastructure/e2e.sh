#!/bin/bash
# Сквозной сценарий против стенда make up (нужны curl, jq, uuidgen, docker).
# Шаги: токен → устройство роутера → сага обновления версии → асинхронное закрытие (READY) →
# события через orchestrator и напрямую (401 без токена) → идемпотентность → DLT в MinIO.
set -u
export PATH=/usr/local/bin:/opt/homebrew/bin:$PATH
ORCH=http://localhost:8879
KP=http://localhost:8887
ES=http://localhost:8881
SERIAL=${ROUTER_SERIAL:-01K6GJ564FPTXDWX8R1F91VZK0}
PASS=0; FAIL=0
ok()   { echo "  OK   $*"; PASS=$((PASS+1)); }
bad()  { echo "  FAIL $*"; FAIL=$((FAIL+1)); }
step() { echo; echo "== $*"; }

step "1. JWT пользователя admin через kafka-producer"
TOKEN=$(curl -s "$KP/auth/token?login=admin&password=admin" | jq -r .access_token)
[ -n "$TOKEN" ] && [ "$TOKEN" != null ] && ok "токен получен" || { bad "нет токена"; exit 1; }
AUTH="Authorization: Bearer $TOKEN"

step "2. Устройство роутера $SERIAL зарегистрировано (router → events → event-collector → device → device-collector)"
for i in $(seq 1 30); do
  DEV=$(curl -s -H "$AUTH" "$ORCH/api/v1/devices/$SERIAL")
  STATUS=$(echo "$DEV" | jq -r '.status // empty' 2>/dev/null)
  [ -n "$STATUS" ] && break; sleep 5
done
echo "  $DEV"
[ -n "$STATUS" ] && ok "устройство есть, status=$STATUS" || bad "устройство не появилось за 150 с"
VERSION_BEFORE=$(echo "$DEV" | jq -r '.version // empty')

step "3. Сага: POST /devices/{id}/version"
TARGET="9.9.$(date +%s)"
KEY=$(uuidgen)
R=$(curl -s -w '\n%{http_code}' -H "$AUTH" -H 'Content-Type: application/json' \
  -d "{\"targetVersion\":\"$TARGET\",\"idempotencyKey\":\"$KEY\"}" "$ORCH/api/v1/devices/$SERIAL/version")
CODE=$(echo "$R" | tail -1); BODY=$(echo "$R" | sed '$d'); echo "  $CODE $BODY"
[ "$CODE" = 200 ] && ok "сага запущена" || bad "сага: $CODE"
CMD=$(echo "$BODY" | jq -r '.commandId // empty')
[ -n "$CMD" ] && [ "$CMD" != 1 ] && ok "commandId=$CMD" || bad "commandId пустой или 1"

step "4. Идемпотентность: повтор с тем же ключом — тот же ответ"
R2=$(curl -s -w '\n%{http_code}' -H "$AUTH" -H 'Content-Type: application/json' \
  -d "{\"targetVersion\":\"$TARGET\",\"idempotencyKey\":\"$KEY\"}" "$ORCH/api/v1/devices/$SERIAL/version")
[ "$(echo "$R2" | tail -1)" = 200 ] && [ "$(echo "$R2" | sed '$d' | jq -r .commandId)" = "$CMD" ] \
  && ok "повтор вернул тот же commandId" || bad "повтор: $(echo "$R2" | tr '\n' ' ')"

step "5. Асинхронное закрытие: роутер забирает команду, TECH → READY с новой версией"
for i in $(seq 1 30); do
  DEV=$(curl -s -H "$AUTH" "$ORCH/api/v1/devices/$SERIAL")
  [ "$(echo "$DEV" | jq -r .status)" = READY ] && [ "$(echo "$DEV" | jq -r .version)" = "$TARGET" ] && break
  sleep 5
done
echo "  $DEV"
[ "$(echo "$DEV" | jq -r .status)" = READY ] && [ "$(echo "$DEV" | jq -r .version)" = "$TARGET" ] \
  && ok "READY, version=$TARGET" || bad "не дошло до READY/$TARGET"

step "6. События через orchestrator и event-service"
EV=$(curl -s -H "$AUTH" "$ORCH/api/v1/events?device_id=$SERIAL")
N=$(echo "$EV" | jq '.events | length' 2>/dev/null)
echo "  total=$(echo "$EV" | jq -r .total) на странице=$N"
[ "${N:-0}" -gt 0 ] && ok "список событий" || bad "событий нет: $EV"
EID=$(echo "$EV" | jq -r '.events[0].event_id // .events[0].eventId // empty')
if [ -n "$EID" ]; then
  C=$(curl -s -o /dev/null -w '%{http_code}' -H "$AUTH" "$ORCH/api/v1/events/$EID?device_id=$SERIAL")
  [ "$C" = 200 ] && ok "событие по id" || bad "событие по id: $C"
fi
TECH=$(echo "$EV" | jq '[.events[] | select(.type=="TECH")] | length' 2>/dev/null)
[ "${TECH:-0}" -gt 0 ] && ok "TECH-событие саги сохранено" || echo "  (TECH на первой странице нет — может быть глубже)"
C=$(curl -s -o /dev/null -w '%{http_code}' "$ES/api/v1/events?device_id=$SERIAL")
[ "$C" = 401 ] && ok "event-service без токена — 401" || bad "event-service без токена: $C"
C=$(curl -s -o /dev/null -w '%{http_code}' -H "$AUTH" "$ES/api/v1/events?device_id=$SERIAL")
[ "$C" = 200 ] && ok "event-service с токеном — 200" || bad "event-service с токеном: $C"
C=$(curl -s -o /dev/null -w '%{http_code}' -H "$AUTH" "$ORCH/api/v1/events?device_id=$SERIAL&from_timestamp=1&to_timestamp=$(date +%s000)")
[ "$C" = 400 ] && ok "интервал длиннее 31 суток — 400" || bad "длинный интервал: $C"

step "7. DLT: сообщение в events.DLT архивируется в MinIO"
DLT_EVENT=$(uuidgen | tr 'A-Z' 'a-z')
BODY="[{\"failedEvent\":{\"eventId\":\"$DLT_EVENT\",\"timestamp\":$(date +%s000),\"type\":\"TEMPERATURE\",\"payload\":\"1\",\"device\":{\"deviceId\":\"e2e-dlt\",\"deviceType\":\"SENSOR\",\"meta\":\"e2e\",\"createdAt\":1692700000000}},\"errorMeta\":{\"errorSource\":\"EVENT_COLLECTOR\",\"reason\":\"e2e\",\"stackTrace\":\"e2e\"},\"receivedAt\":$(date +%s000)}]"
C=$(curl -s -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' -d "$BODY" "$KP/api/kafka/dlt/events/send")
[ "$C" = 200 ] && ok "сообщение отправлено в events.DLT" || bad "dlt send: $C"
for i in $(seq 1 12); do
  docker logs --since 2m failed-events-processor 2>&1 | grep -q "$DLT_EVENT\|events.DLT-" && break; sleep 5
done
docker exec minio sh -c 'ls -R /data 2>/dev/null' | grep -c "events.DLT" | sed 's/^/  объектов events.DLT в MinIO: /'
docker exec minio sh -c 'ls -R /data 2>/dev/null' | grep -q "events.DLT" && ok "архив DLT в MinIO" || bad "в MinIO нет объектов events.DLT"

echo; echo "ИТОГ: OK=$PASS FAIL=$FAIL"
