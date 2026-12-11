#!/usr/bin/env bash
# =====================================================================
# Dijalankan DI SERVER oleh job "deploy" (GitHub Actions via SSH):
#   IMAGE=ghcr.io/<owner>/<repo> TAG=<run_number> bash deploy.sh
#
# Prasyarat di server: Docker + Compose plugin, file .env (tidak di-commit),
# dan `docker login ghcr.io` bila package GHCR private.
# Menyimpan tag yang sedang jalan agar bisa rollback otomatis bila unhealthy.
# =====================================================================
set -euo pipefail
: "${IMAGE:?IMAGE wajib diisi}"
: "${TAG:?TAG wajib diisi}"
cd "$(dirname "$0")"

[[ -f .env ]] || { echo "ERROR: .env tidak ditemukan di $(pwd)"; exit 1; }

PREVIOUS_TAG=$(cat .current-tag 2>/dev/null || true)
echo ">> Deploy $IMAGE:$TAG (sebelumnya: ${PREVIOUS_TAG:-<none>})"

deploy_tag() {
  export IMAGE TAG="$1"
  docker compose pull api
  docker compose up -d --no-build --wait --wait-timeout 180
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
