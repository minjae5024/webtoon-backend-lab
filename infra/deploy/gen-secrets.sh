#!/usr/bin/env bash
# servers.env를 만들고 비어 있는 비밀번호를 무작위 값으로 채운다. 이미 있는 값은 건드리지 않는다.
set -euo pipefail
DIR=$(cd "$(dirname "$0")" && pwd)
FILE=${SERVERS_ENV:-$DIR/servers.env}
[[ -f "$FILE" ]] || cp "$DIR/servers.env.example" "$FILE"
chmod 600 "$FILE"
for key in DB_ROOT_PASSWORD DB_PASSWORD DB_REPL_PASSWORD DB_EXPORTER_PASSWORD REDIS_CACHE_PASSWORD \
           REDIS_COUNTER_PASSWORD SEARCH_DB_PASSWORD GRAFANA_ADMIN_PASSWORD RABBITMQ_PASSWORD; do
  if grep -qE "^${key}=$" "$FILE"; then
    value=$(openssl rand -hex 16)
    sed -i.bak "s/^${key}=$/${key}=${value}/" "$FILE" && rm -f "$FILE.bak"
  elif ! grep -qE "^${key}=" "$FILE"; then
    # 예전에 만든 servers.env에는 나중에 더한 비밀번호 줄이 없다. 끝에 더한다
    echo "${key}=$(openssl rand -hex 16)" >> "$FILE"
  fi
done
echo "$FILE 준비 완료. GHCR_USER, GHCR_TOKEN, ADMIN_CIDRS를 직접 채운다."
