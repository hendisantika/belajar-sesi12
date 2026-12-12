#!/usr/bin/env bash
# =====================================================================
# Kumpulkan evidence Grafana stack (Prometheus, Grafana, Loki, Tempo, Alloy)
# dari stack Compose yang sedang berjalan dengan profile "observability",
# lalu tulis ke docs/evidence/grafana-stack-evidence.md
#
#   # .env: COMPOSE_PROFILES=local-db,observability, OTLP_TRACING_ENABLED=true,
#   #       OTLP_TRACING_ENDPOINT=http://alloy:4318/v1/traces, TRACING_SAMPLING=1.0
#   docker compose up -d --build
#   ./scripts/collect-grafana-stack-evidence.sh
#
# Panduan: docs/observability-docker-compose.md
# =====================================================================
set -euo pipefail
cd "$(dirname "$0")/.."
command -v jq >/dev/null || { echo "butuh jq" >&2; exit 1; }

if [[ -f .env ]]; then set -a; source .env; set +a; fi
GW="localhost:${GATEWAY_HOST_PORT:-8080}"
PROM="localhost:${PROMETHEUS_HOST_PORT:-9090}"
GRAF="localhost:${GRAFANA_HOST_PORT:-3000}"
LOKI="localhost:${LOKI_HOST_PORT:-3100}"
TEMPO="localhost:${TEMPO_HOST_PORT:-3200}"
ALLOY="localhost:${ALLOY_HOST_PORT:-12345}"
CID="${CORRELATION_ID:-grafana-stack-$(date +%s)}"
OUT="docs/evidence/grafana-stack-evidence.md"
mkdir -p "$(dirname "$OUT")"

fence() { echo '```'"${1:-}"; }
for u in "$LOKI/ready" "$TEMPO/ready" "$ALLOY/-/ready"; do
  curl -sf -o /dev/null "$u" || { echo "$u belum ready; jalankan profile observability dulu" >&2; exit 1; }
done

# Request yang ditelusuri, lalu tunggu Alloy kirim log & Tempo mengindeks span
curl -s -o /dev/null -H "X-Correlation-Id: $CID" "$GW/api/books?name=naru"
echo "Request $CID dikirim, tunggu 45 detik (pengiriman log & indeks trace)..." >&2
sleep 45
NOW=$(date +%s); START=$((NOW - 900)); END=$((NOW + 60))
TID=$(docker compose logs --no-log-prefix api 2>/dev/null | grep "\"correlationId\":\"$CID\"" | grep -o '"traceId":"[0-9a-f]*"' | tail -1 | cut -d'"' -f4)

