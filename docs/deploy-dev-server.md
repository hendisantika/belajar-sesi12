# Deploy ke Dev Server (PostgreSQL terinstall di host)

Dev server memakai **PostgreSQL 19 native** (paket Ubuntu, service `postgresql`), bukan container `db`.
Container `api` menjangkaunya lewat `host.docker.internal` (= IP bridge `docker0`, `172.17.0.1`).

```
 internet ─► :8080 gateway ─► api ──(host.docker.internal:5432)──► PostgreSQL 19 di host
                               │                                    listen: localhost, 172.17.0.1
                               └── network sesi12_backend (172.16.0.0/12)   pg_hba: 172.16.0.0/12
```

Perintah di bawah dijalankan **di dev server** (butuh `sudo`). Ganti `<PASSWORD_KUAT>`.

## 1. Database & user khusus aplikasi

```bash
sudo -u postgres psql -v ON_ERROR_STOP=1 <<'SQL'
CREATE ROLE book_app LOGIN PASSWORD '<PASSWORD_KUAT>';
CREATE DATABASE book_db OWNER book_app;
SQL
```

User `book_app` menjadi owner `book_db`, sehingga Flyway bisa membuat tabel. Tidak perlu superuser.

## 2. Izinkan koneksi dari container Docker

```bash
# Listen juga di IP bridge docker0 (tetap TIDAK di IP publik)
sudo -u postgres psql -c "ALTER SYSTEM SET listen_addresses = 'localhost,172.17.0.1';"

# Hanya user book_app ke book_db, dari subnet network Docker
echo 'host  book_db  book_app  172.16.0.0/12  scram-sha-256' \
  | sudo tee -a /etc/postgresql/19/main/pg_hba.conf

# PostgreSQL baru bisa bind 172.17.0.1 setelah Docker membuat docker0 -> start setelah docker.service
sudo mkdir -p /etc/systemd/system/postgresql@19-main.service.d
printf '[Unit]\nAfter=docker.service\nWants=docker.service\n' \
  | sudo tee /etc/systemd/system/postgresql@19-main.service.d/after-docker.conf
sudo systemctl daemon-reload
sudo systemctl restart postgresql@19-main

ss -ltn | grep ':5432'          # harus ada 127.0.0.1:5432 DAN 172.17.0.1:5432
```

## 3. Uji dari dalam network Docker (sebelum deploy)

```bash
docker run --rm --add-host host.docker.internal:host-gateway \
  -e PGPASSWORD='<PASSWORD_KUAT>' postgres:19-alpine3.24 \
  psql -h host.docker.internal -U book_app -d book_db -c 'select current_user, inet_client_addr();'
```

Harus menampilkan `book_app` dan IP client `172.x.x.x`. Bila `connection refused` → cek langkah 2 (`ss -ltn`);
bila `no pg_hba.conf entry` → cek baris `pg_hba.conf`; bila *timeout* → firewall host memblokir dari bridge Docker.

## 4. Konfigurasi & secret di GitHub (TIDAK ada `.env` di server)

Kebijakan: **secret tidak disimpan di disk dev server.** Job deploy mengirim konfigurasi lewat
**stdin SSH** langsung ke proses `deploy.sh` (tidak ditulis ke file, tidak terlihat di `ps`).
Simpan di GitHub environment **`development`** (dijalankan dari laptop):

```bash
REPO=hendisantika/belajar-sesi12
# Secrets (diminta interaktif, tidak tampil di layar)
gh secret set DB_PASS                --repo $REPO --env development
gh secret set GRAFANA_ADMIN_PASSWORD --repo $REPO --env development

# Variables (bukan rahasia)
gh variable set DB_URL           --repo $REPO --env development --body "jdbc:postgresql://host.docker.internal:5432/book_db"
gh variable set DB_USER          --repo $REPO --env development --body "book_app"
gh variable set DB_NAME          --repo $REPO --env development --body "book_db"
gh variable set COMPOSE_PROFILES --repo $REPO --env development --body ""   # kosong -> tanpa container db
```

