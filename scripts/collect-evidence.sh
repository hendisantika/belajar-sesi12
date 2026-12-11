#!/usr/bin/env bash
# =====================================================================
# Kumpulkan "health/log evidence" (deliverable Sesi 12) dari stack Compose
# yang sedang berjalan, lalu tulis ke docs/evidence/health-log-evidence.md
#
#   docker compose up -d --build
#   ./scripts/collect-evidence.sh
# =====================================================================
set -euo pipefail
cd "$(dirname "$0")/.."

# Baca port dari .env bila ada
if [[ -f .env ]]; then set -a; source .env; set +a; fi
GW="localhost:${GATEWAY_HOST_PORT:-8080}"
API="localhost:${API_HOST_PORT:-8081}"
PROM="localhost:${PROMETHEUS_HOST_PORT:-9090}"
GRAF="localhost:${GRAFANA_HOST_PORT:-3000}"
IMG="${IMAGE:-book-service}:${TAG:-local}"
CID="${CORRELATION_ID:-7f3a91}"
OUT="docs/evidence/health-log-evidence.md"
mkdir -p "$(dirname "$OUT")"

json() { python3 -m json.tool --compact 2>/dev/null || cat; }
fence() { echo '```'"${1:-}"; }

{
echo "# Evidence Sesi 12 — Health, Metrics & Log"
echo
echo "Diambil: $(date '+%d/%m/%Y %H:%M %Z') dari \`docker compose up -d --build\` (Docker $(docker info --format '{{.ServerVersion}}'))."
echo
echo "## 1. Status container (\`docker compose ps\`)"
fence; docker compose ps --format 'table {{.Service}}\t{{.Image}}\t{{.Status}}'; fence

echo; echo "## 2. Image runtime: ukuran, user non-root, health status"
fence
echo "\$ docker image ls $IMG"; docker image ls "$IMG" --format 'table {{.Repository}}:{{.Tag}}\t{{.Size}}'
echo "\$ docker run --rm --entrypoint id $IMG"; docker run --rm --entrypoint id "$IMG"
API_CONTAINER=$(docker compose ps -q api)
echo "\$ docker inspect --format '{{.State.Health.Status}}' <api>"; docker inspect --format '{{.State.Health.Status}}' "$API_CONTAINER"
fence

echo; echo "## 3. Health endpoint"
fence
for p in /actuator/health /actuator/health/liveness /actuator/health/readiness; do
  echo "\$ curl -s $API$p"; curl -s "$API$p" | json; done
echo "\$ curl -s $GW/health   # gateway"; curl -s "$GW/health"; echo
echo "\$ curl -s -o /dev/null -w '%{http_code}' $API/actuator/env   # endpoint sensitif tidak diekspos"
curl -s -o /dev/null -w '%{http_code}\n' "$API/actuator/env"
fence

echo; echo "## 4. Flyway migration (\`flyway_schema_history\`)"
fence
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "select installed_rank, version, description, script, success from flyway_schema_history order by installed_rank;"'
fence

echo; echo "## 5. Telusuri satu request lintas layanan via \`correlationId\`"
echo; echo "Request lewat gateway (nginx) → book-service → PostgreSQL:"
fence
BODY='{"name":"Boruto","description":"Next generation","tags":["manga","ninja"]}'
echo "\$ curl -si -X POST $GW/api/books -H 'X-Correlation-Id: $CID' -H 'Content-Type: application/json' -d '$BODY'"
curl -si -X POST "$GW/api/books" -H "X-Correlation-Id: $CID" -H 'Content-Type: application/json' -d "$BODY" \
  | grep -iE '^(HTTP|x-correlation-id)|^\{' || true
echo; echo "\$ curl -si $GW/api/books/999999   # tanpa header -> gateway membuat correlationId (\$request_id)"
curl -si "$GW/api/books/999999" | grep -iE '^(HTTP|x-correlation-id)' || true
fence
sleep 2
echo; echo "Cari di log semua service: \`docker compose logs gateway api | grep $CID\`"
fence; docker compose logs --no-log-prefix gateway api 2>/dev/null | grep "$CID" || true; fence
echo; echo "Contoh satu baris log JSON (ECS) dari book-service, diformat:"
fence json
docker compose logs --no-log-prefix api 2>/dev/null | grep "$CID" | grep 'Book created' | tail -1 | python3 -m json.tool
fence

echo; echo "## 6. Metrics Prometheus"
fence
echo "\$ curl -s $API/actuator/prometheus | grep -E '^(books_|hikaricp_connections_active|jvm_memory_max_bytes.*heap)'"
curl -s "$API/actuator/prometheus" | grep -E '^(books_|hikaricp_connections_active|jvm_memory_max_bytes\{.*area="heap")' || true
echo; echo "\$ curl -s $PROM/api/v1/targets   # target scrape"
curl -s "$PROM/api/v1/targets" | python3 -c 'import json,sys; [print(t["labels"]["job"], t["scrapeUrl"], t["health"]) for t in json.load(sys.stdin)["data"]["activeTargets"]]'
echo; echo "\$ curl -s $PROM/api/v1/rules   # alert rules"
curl -s "$PROM/api/v1/rules" | python3 -c 'import json,sys; [print(r["name"], r["state"]) for g in json.load(sys.stdin)["data"]["groups"] for r in g["rules"]]'
echo; echo "\$ curl -s $GRAF/api/health   # Grafana"
curl -s "$GRAF/api/health" | json
fence
} > "$OUT"

echo "Evidence ditulis ke $OUT"