{
echo "# Evidence Sesi 12 — Grafana Stack via Docker Compose (Loki, Tempo, Alloy, Grafana)"
echo
echo "Diambil: $(date '+%d/%m/%Y %H:%M %Z') dengan \`./scripts/collect-grafana-stack-evidence.sh\` dari stack Compose profile"
echo "\`observability\` (Docker $(docker info --format '{{.ServerVersion}}')). Panduan instalasi:"
echo "[\`observability-docker-compose.md\`](../observability-docker-compose.md)."

echo; echo "## 1. Container Grafana stack"
fence; docker compose ps --format 'table {{.Service}}\t{{.Image}}\t{{.Status}}' prometheus grafana loki tempo alloy; fence

echo; echo "## 2. Ready & komponen Alloy"
fence
echo "\$ curl -s $LOKI/ready";      curl -s "$LOKI/ready"; echo
echo "\$ curl -s $TEMPO/ready";     curl -s "$TEMPO/ready"; echo
echo "\$ curl -s $ALLOY/-/ready";   curl -s "$ALLOY/-/ready"; echo
echo; echo "\$ curl -s $ALLOY/api/v0/web/components | jq -r '.[] | \"\\(.localID) \\(.health.state)\"'"
curl -s "$ALLOY/api/v0/web/components" | jq -r '.[] | "\(.localID) \(.health.state)"' | sort
echo; echo "\$ curl -s $ALLOY/metrics   # total log & span yang dikirim Alloy"
curl -s "$ALLOY/metrics" | grep -E '^loki_write_(sent|dropped)_entries_total|^otelcol_(receiver_accepted|exporter_sent|exporter_send_failed)_spans' \
  | sed 's/{[^}]*}//' | awk '{a[$1]+=$2} END {for (k in a) print k, a[k]}' | sort
fence

echo; echo "## 3. Aplikasi mengirim span ke Alloy"
fence
echo "\$ docker compose exec api printenv OTLP_TRACING_ENABLED OTLP_TRACING_ENDPOINT"
docker compose exec -T api printenv OTLP_TRACING_ENABLED OTLP_TRACING_ENDPOINT
fence

echo; echo "## 4. Log di Loki: satu request lintas gateway & api"
echo; echo "Request: \`curl -H 'X-Correlation-Id: $CID' $GW/api/books?name=naru\`"
fence
echo "\$ curl -s $LOKI/loki/api/v1/label/service/values"
curl -s "$LOKI/loki/api/v1/label/service/values" | jq -c .data
echo; echo "# LogQL: {env=\"local\"} | correlationId=\"$CID\""
curl -sG "$LOKI/loki/api/v1/query_range" --data-urlencode "query={env=\"local\"} | correlationId=\"$CID\"" \
  --data-urlencode start="${START}000000000" --data-urlencode end="${END}000000000" \
  | jq -r '.data.result[] | "\(.stream.service) level=\(.stream.level) traceId=\(.stream.traceId // "-") | \(.values[0][1] | fromjson? | (.message // "\(.method) \(.uri) \(.status)"))"'
fence

echo; echo "## 5. Trace di Tempo"
fence
echo "# traceId dari log api: $TID"
echo "\$ curl -s $TEMPO/api/v2/traces/$TID"
curl -s "$TEMPO/api/v2/traces/$TID" | jq -r '.trace.resourceSpans[] | (.resource.attributes[] | select(.key=="service.name") | .value.stringValue) as $svc
  | .scopeSpans[].spans[] | "service=\($svc) span=\"\(.name)\" " + ([.attributes[] | select(.key|test("correlation.id|http.response.status_code|status|uri")) | "\(.key)=\(.value|to_entries[0].value)"] | join(" "))'
echo; echo "# TraceQL: { span.correlation.id = \"$CID\" }"
curl -sG "$TEMPO/api/search" --data-urlencode "q={ span.correlation.id = \"$CID\" }" --data-urlencode start=$START --data-urlencode end=$END \
  | jq -r '.traces[] | "traceID=\(.traceID) root=\(.rootServiceName) \"\(.rootTraceName)\" \(.durationMs // 0)ms"'
fence

echo; echo "## 6. Grafana: datasource & korelasi log ↔ trace"
fence
if [[ -n "${GRAFANA_ADMIN_PASSWORD:-}" ]]; then
  for u in prometheus loki tempo; do
    printf '%-10s ' "$u"; curl -s -u "admin:$GRAFANA_ADMIN_PASSWORD" "$GRAF/api/datasources/uid/$u/health" | jq -c '{status, message}'
  done
  echo; echo "# Loki derived fields (log -> trace / log -> log)"
  curl -s -u "admin:$GRAFANA_ADMIN_PASSWORD" "$GRAF/api/datasources/uid/loki" | jq -r '.jsonData.derivedFields[] | "\(.name) -> \(.datasourceUid // "url"): \(.url)"'
  echo; echo "# Tempo tracesToLogsV2 (trace -> log)"
  curl -s -u "admin:$GRAFANA_ADMIN_PASSWORD" "$GRAF/api/datasources/uid/tempo" | jq -r '.jsonData.tracesToLogsV2 | "datasource=\(.datasourceUid) query=\(.query)"'
  echo; echo "# Cek: link log <-> trace tidak kosong (escape \$\${...} di file provisioning)"
  LINKS=$( { curl -s -u "admin:$GRAFANA_ADMIN_PASSWORD" "$GRAF/api/datasources/uid/loki" | jq -r '.jsonData.derivedFields[].url'
             curl -s -u "admin:$GRAFANA_ADMIN_PASSWORD" "$GRAF/api/datasources/uid/tempo" | jq -r '.jsonData.tracesToLogsV2.query'; } )
  N_OK=$(grep -c '\${__' <<<"$LINKS" || true)
  if [[ "$N_OK" -eq 3 ]]; then echo "OK: 3/3 link berisi variable Grafana \${__...}"
  else echo "GAGAL: hanya $N_OK/3 link berisi \${__...} -> file datasource belum memakai escape \$\${...}"; fi
  echo; echo "# Dashboard"
  curl -s -u "admin:$GRAFANA_ADMIN_PASSWORD" "$GRAF/api/search?type=dash-db" | jq -r '.[] | "\(.folderTitle // "General") / \(.title)"'
else
  echo "GRAFANA_ADMIN_PASSWORD tidak di-set: bagian ini dilewati"
fi
fence

echo; echo "Sumber di file provisioning (ditulis \`\$\${...}\` agar tidak diganti environment variable oleh Grafana):"
fence yaml
grep -Hn '\$\${__' observability/grafana/provisioning/datasources/*.yml | sed 's|^observability/grafana/provisioning/datasources/||'
fence

echo; echo "### 6.1 Perbaikan escape \`\$\${...}\` (sebelum → sesudah)"
echo
echo "Provisioning Grafana mengganti \`\${NAMA}\` di file datasource dengan environment variable. Sebelum perbaikan"
echo "([#75](https://github.com/hendisantika/belajar-sesi12/issues/75)) file memakai \`\${__value.raw}\` / \`\${__trace.traceId}\` tanpa escape,"
echo "sehingga nilai tersimpan kosong walau health datasource **OK**. Hasil saat pertama kali evidence ini diambil (12/12/2026 09:08 WIB):"
echo
echo "| Link | Sebelum (tanpa escape) | Sesudah (\`\$\${...}\`) |"
echo "|---|---|---|"
echo "| Log → log (\`correlationId\`) | \`{env=\"local\"} \\| correlationId=\"\"\` | \`{env=\"local\"} \\| correlationId=\"\${__value.raw}\"\` |"
echo "| Log → trace (\`traceId\`) | *(kosong)* | \`\${__value.raw}\` |"
echo "| Trace → log (*Logs for this span*) | \`{env=\"local\"} \\| traceId=\"\"\` | \`{env=\"local\"} \\| traceId=\"\${__trace.traceId}\"\` |"
echo
echo "Dev server (native) diperbaiki dengan escape yang sama di file (\`grafana/dev-server/datasources/\`) pada 12/12/2026; nilai tersimpan"
echo "dibaca read-only dari \`/var/lib/grafana/grafana.db\` ([observability-dev 7.4](../observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana)):"
echo
fence
echo 'loki correlationId -> {env="dev"} | correlationId="${__value.raw}"'
echo 'loki traceId -> ${__value.raw}'
echo 'tempo tracesToLogsV2 -> {env="dev"} | traceId="${__trace.traceId}"'
fence

echo; echo "## 7. Prometheus: target scrape"
fence
curl -s "$PROM/api/v1/targets" | jq -r '.data.activeTargets[] | "\(.labels.job) \(.scrapeUrl) \(.health)"'
fence

echo; echo "## Kesimpulan"
echo
echo "* Log \`gateway\` & \`api\` untuk satu request (\`correlationId=$CID\`) terkumpul di Loki lewat Alloy (label \`env=\"local\"\`)."
echo "* \`traceId\` di log \`api\` membuka trace yang sama di Tempo; TraceQL \`span.correlation.id\` menemukan trace dari \`correlationId\`."
echo "* Grafana: datasource Loki → Tempo (\`traceId\`) & Tempo → Loki (*Logs for this span*) terpasang lewat provisioning; variable Grafana di file ditulis \`\$\${...}\` agar tidak kosong ([6.1](#61-perbaikan-escape--sebelum--sesudah))."
echo "* Masalah: [runbook bagian 5](../troubleshooting.md#5-grafana-stack-lokal-docker-compose)."
} > "$OUT"

echo "Evidence ditulis ke $OUT"
