#!/usr/bin/env bash
# =====================================================================
# Skenario troubleshooting: "Health DOWN" karena PostgreSQL mati.
# Mematikan container db, mencatat health/log, lalu memulihkannya.
# Hasil: docs/evidence/troubleshooting-db-down.md
# =====================================================================
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -f .env ]]; then set -a; source .env; set +a; fi
GW="localhost:${GATEWAY_HOST_PORT:-8080}"
API="localhost:${API_HOST_PORT:-8081}"
OUT="docs/evidence/troubleshooting-db-down.md"

call() { # $@ = argumen curl (url + header opsional)
  printf '$ curl -s -w " HTTP %%{http_code} (%%{time_total}s)" %s\n' "$*"
  curl -s -m 40 -w " HTTP %{http_code} (%{time_total}s)\n" "$@" | tail -c 300 || true
}

{
echo "# Kasus: Health DOWN karena PostgreSQL mati"
echo
echo "Simulasi skenario troubleshooting (slide 19) pada stack Compose lokal, $(date '+%d/%m/%Y %H:%M %Z')."
echo
echo "## 1. Kondisi normal"
echo '```'; call "$API/actuator/health/readiness"; echo '```'

echo; echo "## 2. Inject failure: matikan database"
echo '```'
echo '$ docker compose stop db'; docker compose stop db 2>&1 | tail -1
sleep 3
call "$API/actuator/health/readiness"
call "$API/actuator/health/liveness"
call "$GW/api/books" -H "X-Correlation-Id: dbdown01"
echo '```'
sleep 2
echo; echo "Log aplikasi untuk request \`dbdown01\` (\`docker compose logs api | grep dbdown01\`, diringkas):"
echo '```'
docker compose logs --no-log-prefix --since 20s api 2>/dev/null | grep 'dbdown01' | python3 -c '
import sys, json
for line in sys.stdin:
    try: d = json.loads(line)
    except ValueError: continue
    msg = d["message"].splitlines()[0][:160]
    print(d["log"]["level"], d["log"]["logger"].split(".")[-1], "correlationId=" + d.get("correlationId", "-"), "|", msg)' | head -8 || true
echo '```'

echo; echo "## 3. Perbaikan: nyalakan kembali database"
echo '```'
echo '$ docker compose start db'; docker compose start db 2>&1 | tail -1
for _ in $(seq 1 30); do curl -s "$API/actuator/health/readiness" | grep -q '"UP"' && break; sleep 2; done
call "$API/actuator/health/readiness"
echo '```'

cat <<'EOF'

## Analisis

| Gejala | Cek dengan | Penyebab | Perbaikan |
|---|---|---|---|
| `/actuator/health/readiness` → `DOWN` (HTTP 503), API → 500 | `curl /actuator/health`, `docker compose ps`, `docker compose logs api \| grep <correlationId>` | Container `db` berhenti → HikariCP tidak mendapat koneksi (`Connection is not available`) | `docker compose start db`; `depends_on: condition: service_healthy` + `restart: unless-stopped` |

* **Liveness tetap `UP`** → proses JVM sehat, jadi orkestrator **tidak** me-restart container
  (restart tidak menolong karena masalahnya di DB). Karena itu `db` hanya masuk grup `readiness`
  (`management.endpoint.health.group.readiness.include: readinessState, db`).
* **Readiness `DOWN`** → load balancer/orkestrator berhenti mengirim traffic ke instance ini sampai DB pulih.
* **Pelajaran dari percobaan pertama:** dengan default HikariCP `connection-timeout` = 30 detik,
  `/actuator/health/readiness` dan setiap request ikut **menggantung ~30 detik** (curl timeout,
  gateway membalas `504 Gateway Time-out` karena `proxy_read_timeout 5s`). Setelah
  `spring.datasource.hikari.connection-timeout=3000`, aplikasi **gagal cepat**: readiness `DOWN`
  dalam ±3 detik dan request mendapat `500` yang jelas di log dengan `correlationId`.
EOF
} > "$OUT"
echo "Evidence ditulis ke $OUT"
