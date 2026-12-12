# Deploy ke Dev Server (PostgreSQL terinstall di host)

Dev server memakai **PostgreSQL 19 native** (paket Ubuntu, service `postgresql`), bukan container `db`.
Container `api` menjangkaunya lewat `host.docker.internal` (= IP bridge `docker0`, `172.17.0.1`).

```
 internet ─► :8080 gateway ─► api ──(host.docker.internal:5432)──► PostgreSQL 19 di host
             /api/**           │                                    listen: localhost, 172.17.0.1
             /swagger-ui       └── network sesi12_backend (172.16.0.0/12)   pg_hba: 172.16.0.0/12
             /actuator/**  (dev: GATEWAY_ACTUATOR=full, kecuali heapdump)
```

Gambaran lengkap lokal vs dev server (termasuk Prometheus/Grafana & SSH tunnel): [README → Arsitektur](../README.md#arsitektur).
Ingin mencoba stack yang sama di laptop dulu (PostgreSQL container, profile `local-db`): [README → Menjalankan](../README.md#menjalankan);
Grafana stack (Prometheus, Grafana, Loki, Tempo, Alloy) di laptop via Docker Compose: [`observability-docker-compose.md`](observability-docker-compose.md).

Image aplikasi di-pull dari **Docker Hub** (`docker.io/hendisantika/belajar-sesi12:<run_number>`), bukan GHCR,
karena GHCR sangat lambat dari dev server (lihat [langkah 5](#5-registry-image-docker-hub-deploy_registrydockerhub)).

Terkait di README: [CI/CD & deploy](../README.md#cicd-github-actions) · [Docker image](../README.md#docker-image) ·
[Perbandingan pull image](../README.md#perbandingan-pull-image-di-dev-server) · [Flyway migration](../README.md#flyway-migration) ·
[Actuator info](../README.md#actuator-info-actuatorinfo-port-8081-localhost) · [API documentation (Swagger UI)](../README.md#api-documentation-swagger-ui).
Bila deploy gagal: [runbook troubleshooting](troubleshooting.md) ([diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat), [perintah container](troubleshooting.md#2-perintah-diagnosa-container),
[diagnosa JVM](troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa), [pull image lambat](troubleshooting.md#4-kasus-pull-image-lambat-saat-deploy-dev-server)); gejala → bagian runbook ada di [langkah 6](#6-deploy).
Monitoring (Prometheus, Grafana, Loki & Tempo) **tidak** ikut deploy ini; di-install manual sekali → [`observability-dev-server.md`](observability-dev-server.md)
(akses Grafana dev: [langkah 7.1](#71-akses-grafana-dev)).
Actuator aplikasi di dev server **terbuka lengkap** lewat gateway `:8080` (konfigurasi di [langkah 4](#4-konfigurasi--secret-di-github-tidak-ada-env-di-server),
verifikasi di [langkah 6](#6-deploy), pemakaian di [observability 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)).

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

`172.17.0.1:5432` hilang setelah reboot → PostgreSQL start sebelum `docker0` ada (cek drop-in `after-docker.conf`).
Gejalanya setelah deploy: readiness `DOWN` / gateway `504` → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (baris *Health `DOWN`*).

## 3. Uji dari dalam network Docker (sebelum deploy)

```bash
docker run --rm --add-host host.docker.internal:host-gateway \
  -e PGPASSWORD='<PASSWORD_KUAT>' postgres:19-alpine3.24 \
  psql -h host.docker.internal -U book_app -d book_db -c 'select current_user, inet_client_addr();'
```

Harus menampilkan `book_app` dan IP client `172.x.x.x`. Bila `connection refused` → cek langkah 2 (`ss -ltn`);
bila `no pg_hba.conf entry` → cek baris `pg_hba.conf`; bila *timeout* → firewall host memblokir dari bridge Docker.
Gejala yang sama setelah deploy muncul sebagai readiness `DOWN` / gateway `504` → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat)
(contoh kasus DB mati: [evidence DB down](evidence/troubleshooting-db-down.md)).

## 4. Konfigurasi & secret di GitHub (TIDAK ada `.env` di server)

Kebijakan: **secret tidak disimpan di disk dev server.** Job deploy mengirim konfigurasi lewat
**stdin SSH** langsung ke proses `deploy.sh` (tidak ditulis ke file, tidak terlihat di `ps`).
Simpan di GitHub environment **`development`** (dijalankan dari laptop):

> Secret/variable koneksi SSH (`DEPLOY_ENABLED`, `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_PORT`, `DEPLOY_SSH_KEY`,
> `DEPLOY_KNOWN_HOSTS`) dijelaskan di [README → CI/CD](../README.md#cicd-github-actions); cara isi `DEPLOY_KNOWN_HOSTS`
> untuk dev server di [langkah 4.1](#41-koneksi-ssh-deploy_known_hosts). Di bawah ini konfigurasi aplikasinya.

```bash
REPO=hendisantika/belajar-sesi12
# Secrets (diminta interaktif, tidak tampil di layar)
gh secret set DB_PASS                --repo $REPO --env development
gh secret set GRAFANA_ADMIN_PASSWORD --repo $REPO --env development   # opsional di dev (lihat catatan di bawah)

# Variables (bukan rahasia)
gh variable set DB_URL           --repo $REPO --env development --body "jdbc:postgresql://host.docker.internal:5432/book_db"
gh variable set DB_USER          --repo $REPO --env development --body "book_app"
gh variable set DB_NAME          --repo $REPO --env development --body "book_db"
gh variable set COMPOSE_PROFILES --repo $REPO --env development --body ""   # kosong -> tanpa container db & tanpa Grafana stack Compose (langkah 7.2)
gh variable set DEPLOY_REGISTRY  --repo $REPO --env development --body "dockerhub"  # pull dari Docker Hub (langkah 5)
gh variable set APP_ORGANIZATION --repo $REPO --env development --body "Autochem"   # /actuator/info app.organization.name
# Actuator lengkap lewat gateway (KHUSUS dev; production: biarkan default -> hanya /actuator/health tanpa detail)
gh variable set GATEWAY_ACTUATOR          --repo $REPO --env development --body "full"
gh variable set ACTUATOR_EXPOSURE_INCLUDE --repo $REPO --env development --body "*"
gh variable set ACTUATOR_EXPOSURE_EXCLUDE --repo $REPO --env development --body "heapdump"
# Tracing ke Tempo (butuh Tempo & Alloy di server: observability-dev-server.md langkah 7)
gh variable set OTLP_TRACING_ENABLED  --repo $REPO --env development --body "true"
gh variable set OTLP_TRACING_ENDPOINT --repo $REPO --env development --body "http://host.docker.internal:4318/v1/traces"
gh variable set TRACING_SAMPLING      --repo $REPO --env development --body "1.0"
```

Variable actuator (hanya environment `development`):

| Variable | Nilai dev | Efek | Production (default bila tidak di-set) |
|---|---|---|---|
| `GATEWAY_ACTUATOR` | `full` | gateway `:8080` meneruskan semua `/actuator/**` | `health` → hanya `GET /actuator/health`, tanpa detail, `DOWN` → 503 |
| `ACTUATOR_EXPOSURE_INCLUDE` | `*` | aplikasi mengekspos semua endpoint actuator | `health,info,prometheus` |
| `ACTUATOR_EXPOSURE_EXCLUDE` | `heapdump` | kecuali `heapdump` (isi memori JVM, termasuk password DB) | *(kosong)* |

Perubahan variable berlaku di deploy berikutnya (*Run workflow*): `deploy.sh` me-render ulang template gateway lalu
reload nginx; aplikasi dibuat ulang bila env-nya berubah. Detail mode `none`/`health`/`full`:
[README → Observability](../README.md#observability). Endpoint ini **tanpa autentikasi** — jangan set nilai dev di
environment `production`.

Opsional bila port bentrok: `GATEWAY_HOST_PORT`, `API_HOST_PORT`, `PROMETHEUS_HOST_PORT`, `GRAFANA_HOST_PORT`.
`PROMETHEUS_HOST_PORT`/`GRAFANA_HOST_PORT`/`LOKI_HOST_PORT`/`TEMPO_HOST_PORT`/`ALLOY_HOST_PORT` hanya berlaku untuk profile
Compose `observability` (tidak dipakai di dev, [langkah 7.2](#72-grafana-stack-docker-compose-vs-native-dev-server)).
Bila `API_HOST_PORT` diubah dari `8081`, samakan target scrape Prometheus native
([observability langkah 1.2](observability-dev-server.md#12-konfigurasi-scrape--alert-rules-dari-repo)).
`deploy.sh` menolak deploy bila `DB_USER`, `DB_PASS` atau `DB_URL` kosong (`GRAFANA_ADMIN_PASSWORD` hanya
wajib bila profile `observability` aktif; di dev server Grafana di-install manual dan password admin-nya diatur
di sana → [observability langkah 2.4](observability-dev-server.md#24-start--set-password-admin)).
Container jalan tapi restart terus / konfigurasi terasa hilang → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat)
(baris *Container restart terus*).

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

### 4.1 Koneksi SSH: `DEPLOY_KNOWN_HOSTS`

Job deploy menulis isi secret ini ke `~/.ssh/known_hosts` runner, lalu `ssh`/`scp` berjalan dengan `BatchMode yes`:
runner **hanya mau konek bila host key dev server cocok** (tanpa prompt, cegah MITM). Isinya = public host key server
dalam format baris `known_hosts`.

| Item | Dev server |
|---|---|
| Lokasi secret | **repo secret** (bukan environment `development`), sama seperti `DEPLOY_HOST`/`DEPLOY_USER`/`DEPLOY_SSH_KEY` |
| Port SSH | non-22 → repo variable `DEPLOY_PORT`; host di `known_hosts` ditulis `[<host>]:<port>` |
| Isi | 3 baris: `ssh-ed25519`, `ecdsa-sha2-nistp256`, `ssh-rsa` (satu baris yang cocok sudah cukup) |
| Contoh baris | `[203.0.113.10]:2222 ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA...` |

Isi / perbarui (dari laptop). Host diketik manual karena `DEPLOY_HOST` adalah secret (tidak bisa dibaca balik):

```bash
REPO=hendisantika/belajar-sesi12
HOST=<ip-dev-server>
PORT=$(gh variable get DEPLOY_PORT --repo $REPO)

# 1. Fingerprint dari jaringan
ssh-keyscan -p "$PORT" "$HOST" 2>/dev/null | ssh-keygen -lf -

# 2. Bandingkan dengan fingerprint di server sendiri (lewat sesi SSH/konsol yang sudah tepercaya)
#    sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
#    atau dengan known_hosts laptop yang sudah pernah konek: ssh-keygen -F "[$HOST]:$PORT" -l

# 3. Bila SHA256:... sama -> simpan (di-pipe, tidak ditulis ke disk)
ssh-keyscan -p "$PORT" "$HOST" 2>/dev/null | gh secret set DEPLOY_KNOWN_HOSTS --repo $REPO
```

`ssh-keyscan` menerima key apa pun yang dikirim server saat itu, jadi langkah 2 yang membuat secret ini bisa dipercaya.

| Gejala di job *Deploy (SSH)* | Penyebab | Tindakan |
|---|---|---|
| `Host key verification failed` di *Copy compose & config ke server* | secret kosong / salah / entri untuk port lain (`[<host>]:<port-lain>`, mis. port SSH diganti) | ulangi langkah 1–3 |
| Gagal setelah server di-reinstall / SSH host key di-regenerate | host key server memang berganti | verifikasi fingerprint baru di server (langkah 2), lalu langkah 3 |
| Host key berubah tanpa ada perubahan server | kemungkinan IP berpindah atau MITM | **jangan** langsung scan ulang; cek ke admin server dulu |

Secret ini tidak berlaku surut: perubahan dipakai di run berikutnya (*Re-run jobs* / *Run workflow*).

## 5. Registry image: Docker Hub (`DEPLOY_REGISTRY=dockerhub`)

### Kenapa Docker Hub

Diukur 11/12/26 dari dev server, mengunduh layer 62 MB yang sama:

| Registry | Kecepatan | Pull saat deploy |
|---|---|---|
| GHCR | ~20 KB/s | 7–10 menit, sering timeout (run #24, #25) |
| Docker Hub | ~50 MB/s | ~20 detik (run #26, #27) |

Detail investigasi: [troubleshooting kasus 4](troubleshooting.md#4-kasus-pull-image-lambat-saat-deploy-dev-server).
Ringkasan per run & efek layered jar: [README → Perbandingan pull image](../README.md#perbandingan-pull-image-di-dev-server)
(layered jar: [README → Docker image](../README.md#docker-image)).

### Prasyarat (sekali)

1. Pipeline sudah push ke Docker Hub: variable repository `DOCKERHUB_USERNAME` + secret `DOCKERHUB_TOKEN`
   (lihat [README → CI/CD](../README.md#cicd-github-actions)). Cek di *Summary* run: ada baris `### Docker Hub: docker.io/...:<run_number>`.
2. Repository Docker Hub **public**, sehingga server tidak perlu `docker login` (token tidak disimpan di server).
   Cek tanpa login (laptop atau server):

   ```bash
   R=hendisantika/belajar-sesi12
   T=$(curl -s "https://auth.docker.io/token?service=registry.docker.io&scope=repository:$R:pull" | sed -E 's/.*"token":"([^"]+)".*/\1/')
   curl -s -o /dev/null -w 'manifest :latest -> HTTP %{http_code}\n' -H "Authorization: Bearer $T" \
     -H 'Accept: application/vnd.oci.image.index.v1+json' "https://registry-1.docker.io/v2/$R/manifests/latest"
   # HTTP 200 = bisa di-pull tanpa login; 401 = repository private
   ```

### Aktifkan

```bash
REPO=hendisantika/belajar-sesi12
gh variable set DEPLOY_REGISTRY --repo $REPO --env development --body "dockerhub"
gh variable list --repo $REPO --env development | grep DEPLOY_REGISTRY
# opsional: batas waktu per percobaan pull (detik, default 300) & jumlah percobaan (default 3)
gh variable set DEPLOY_PULL_TIMEOUT --repo $REPO --env development --body "300"
gh variable set DEPLOY_PULL_RETRIES --repo $REPO --env development --body "3"
```

Berlaku mulai deploy berikutnya. Nama langkah di job deploy ikut menampilkan registry: *Deploy image 27 (dockerhub)*.

### Verifikasi

Log job deploy:

```
>> Deploy docker.io/hendisantika/belajar-sesi12:27 (sebelumnya: 26), profiles='dev'
>> docker compose pull api (percobaan 1/3, timeout 300s)
>> Deploy sukses: docker.io/hendisantika/belajar-sesi12:27 healthy
```

Di server:

```bash
cd /opt/book-service
docker compose ps --format '{{.Service}}\t{{.Image}}\t{{.Status}}'   # api  docker.io/hendisantika/belajar-sesi12:<N>  healthy
cat .current-tag                                                      # tag yang sedang jalan (dipakai rollback)
```

Log masih `ghcr.io/...` → variable belum terbaca di environment `development` (cek nama environment & ejaan).
Pull tetap lambat / `exit 124` → [runbook kasus 4: diagnosa](troubleshooting.md#diagnosa).

### Fallback & kembali ke GHCR

* Bila langkah push Docker Hub dilewati (secret `DOCKERHUB_TOKEN` kosong / dihapus), deploy **otomatis** pull dari GHCR.
* Rollback `deploy.sh` memakai tag sebelumnya dari registry yang sama; setiap run sejak push Docker Hub aktif
  ada di kedua registry, jadi tag lama tetap tersedia.
* Kembali ke GHCR (mis. Docker Hub kena rate limit / sedang gangguan):

  ```bash
  gh variable set DEPLOY_REGISTRY --repo hendisantika/belajar-sesi12 --env development --body "ghcr"
  # atau hapus variable -> default ghcr
  gh variable delete DEPLOY_REGISTRY --repo hendisantika/belajar-sesi12 --env development
  ```

* Pull anonim Docker Hub dibatasi *rate limit* per IP. Satu deploy = satu pull per tag, jauh di bawah batas;
  bila suatu saat kena `toomanyrequests`, pindah sementara ke `ghcr` ([runbook kasus 4: bila terjadi lagi](troubleshooting.md#bila-terjadi-lagi)).

### Ukur ulang kecepatan registry

Bagian dari [diagnosa kasus pull image lambat](troubleshooting.md#4-kasus-pull-image-lambat-saat-deploy-dev-server) (langkah 3 di runbook).

Unduh satu layer yang sama ke `/dev/null` dari kedua registry (di server, tidak menyimpan apa pun):

```bash
R=hendisantika/belajar-sesi12
D='<digest-layer>'    # mis. sha256:d65e121c..., lihat catatan di bawah
T=$(curl -s "https://ghcr.io/token?scope=repository:$R:pull" | sed -E 's/.*"token":"([^"]+)".*/\1/')
curl -sL -m 60 -o /dev/null -H "Authorization: Bearer $T" -w 'GHCR: %{speed_download} B/s\n' "https://ghcr.io/v2/$R/blobs/$D"
T=$(curl -s "https://auth.docker.io/token?service=registry.docker.io&scope=repository:$R:pull" | sed -E 's/.*"token":"([^"]+)".*/\1/')
curl -sL -m 60 -o /dev/null -H "Authorization: Bearer $T" -w 'Docker Hub: %{speed_download} B/s\n' "https://registry-1.docker.io/v2/$R/blobs/$D"
```

`<digest-layer>`: digest layer terbesar, mis. dari `docker buildx imagetools inspect --raw <image>@<digest-amd64>` di laptop.

## 6. Deploy

Jalankan workflow (*Actions → CI/CD → Run workflow*, atau push ke `main`). Verifikasi di server:

```bash
cd /opt/book-service && docker compose ps            # image api: docker.io/hendisantika/belajar-sesi12:<N>
curl -s localhost:8081/actuator/health/readiness      # db UP
sudo -u postgres psql -d book_db -c 'select version, script, success from flyway_schema_history;'
curl -s localhost:8081/actuator/info                  # versi = run number, git commit, JVM, organisasi
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/swagger-ui/index.html   # 200 (SWAGGER_ENABLED=true)
```

Actuator dari laptop. Dev server memakai `GATEWAY_ACTUATOR=full` → semua endpoint (kecuali `heapdump`) terbuka:

```bash
H=http://<DEV_HOST>:8080
curl -s $H/actuator | jq '._links | keys'                     # daftar endpoint
curl -s $H/actuator/health | jq -c '.status, (.components | keys)'   # "UP" + db, diskSpace, livenessState, ...
curl -s $H/actuator/info | jq -c '[.app.version, .git.commit.idAbbrev]'   # harus = run number & commit deploy terakhir
curl -s $H/actuator/metrics/http.server.requests | jq -c '.measurements'
```

Cek cepat setelah deploy — status per endpoint:

```bash
for p in /actuator /actuator/health /actuator/info /actuator/prometheus /actuator/env /actuator/loggers /actuator/heapdump /api/books; do
  printf '%-22s %s\n' "$p" "$(curl -s -o /dev/null -w '%{http_code}' $H$p)"
done
# semua 200, kecuali /actuator/heapdump 404 (sengaja dikecualikan)
```

Pemakaian endpoint saat diagnosa (metrics, `loggers` runtime, `threaddump`): [observability 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)
& [runbook: diagnosa JVM](troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa) (kolom *Dev (actuator)*).

Untuk production **jangan** set ketiga variable actuator: default-nya hanya `GET /actuator/health` (status tanpa
detail, `DOWN` → HTTP 503) yang terbuka di gateway. Lihat [README → Observability](../README.md#observability).

Uji API publik dari laptop (pagination & dynamic query, format respons di
[README → Pagination & dynamic query](../README.md#pagination--dynamic-query-get-apibooks)):

```bash
curl -s 'http://<DEV_HOST>:8080/api/books?name=naru&page=0&size=10&sort=name,asc' -H 'accept: application/json'
# {"content":[{"id":1,"name":"Naruto",...}],"page":{"size":10,"number":0,"totalElements":1,"totalPages":1}}
```

* Nama file migration mengikuti [konvensi Flyway di README](../README.md#flyway-migration).
* Isi `/actuator/info`: [README → Actuator info](../README.md#actuator-info-actuatorinfo-port-8081-localhost).
* Endpoint API & Swagger UI: [README → API documentation](../README.md#api-documentation-swagger-ui) dan [API endpoints](../README.md#api-endpoints).

Bila deploy gagal (versi lama tetap jalan karena rollback `deploy.sh`):

| Gejala | Runbook |
|---|---|
| `pull gagal (exit 124, timeout)`, langkah *Deploy image* lama | [Kasus 4: pull image lambat](troubleshooting.md#4-kasus-pull-image-lambat-saat-deploy-dev-server) → cek [`DEPLOY_REGISTRY`](#5-registry-image-docker-hub-deploy_registrydockerhub) |
| `deploy.sh` menolak: variable/secret kosong | [Langkah 4](#4-konfigurasi--secret-di-github-tidak-ada-env-di-server) (environment `development`) |
| Container `api` tidak *healthy* / restart terus (OOM) | [Tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) & [perintah diagnosa container](troubleshooting.md#2-perintah-diagnosa-container) |
| Readiness `DOWN` (`db`), gateway `504` | [Tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) → ulangi [langkah 3](#3-uji-dari-dalam-network-docker-sebelum-deploy) |
| Flyway gagal saat start (checksum / versi duplikat / extension) | [Tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (baris Flyway) |
| Route baru di gateway tetap 404 | [Tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (reload nginx, otomatis di `deploy.sh`) |
| `/actuator/...` 404 lewat `:8080` (selain `heapdump`) | [Tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (baris *Actuator dev 404*) → cek variable actuator di [langkah 4](#4-konfigurasi--secret-di-github-tidak-ada-env-di-server) |
| Gateway gagal start: `open() "/etc/nginx/actuator/<x>.conf" failed` | `GATEWAY_ACTUATOR` salah ketik → `none` / `health` / `full` ([tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat)) |
| `/actuator/info` versi ≠ run terbaru | Deploy gagal & `deploy.sh` rollback ke image lama → lihat log langkah *Deploy image* di run tersebut |
| App lambat / hang / memori naik | Dashboard Grafana ([akses via SSH tunnel](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)) / actuator `metrics`, `threaddump` ([3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)) → [Diagnosa JVM](troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa) |
| Alert Prometheus *firing* | [Tabel sinyal → tindakan](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel) |

## 7. Langkah berikutnya: monitoring

Setelah deploy pertama *healthy*, pasang observability native di dev server (sekali, tidak ikut pipeline):
[`observability-dev-server.md`](observability-dev-server.md) — [0. Prasyarat](observability-dev-server.md#0-prasyarat) → [1. Prometheus](observability-dev-server.md#1-prometheus) →
[2. Grafana](observability-dev-server.md#2-grafana) → [3. Akses dari laptop](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel) →
[6. Loki & Alloy (log)](observability-dev-server.md#6-loki--alloy-log-container) → [7. Tempo (trace)](observability-dev-server.md#7-tempo-tracing--korelasi-log--trace).
Target Prometheus down / Grafana tidak bisa dibuka → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat)
(baris *Target Prometheus `book-service` down* & *Grafana dev tidak bisa dibuka*).
Sinyal yang dikumpulkan & alert rules: [README → Observability](../README.md#observability).
Prometheus & Grafana untuk **tren**; actuator lewat gateway ([observability 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)) untuk nilai **saat ini** tanpa SSH tunnel.
Deploy berikutnya tidak mengganggu monitoring: Prometheus terus scrape `127.0.0.1:8081` (rollback/restart container
hanya terlihat sebagai jeda singkat di grafik).

### 7.1 Akses Grafana dev

Grafana, Prometheus, Loki & Tempo hanya listen di `127.0.0.1` server → buka **SSH tunnel** dari laptop (koneksi SSH yang
sama dengan pipeline, [langkah 4](#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)). Biarkan terminalnya tetap jalan
(berhasil = diam tanpa output, tutup dengan `Ctrl+C`):

```bash
ssh -p <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy -N -L 13000:127.0.0.1:3000 -L 19090:127.0.0.1:9090 <DEV_USERNAME>@<DEV_HOST>
```

| Buka | URL |
|---|---|
| Grafana dev (login `admin`) | http://localhost:13000 |
| Prometheus dev | http://localhost:19090/targets |

* Port lokal `13000`/`19090` agar tidak bentrok dengan Grafana/Prometheus Compose di laptop (`3000`/`9090`).
* Password `admin` di-set saat instalasi ([observability langkah 2.4](observability-dev-server.md#24-start--set-password-admin)), tidak ada di
  repo/GitHub; lupa → reset di server ([observability langkah 3](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)).
* Perintah sengaja **satu baris**: versi multi-baris sering rusak saat disalin → `ssh: hostname contains invalid characters`.

Cek hasil deploy di Grafana:

| Setelah deploy, cek | Di Grafana |
|---|---|
| App naik & menerima request | *Dashboards → Sesi 12 → Book Service - Sesi 12* (panel *Service up*, *Uptime* reset = container baru) |
| Error saat start | *Explore* → **Loki** → `{service="api", level=~"ERROR\|WARN"}` |
| Satu request end-to-end | *Explore* → **Loki** → `{env="dev"} \| correlationId="<id>"` → field `traceId` → **Lihat trace di Tempo** |
| Trace terbaru | *Explore* → **Tempo** → TraceQL `{ resource.service.name = "book-service" }` |

Ringkasan yang sama ada di [README → Akses Grafana dev server](../README.md#akses-grafana-dev-server); tidak bisa dibuka /
login ditolak → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (baris *Grafana dev tidak bisa dibuka*).

> **Link log ↔ trace membuka query kosong** (`traceId=""`, `correlationId=""`) walau health datasource OK? Provisioning
> Grafana mengganti `${__value.raw}` / `${__trace.traceId}` di file datasource dengan environment variable (kosong).
> File di repo sudah memakai escape `$${...}` dan sudah diterapkan di dev server 12/12/2026; cara cek & terapkan ulang:
> [observability-dev 7.4](observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana).

### 7.2 Grafana stack: Docker Compose vs native (dev server)

Repo ini punya **dua cara** menjalankan Grafana stack (Prometheus, Grafana, Loki, Tempo, Alloy) dengan fungsi yang sama:

| | Docker Compose (laptop) | Native (dev server) |
|---|---|---|
| Panduan | [`observability-docker-compose.md`](observability-docker-compose.md) | [`observability-dev-server.md`](observability-dev-server.md) |
| Cara jalan | profile Compose `observability` (`docker compose up -d`) | paket apt + systemd, di-install sekali (tidak ikut pipeline) |
| Siklus hidup | ikut `docker compose up/down` aplikasi | terpisah dari deploy → rollback/redeploy aplikasi tidak menghapus data monitoring |
| Endpoint span aplikasi | `http://alloy:4318/v1/traces` | `http://host.docker.internal:4318/v1/traces` (Alloy di IP `docker0`) |
| Label log `env` | `local` | `dev` |
| Retensi Loki/Tempo | 3 hari | 15 hari |
| Akses Grafana | http://localhost:3000 | SSH tunnel → http://localhost:13000 ([langkah 7.1](#71-akses-grafana-dev)) |

**Di dev server jangan aktifkan profile `observability`** (`COMPOSE_PROFILES` tetap kosong):

* Port `127.0.0.1:3000`, `3100`, `3200`, `9090`, `12345` sudah dipakai service native → container gagal start
  (*address already in use*), `docker compose up --wait` gagal dan `deploy.sh` rollback.
* Log container akan dikirim dua kali (Alloy native + Alloy container) dan data monitoring hilang tiap
  `docker compose down`.
* Variable `OTLP_TRACING_ENDPOINT` di environment `development` mengarah ke Alloy native, bukan `alloy:4318`.

Alur yang disarankan: coba dashboard, query LogQL/TraceQL & alert di **laptop** dengan Docker Compose dulu, lalu pasang
versi native di dev server. File config keduanya ada di repo berdampingan: `*-compose.*` & `grafana/provisioning/`
(laptop), `*-dev-server.*` & `grafana/dev-server/` (dev server).

**Perubahan config observability tidak ikut deploy.** Pipeline hanya men-deploy `api` & `gateway`; file di
`observability/**/*-dev-server.*` dan `observability/grafana/dev-server/` harus disalin manual ke server lalu service
terkait di-restart. Contoh: perbaikan escape `$${...}` di datasource Loki/Tempo (link log ↔ trace kosong) diterapkan
manual → [observability-dev 7.4](observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana). Di laptop cukup
`docker compose restart grafana` karena folder `grafana/provisioning/` di-mount.

