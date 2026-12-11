#!/usr/bin/env bash
# =====================================================================
# Dijalankan DI SERVER oleh job "deploy" (GitHub Actions via SSH).
#
# Konfigurasi & secret TIDAK disimpan di disk server (tidak ada .env):
# job deploy mengirim baris `export NAMA=nilai` lewat STDIN ssh, lalu
# skrip ini me-load-nya langsung ke environment proses.
#
#   printf 'export IMAGE=...\nexport TAG=...\nexport DB_PASS=...\n' | ssh host 'cd /opt/book-service && bash deploy.sh'
#
# Prasyarat di server: Docker + Compose plugin.
# Menyimpan tag yang sedang jalan (.current-tag) untuk rollback otomatis bila unhealthy.
# =====================================================================
set -euo pipefail
cd "$(dirname "$0")"

# Load konfigurasi dari stdin (hanya bila stdin bukan terminal)
if [[ ! -t 0 ]]; then
  # shellcheck disable=SC1091
  source /dev/stdin
fi

missing=()
for v in IMAGE TAG DB_USER DB_PASS; do
  [[ -n "${!v:-}" ]] || missing+=("$v")
done
# Grafana hanya ikut bila profile observability aktif (dev server: tidak)
if [[ ",${COMPOSE_PROFILES:-}," == *",observability,"* && -z "${GRAFANA_ADMIN_PASSWORD:-}" ]]; then
  missing+=("GRAFANA_ADMIN_PASSWORD")
fi
# Tanpa profile local-db, DB_URL wajib menunjuk PostgreSQL di host
if [[ ",${COMPOSE_PROFILES:-}," != *",local-db,"* && -z "${DB_URL:-}" ]]; then
  missing+=("DB_URL")
fi
if (( ${#missing[@]} > 0 )); then
  echo "ERROR: variabel wajib kosong: ${missing[*]} (set di GitHub Secrets/Variables environment)"
  exit 1
fi

if [[ -f .env ]]; then
  echo "WARNING: $(pwd)/.env ditemukan. Kebijakan: secret tidak disimpan di disk -> hapus file ini."
fi

PREVIOUS_TAG=$(cat .current-tag 2>/dev/null || true)
echo ">> Deploy $IMAGE:$TAG (sebelumnya: ${PREVIOUS_TAG:-<none>}), profiles='${COMPOSE_PROFILES:-}'"

# Docker tidak punya timeout untuk pull: koneksi registry yang tersangkut bisa
# menggantung selamanya. Batasi per percobaan & ulangi.
pull_with_retry() {
  local attempt rc max="${PULL_RETRIES:-3}" limit="${PULL_TIMEOUT:-300}"
  for (( attempt = 1; attempt <= max; attempt++ )); do
    echo ">> docker compose pull api (percobaan $attempt/$max, timeout ${limit}s)"
    rc=0
    timeout --kill-after=10 "$limit" docker compose pull api || rc=$?
    (( rc == 0 )) && return 0
    echo ">> pull gagal (exit $rc$( (( rc == 124 )) && echo ', timeout'))"
    sleep $(( attempt * 5 ))
  done
  return 1
}

deploy_tag() {
  export IMAGE TAG="$1"
  pull_with_retry
  docker compose up -d --no-build --remove-orphans --wait --wait-timeout 180
  # Config gateway di-mount (bind mount) & berasal dari template: container tidak dibuat ulang bila
  # hanya isi file yang berubah -> render ulang template, validasi, lalu reload agar langsung berlaku
  docker compose exec -T gateway /docker-entrypoint.d/20-envsubst-on-templates.sh
  docker compose exec -T gateway nginx -t
  docker compose exec -T gateway nginx -s reload
}

if deploy_tag "$TAG"; then
  echo "$TAG" > .current-tag
  docker image prune -f > /dev/null
  echo ">> Deploy sukses: $IMAGE:$TAG healthy"
else
  echo ">> Deploy GAGAL (container unhealthy). Log terakhir:"
  docker compose logs --tail 100 api || true
  if [[ -n "$PREVIOUS_TAG" ]]; then
    echo ">> Rollback ke $IMAGE:$PREVIOUS_TAG"
    deploy_tag "$PREVIOUS_TAG"
  fi
  exit 1
fi