Opsional bila port bentrok: `GATEWAY_HOST_PORT`, `API_HOST_PORT`, `PROMETHEUS_HOST_PORT`, `GRAFANA_HOST_PORT`.

**Registry & pull image.** Dari dev server (idcloudhost), unduhan dari GHCR hanya ~20 KB/s, sedangkan Docker Hub
~50 MB/s (diukur 11/12/26 dengan layer 62 MB yang sama). Karena itu dev server pull dari Docker Hub:

```bash
gh variable set DEPLOY_REGISTRY --repo $REPO --env development --body "dockerhub"   # default: ghcr
gh variable set APP_ORGANIZATION --repo $REPO --env development --body "Autochem"  # /actuator/info app.organization.name
# opsional: batas waktu per percobaan pull (detik) & jumlah percobaan
gh variable set DEPLOY_PULL_TIMEOUT --repo $REPO --env development --body "300"
gh variable set DEPLOY_PULL_RETRIES --repo $REPO --env development --body "3"
```

Bila push ke Docker Hub dilewati (secret `DOCKERHUB_TOKEN` kosong), deploy otomatis kembali pull dari GHCR.
Ukur ulang kecepatan registry dari server (unduh satu layer ke `/dev/null`, tanpa menyimpan apa pun):

```bash
R=hendisantika/belajar-sesi12
D='<digest-layer>'    # mis. sha256:d65e121c..., lihat catatan di bawah
T=$(curl -s "https://ghcr.io/token?scope=repository:$R:pull" | sed -E 's/.*"token":"([^"]+)".*/\1/')
curl -sL -m 60 -o /dev/null -H "Authorization: Bearer $T" -w 'GHCR: %{speed_download} B/s\n' "https://ghcr.io/v2/$R/blobs/$D"
T=$(curl -s "https://auth.docker.io/token?service=registry.docker.io&scope=repository:$R:pull" | sed -E 's/.*"token":"([^"]+)".*/\1/')
curl -sL -m 60 -o /dev/null -H "Authorization: Bearer $T" -w 'Docker Hub: %{speed_download} B/s\n' "https://registry-1.docker.io/v2/$R/blobs/$D"
```

`<digest-layer>`: digest layer terbesar, mis. dari `docker buildx imagetools inspect --raw <image>@<digest-amd64>` di laptop.
`deploy.sh` menolak deploy bila `DB_USER`, `DB_PASS`, `GRAFANA_ADMIN_PASSWORD` atau `DB_URL` kosong.

Hapus `.env` lama dan sisa container/volume `db` dari percobaan deploy sebelumnya (data kosong):

```bash
shred -u /opt/book-service/.env 2>/dev/null || rm -f /opt/book-service/.env
docker rm -f sesi12-db-1 2>/dev/null; docker volume rm sesi12_pgdata 2>/dev/null; true
```

> **Catatan:** nilai environment tetap tersimpan di konfigurasi container milik Docker
> (`/var/lib/docker/containers/*/config.v2.json`, hanya root) dan terlihat lewat `docker inspect`
> oleh user grup `docker`. Itu sifat environment variable container; yang dihindari di sini adalah
> file `.env` di folder aplikasi.
>
> Di server **jangan** menjalankan `docker compose up` manual (secret tidak ada → container dibuat
> ulang tanpa password). Redeploy lewat *Actions → CI/CD → Run workflow*. Perintah baca seperti
> `docker compose ps` / `docker compose logs -f api` aman dipakai.

## 5. Deploy

Jalankan workflow (*Actions → CI/CD → Run workflow*, atau push ke `main`). Verifikasi di server:

```bash
cd /opt/book-service && docker compose ps
curl -s localhost:8081/actuator/health/readiness      # db UP
sudo -u postgres psql -d book_db -c 'select version, script, success from flyway_schema_history;'
```
