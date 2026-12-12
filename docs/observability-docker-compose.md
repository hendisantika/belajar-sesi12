# Grafana Stack via Docker Compose (Prometheus, Grafana, Loki, Tempo & Alloy)

Panduan menjalankan **Grafana stack lengkap** di laptop dengan Docker Compose, bersama aplikasi `book-service`.
Fungsinya sama dengan instalasi native di dev server ([`observability-dev-server.md`](observability-dev-server.md)),
tapi cukup satu perintah `docker compose up`, cocok untuk belajar atau mencoba dashboard, query log, dan trace
sebelum menyentuh server.

| Komponen | Image | Fungsi | URL di laptop |
|---|---|---|---|
| Prometheus | `prom/prometheus:v3.16.0` | scrape metrics `/actuator/prometheus`, alert rules | http://localhost:9090 |
| Grafana | `grafana/grafana:13.3.2` | dashboard, *Explore* log & trace | http://localhost:3000 |
| Loki | `grafana/loki:3.7.11` | penyimpanan & query log (LogQL) | http://localhost:3100 (API) |
| Tempo | `grafana/tempo:3.1.2` | penyimpanan & query trace (TraceQL) | http://localhost:3200 (API) |
| Alloy | `grafana/alloy:v1.22.1` | kirim log container → Loki, terima span OTLP → Tempo | http://localhost:12345 (UI) |

Semua port di-publish **hanya ke `127.0.0.1`** (tidak bisa diakses dari jaringan lain).

```
                      ┌──────────── network Compose "backend" ──────────────────────────────┐
 client ─► gateway ─► api (book-service) ──── span OTLP HTTP  alloy:4318 ──► Alloy ──► tempo:4317 ─► Tempo
            │          │  ▲                                                    │
            │          │  └── scrape /actuator/prometheus ◄── Prometheus       │ log (docker.sock)
            └──────────┴──── log stdout (json-file) ──────────────────────────►┘ ──► loki:3100 ─► Loki
                                                                                        ▲
                                    Grafana :3000 ── datasource Prometheus, Loki, Tempo ─┘
```

Terkait di README:

* [Grafana stack via Docker Compose (lokal)](../README.md#grafana-stack-via-docker-compose-lokal): ringkasan dokumen ini (komponen, `.env`, cek cepat).
* [Arsitektur](../README.md#arsitektur): diagram lokal gateway → api → Alloy → Loki/Tempo, Prometheus & Grafana.
* [Menjalankan → Seluruh stack dengan Docker Compose](../README.md#2-seluruh-stack-dengan-docker-compose): `.env`, profile, URL lokal.
* [Observability](../README.md#observability): sinyal yang dikumpulkan (health, metrics, tracing, log JSON, `correlationId`) & alert rules.
* [Akses Grafana dev server](../README.md#akses-grafana-dev-server): versi dev server (native, SSH tunnel).
* [CI/CD](../README.md#cicd-github-actions): smoke test CI mematikan export span (profile `observability` tidak dijalankan di CI).

Dokumen lain: dev server [`observability-dev-server.md`](observability-dev-server.md) (instalasi native; pasangan config: [bagian 8](observability-dev-server.md#8-padanan-dengan-grafana-stack-docker-compose)) ·
deploy aplikasi ke dev server [`deploy-dev-server.md`](deploy-dev-server.md) ([7.2 Compose vs native](deploy-dev-server.md#72-grafana-stack-docker-compose-vs-native-dev-server)) · masalah: [runbook bagian 5](troubleshooting.md#5-grafana-stack-lokal-docker-compose) ([`troubleshooting.md`](troubleshooting.md)) ·
evidence (deliverable): [`docs/evidence/`](evidence).

## 1. Prasyarat

* Docker Engine / Docker Desktop dengan **Docker Compose v2** (`docker compose version`); prasyarat aplikasi: [README → Prasyarat](../README.md#prasyarat).
* RAM bebas ± 2 GB untuk seluruh stack (aplikasi + PostgreSQL + 5 komponen observability).
* Port `8080`, `8081`, `3000`, `3100`, `3200`, `9090`, `12345` di `127.0.0.1` belum dipakai (ubah lewat `*_HOST_PORT` di
  `.env` bila bentrok, [langkah 6](#6-port--konfigurasi)).

## 2. Konfigurasi `.env`

```shell
cp .env.example .env      # .env TIDAK di-commit
```

Isi minimal (lihat [`.env.example`](../.env.example); variable lain: [README → Menjalankan](../README.md#2-seluruh-stack-dengan-docker-compose)):

```dotenv
COMPOSE_PROJECT_NAME=sesi12                 # Alloy hanya membaca log container project "sesi12"
COMPOSE_PROFILES=local-db,observability     # observability = Prometheus, Grafana, Loki, Tempo, Alloy
DB_PASS=ganti-dengan-password-kuat
GRAFANA_ADMIN_PASSWORD=ganti-dengan-password-kuat

# Tracing -> Tempo lewat Alloy
TRACING_SAMPLING=1.0                        # lokal: semua request ditrace
OTLP_TRACING_ENABLED=true
OTLP_TRACING_ENDPOINT=http://alloy:4318/v1/traces
```

> Sudah punya `.env` lama? Tambahkan tiga variable tracing di atas. Tanpa itu aplikasi **tidak mengirim span**
> (default `OTLP_TRACING_ENABLED=false`); log tetap masuk Loki.

## 3. Jalankan

```shell
docker compose up -d --build
docker compose ps
```

Semua service harus `Up`; `db`, `api`, `gateway` harus `(healthy)`. Kira-kira 30 detik setelah start, Loki baru
*ready* (sebelumnya `/ready` menjawab `Ingester not ready`, itu normal).
Container tidak *healthy* / restart terus → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) &
[perintah diagnosa container](troubleshooting.md#2-perintah-diagnosa-container).

> **Stack sudah jalan sebelumnya** (mis. hanya Prometheus & Grafana)? Container Grafana yang sudah ada **tidak**
> dibuat ulang, jadi datasource Loki/Tempo baru belum terbaca → `docker compose restart grafana`.

## 4. Verifikasi

```shell
curl -s localhost:3100/ready                                   # ready
curl -s localhost:3200/ready                                   # ready
curl -s -o /dev/null -w '%{http_code}\n' localhost:12345/-/ready   # 200
docker compose exec api printenv OTLP_TRACING_ENABLED          # true
```

Satu request end-to-end, lalu cari log & trace-nya:

```shell
CID=cek-$(date +%s)
curl -s -o /dev/null -H "X-Correlation-Id: $CID" "localhost:8080/api/books?name=naru"
sleep 15

# log gateway + api untuk request ini (Loki)
curl -sG localhost:3100/loki/api/v1/query_range --data-urlencode "query={env=\"local\"} | correlationId=\"$CID\"" \
  | jq -r '.data.result[].stream.service'                      # api, gateway

# traceId dari log api -> trace di Tempo
TID=$(docker compose logs --no-log-prefix api | grep "\"correlationId\":\"$CID\"" | tail -1 | jq -r .traceId)
curl -s localhost:3200/api/v2/traces/$TID | jq -r '.trace.resourceSpans[].scopeSpans[].spans[].name'   # http get /api/books
```

Datasource Grafana (ganti `<password>` dengan `GRAFANA_ADMIN_PASSWORD`):

```shell
for u in prometheus loki tempo; do curl -s -u admin:<password> localhost:3000/api/datasources/uid/$u/health; echo; done
# {"status":"OK",...} x3

# link log <-> trace tersimpan utuh (bukan kosong), lihat catatan escape di langkah 5
curl -s -u admin:<password> localhost:3000/api/datasources/uid/loki  | jq -r '.jsonData.derivedFields[].url'
# {env="local"} | correlationId="${__value.raw}"
# ${__value.raw}
curl -s -u admin:<password> localhost:3000/api/datasources/uid/tempo | jq -r '.jsonData.tracesToLogsV2.query'
# {env="local"} | traceId="${__trace.traceId}"
```

Semua verifikasi di atas sekaligus (hasilnya ditulis ke [`docs/evidence/grafana-stack-evidence.md`](evidence/grafana-stack-evidence.md)):

```shell
./scripts/collect-grafana-stack-evidence.sh
```

Bandingkan juga dengan evidence lain yang di-commit: [telusuri satu request via `correlationId`](evidence/health-log-evidence.md#5-telusuri-satu-request-lintas-layanan-via-correlationid)
(dari `docker compose logs`; dengan stack ini log & trace yang sama bisa dicari di Loki/Tempo) dan
[metrics Prometheus](evidence/health-log-evidence.md#6-metrics-prometheus).

Ada yang tidak sesuai? Perintah diagnosa lengkap (status komponen Alloy, metrics kirim log/span):
[runbook bagian 5](troubleshooting.md#5-grafana-stack-lokal-docker-compose).

## 5. Memakai Grafana

Buka http://localhost:3000, login `admin` / `GRAFANA_ADMIN_PASSWORD`. Isi dashboard, format log JSON & alert rules: [README → Observability](../README.md#observability).
Query yang sama berlaku di dev server (ganti `env="local"` → `env="dev"`): [LogQL berguna](observability-dev-server.md#64-query-logql-berguna),
[verifikasi trace & korelasi](observability-dev-server.md#73-verifikasi).

| Kebutuhan | Di Grafana |
|---|---|
| Dashboard aplikasi | *Dashboards → Sesi 12 → Book Service - Sesi 12* |
| Log aplikasi | *Explore* → **Loki** → `{service="api"}` |
| Error & warning | *Explore* → **Loki** → `{env="local", level=~"ERROR\|WARN"}` |
| Satu request (gateway + api) | *Explore* → **Loki** → `{env="local"} \| correlationId="<id>"` |
| Request 4xx/5xx di gateway | *Explore* → **Loki** → `{service="gateway"} \| json \| status >= 400` |
| Trace | *Explore* → **Tempo** → *Search*, atau TraceQL `{ resource.service.name = "book-service" }` |
| Trace untuk `correlationId` | TraceQL `{ span.correlation.id = "<id>" }` |
| Log → trace | baris log Loki → field `traceId` → **Lihat trace di Tempo** |
| Trace → log | span di Tempo → **Logs for this span** |

Catatan:

* **Escape `$${...}`:** provisioning Grafana mengganti `${...}` di file datasource dengan environment variable. Agar
  `${__value.raw}` (link `traceId`/`correlationId` di log) dan `${__trace.traceId}` (*Logs for this span*) tidak jadi
  kosong, file di [`grafana/provisioning/datasources/`](../observability/grafana/provisioning/datasources) menulis
  `$${__value.raw}` & `$${__trace.traceId}`. Tanpa escape, link membuka query kosong (`traceId=""`) walau health
  datasource OK. Ubah file datasource → tetap pakai `$${...}`, lalu `docker compose restart grafana`.
  Dev server: [observability-dev 7.4](observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana).
* Label log: `env="local"` (dev server: `env="dev"`), `service` (`api`/`gateway`), `container`, `level`.
  `correlationId`, `traceId`, `spanId` disimpan sebagai *structured metadata* (filter dengan `| nama="nilai"`).
* Trace baru bisa dicari (*Search*/TraceQL) setelah ± 30–60 detik; buka per `traceId` bisa seketika.
* Alloy hanya membaca log container `api` & `gateway` project `sesi12` (bukan db/prometheus/grafana/loki/tempo).

Latihan dengan evidence ([`docs/evidence/`](evidence)):

| Evidence | Coba lihat di Grafana stack |
|---|---|
| [Health, metrics & log](evidence/health-log-evidence.md) (`./scripts/collect-evidence.sh`) | log request di Loki `{env="local"} \| correlationId="<id>"`, lalu klik `traceId` → trace di Tempo; metrics di dashboard *Book Service* |
| [Kasus DB mati → readiness DOWN](evidence/troubleshooting-db-down.md) (`./scripts/simulate-db-down.sh`) | log di Loki `{service="api", level=~"ERROR\|WARN"}` (`Connection is not available`), panel *HTTP request rate per status* & *HikariCP connections* di dashboard, alert di Prometheus http://localhost:9090/alerts |
| [Grafana stack](evidence/grafana-stack-evidence.md) (`./scripts/collect-grafana-stack-evidence.sh`) | hasil lengkap langkah 4: komponen Alloy, log 1 request di Loki, trace di Tempo, link log ↔ trace |
| [Trivy scan](evidence/trivy-scan.md) | (tidak terkait observability; hasil scan image di pipeline CI) |

## 6. Port & konfigurasi

| Variable `.env` | Default | Service |
|---|---|---|
| `PROMETHEUS_HOST_PORT` | `9090` | Prometheus |
| `GRAFANA_HOST_PORT` | `3000` | Grafana |
| `LOKI_HOST_PORT` | `3100` | Loki API |
| `TEMPO_HOST_PORT` | `3200` | Tempo API |
| `ALLOY_HOST_PORT` | `12345` | UI Alloy |

| File | Isi |
|---|---|
| [`docker-compose.yml`](../docker-compose.yml) | service `prometheus`, `grafana`, `loki`, `tempo`, `alloy` (profile `observability`) |
| [`observability/loki/loki-compose.yaml`](../observability/loki/loki-compose.yaml) | Loki single binary, filesystem `/loki`, retensi 3 hari, structured metadata |
| [`observability/tempo/tempo-compose.yaml`](../observability/tempo/tempo-compose.yaml) | Tempo monolithic, OTLP gRPC `:4317`, storage `/var/tempo`, retensi 3 hari |
| [`observability/alloy/config-compose.alloy`](../observability/alloy/config-compose.alloy) | log container → Loki (label & structured metadata), OTLP `alloy:4318` → Tempo |
| [`observability/grafana/provisioning/datasources/`](../observability/grafana/provisioning/datasources) | datasource Prometheus, Loki (link `correlationId`/`traceId`), Tempo (trace → log); variable Grafana ditulis `$${...}` ([langkah 5](#5-memakai-grafana)) |
| [`observability/prometheus/prometheus.yml`](../observability/prometheus/prometheus.yml) | scrape `api:8080/actuator/prometheus` + alert rules |

Data tersimpan di volume `prometheus-data`, `grafana-data`, `loki-data`, `tempo-data`, `alloy-data`.

Pasangan tiap file untuk dev server (`*-dev-server.*`) & lokasinya di server: [observability-dev bagian 8](observability-dev-server.md#8-padanan-dengan-grafana-stack-docker-compose).

> Alloy berjalan sebagai **root** dan me-mount `/var/run/docker.sock` (read-only) untuk membaca log container. Akses
> ke Docker socket setara root di host. Ini wajar untuk **laptop**; di server, Alloy diinstal native dengan user `alloy`
> di grup `docker` ([observability-dev langkah 6](observability-dev-server.md#6-loki--alloy-log-container)).

## 7. Perbedaan dengan dev server

Alur yang disarankan: coba di laptop dengan dokumen ini → deploy aplikasi ke dev server ([`deploy-dev-server.md`](deploy-dev-server.md)) → pasang
Grafana stack native di dev server ([`observability-dev-server.md`](observability-dev-server.md)).

| | Docker Compose (laptop) | Dev server |
|---|---|---|
| Instalasi | container, profile `observability` | paket apt native (systemd): [Prometheus](observability-dev-server.md#1-prometheus), [Grafana](observability-dev-server.md#2-grafana), [Loki & Alloy](observability-dev-server.md#6-loki--alloy-log-container), [Tempo](observability-dev-server.md#7-tempo-tracing--korelasi-log--trace) |
| Label `env` | `local` | `dev` |
| Endpoint span aplikasi | `http://alloy:4318/v1/traces` (`.env`) | `http://host.docker.internal:4318/v1/traces` (Alloy di IP `docker0`), variable environment `development` ([observability-dev 7.2](observability-dev-server.md#72-aplikasi-aktifkan-export-span-variable-environment-development), [deploy-dev langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)) |
| Retensi Loki/Tempo | 3 hari | 15 hari |
| Akses Grafana | http://localhost:3000 | SSH tunnel → http://localhost:13000 ([observability-dev 3](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel), [README](../README.md#akses-grafana-dev-server), [deploy-dev 7.1](deploy-dev-server.md#71-akses-grafana-dev)) |
| Koneksi SSH | tidak ada; `docker compose` langsung di laptop | job *Deploy (SSH)* GitHub Actions, host key server diverifikasi dari repo secret `DEPLOY_KNOWN_HOSTS` (lihat catatan di bawah) |
| Config | `*-compose.*`, `grafana/provisioning/` (di-mount) | `*-dev-server.*`, `grafana/dev-server/` (disalin ke `/etc/...`, [2.3](observability-dev-server.md#23-provisioning-datasource--dashboard-dari-repo)) |

> **Jangan** aktifkan profile `observability` di dev server (`COMPOSE_PROFILES` environment `development` tetap
> kosong): port bentrok dengan service native → `docker compose up --wait` gagal & `deploy.sh` rollback. Penjelasan:
> [deploy-dev langkah 7.2](deploy-dev-server.md#72-grafana-stack-docker-compose-vs-native-dev-server).

> **`DEPLOY_KNOWN_HOSTS`** (hanya untuk deploy ke dev server, tidak dipakai stack lokal ini): isinya public host key
> server dalam format baris `known_hosts`. Port SSH dev bukan 22 → host ditulis `[<host>]:<port>`. Isi / perbarui dari laptop,
> **setelah** fingerprint dari `ssh-keyscan ... | ssh-keygen -lf -` dicocokkan dengan `sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub` di server:
>
> ```bash
> ssh-keyscan -p "$(gh variable get DEPLOY_PORT)" <ip-dev-server> 2>/dev/null | gh secret set DEPLOY_KNOWN_HOSTS
> ```
>
> Secret salah / kosong → deploy berhenti dengan `Host key verification failed` (aplikasi di dev tidak ter-update, sehingga
> log & trace baru di Grafana dev tetap dari versi lama). Langkah lengkap: [deploy-dev 4.1](deploy-dev-server.md#41-koneksi-ssh-deploy_known_hosts) ·
> diagnosa: [runbook bagian 6](troubleshooting.md#6-deploy-gagal-host-key-verification-failed-deploy_known_hosts) ·
> ringkas: [README → CI/CD](../README.md#cicd-github-actions).

## 8. Masalah umum

Ringkasan; versi lengkap (perintah diagnosa + 10 kasus gejala → cek → penyebab → perbaikan) ada di
[runbook bagian 5](troubleshooting.md#5-grafana-stack-lokal-docker-compose).

| Gejala | Penyebab & perbaikan |
|---|---|
| Datasource Loki/Tempo tidak ada di Grafana | Container Grafana lama tidak dibuat ulang → `docker compose restart grafana` |
| Klik `traceId` / `correlationId` / *Logs for this span* membuka query **kosong** (`traceId=""`) | File datasource memakai `${...}` tanpa escape → tulis `$${...}` lalu `docker compose restart grafana`; cek dengan perintah di [langkah 4](#4-verifikasi) |
| Log tidak muncul di Loki | `COMPOSE_PROJECT_NAME` bukan `sesi12` (filter Alloy); Loki belum *ready* (tunggu ± 30 detik); cek UI Alloy http://localhost:12345 & `docker compose logs alloy` |
| Trace tidak muncul di Tempo | `docker compose exec api printenv OTLP_TRACING_ENABLED` harus `true` (tambahkan ke `.env`, lalu `docker compose up -d api`); `curl -s localhost:12345/metrics \| grep otelcol_exporter_send_failed_spans` |
| Log `api` berisi `Failed to export spans` | Profile `observability` tidak jalan (Alloy tidak ada) tapi `OTLP_TRACING_ENABLED=true` → jalankan profile atau set `false` |
| Port sudah dipakai | ubah `*_HOST_PORT` di `.env` ([langkah 6](#6-port--konfigurasi)) |
| Disk laptop penuh (data log/trace) | [runbook bagian 5](troubleshooting.md#5-grafana-stack-lokal-docker-compose) (baris *Disk laptop penuh*), atau [langkah 9](#9-stop--hapus) |
| Masalah aplikasi lain (container *unhealthy*, Flyway, gateway, JVM) | [tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat), [diagnosa JVM](troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa) |

## 9. Stop & hapus

```shell
docker compose stop                          # hentikan, data tetap
docker compose down                          # hapus container, volume (data) tetap
docker compose down -v                       # hapus container + SEMUA volume (termasuk data PostgreSQL!)
docker volume rm sesi12_loki-data sesi12_tempo-data sesi12_alloy-data   # hapus data log & trace saja
```
