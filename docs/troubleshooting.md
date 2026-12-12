# Runbook Troubleshooting — Container Unhealthy & Pipeline Gagal

Prinsip: **mulai dari log, metrics, dan health sebelum menebak.**

Terkait di README: [Menjalankan](../README.md#menjalankan) · [Flyway migration](../README.md#flyway-migration) ·
[Docker image](../README.md#docker-image) · [CI/CD](../README.md#cicd-github-actions) · [Observability](../README.md#observability) ·
[Actuator info](../README.md#actuator-info-actuatorinfo-port-8081-localhost) · [Arsitektur](../README.md#arsitektur) (alur gateway → api → db) ·
[Evidence](../README.md#evidence-deliverable) (contoh kasus DB mati & tafsir Trivy).
Dev server: [`deploy-dev-server.md`](deploy-dev-server.md) (PostgreSQL host, konfigurasi tanpa `.env`, registry Docker Hub) — gejala deploy gagal
→ bagian runbook ada di [langkah 6](deploy-dev-server.md#6-deploy).
Monitoring dev server: [`observability-dev-server.md`](observability-dev-server.md) (Prometheus, Grafana, Loki & Tempo native, akses via SSH tunnel —
[cara akses Grafana dev](#akses-grafana-dev-server)) — alert/metrics → bagian runbook ada di [tabel sinyal → tindakan](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel).
Deploy gagal `Host key verification failed` (secret `DEPLOY_KNOWN_HOSTS`) → [bagian 6](#6-deploy-gagal-host-key-verification-failed-deploy_known_hosts).
Grafana stack lokal (Docker Compose: Prometheus, Grafana, Loki, Tempo, Alloy): [`observability-docker-compose.md`](observability-docker-compose.md) → runbook-nya di [bagian 5](#5-grafana-stack-lokal-docker-compose).
Actuator dev server **terbuka lengkap** lewat gateway (`GATEWAY_ACTUATOR=full`, kecuali `heapdump`): `http://<DEV_HOST>:8080/actuator/**`
tanpa SSH tunnel → contoh & daftar endpoint di [observability langkah 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev). Production: default hanya `GET /actuator/health`.

## Akses Grafana dev server

Banyak langkah di runbook ini (tren metrics, log Loki, trace Tempo) dibaca di **Grafana dev**. Grafana hanya listen
di `127.0.0.1:3000` server → buka SSH tunnel dari laptop, biarkan terminalnya tetap jalan (berhasil = diam tanpa output):

```shell
ssh -p <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy -N -L 13000:127.0.0.1:3000 -L 19090:127.0.0.1:9090 <DEV_USERNAME>@<DEV_HOST>
```

| Buka | Untuk |
|---|---|
| http://localhost:13000 (login `admin`) | Grafana dev: dashboard *Book Service*, *Explore* → **Loki** (log) / **Tempo** (trace) |
| http://localhost:19090/targets | Prometheus dev: status scrape (`book-service`, `node`, `loki`, `tempo`, `alloy`, `prometheus`) |

Port lokal `13000`/`19090` agar tidak bentrok dengan Grafana/Prometheus Compose lokal (`3000`/`9090`). Perintah sengaja
satu baris (versi multi-baris sering rusak saat disalin). Password `admin` & cara reset:
[observability-dev langkah 3](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel); ringkasan: [README → Akses Grafana dev server](../README.md#akses-grafana-dev-server).
Tidak bisa dibuka / login ditolak → baris *Grafana dev tidak bisa dibuka* di tabel di bawah.
Link log ↔ trace (`traceId`, `correlationId`, *Logs for this span*) membuka query kosong → baris *Grafana dev: … query
kosong* di tabel di bawah ([perbaikan escape `$${...}`](observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana)).

## 1. Tabel diagnosa cepat

| Gejala | Cek dengan | Penyebab umum | Perbaikan |
|---|---|---|---|
| Container restart terus | `docker compose ps`, `docker logs <c>`, `docker inspect -f '{{.State.OOMKilled}} {{.State.ExitCode}}' <c>` | OOMKilled (exit 137), env var hilang | Naikkan `deploy.resources.limits.memory` / atur `-XX:MaxRAMPercentage` ([README → Docker image](../README.md#docker-image)), lengkapi `.env` (dev server: variable/secret environment `development`, [deploy-dev langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)). Dev: tren heap (panel *JVM heap used*) & restart (*Uptime*) terlihat di Grafana ([akses](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)). |
| Health `DOWN` | `curl localhost:8081/actuator/health` (detail). Dari luar: dev `curl <DEV_HOST>:8080/actuator/health` → **detail lengkap** ([3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)); production → status per komponen saja, HTTP 503 | DB belum siap / mati, kredensial salah | `depends_on: condition: service_healthy`, cek `DB_*` di `.env` — lihat [evidence](evidence/troubleshooting-db-down.md). Dev server (PostgreSQL host): cek `listen_addresses`/`pg_hba` ([langkah 2](deploy-dev-server.md#2-izinkan-koneksi-dari-container-docker)) lalu uji dari container ([langkah 3](deploy-dev-server.md#3-uji-dari-dalam-network-docker-sebelum-deploy)). Dev: alert `BookServiceDown` / `BookServiceHighErrorRate` ([sinyal → tindakan](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)). |
| Health menggantung / gateway `504` | `curl -w '%{time_total}'`, log `HikariPool ... request timed out`; dev: `curl <DEV_HOST>:8080/actuator/metrics/hikaricp.connections.pending` & `/actuator/threaddump` ([3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)) | `connection-timeout` HikariCP terlalu besar | `DB_CONNECT_TIMEOUT_MS=3000` (default di project ini). Dev: alert `BookServiceHighLatencyP95` / `BookServiceDbPoolExhausted` ([sinyal → tindakan](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)). |
| `db` restart terus setelah upgrade image PostgreSQL (mis. 17 → 19) | `docker compose logs db` → *"in 18+, these Docker images are configured to store database data in a format which is compatible with pg_ctlcluster"* | Image 18+ menyimpan data di `/var/lib/postgresql/<versi>/docker`; volume lama di-mount ke `/var/lib/postgresql/data` | Mount volume ke `/var/lib/postgresql`. Data lama **tidak** otomatis ter-upgrade: `pg_dump`/restore atau `pg_upgrade`; lokal cukup `docker compose down -v` |
| `db` gagal start: `failed to bind host port 127.0.0.1:5432/tcp: address already in use` | `ss -ltnp \| grep 5432` di server | Server sudah punya PostgreSQL sendiri di port 5432 | Pakai PostgreSQL host: `COMPOSE_PROFILES=` + `DB_URL=...host.docker.internal...` ([panduan](deploy-dev-server.md), [langkah 2–3](deploy-dev-server.md#2-izinkan-koneksi-dari-container-docker)); atau ubah `DB_HOST_PORT` |
| Route baru di gateway (mis. `/swagger-ui`, `/actuator/...`) tetap 404 setelah ubah file di `gateway/` | `docker compose exec gateway grep <path> /etc/nginx/conf.d/default.conf`, `docker compose exec gateway printenv GATEWAY_ACTUATOR` | File di-mount, tapi template belum di-render ulang / nginx belum reload; atau `GATEWAY_ACTUATOR` bukan `full` | `docker compose exec gateway /docker-entrypoint.d/20-envsubst-on-templates.sh && docker compose exec gateway nginx -t && docker compose exec gateway nginx -s reload` (otomatis di `deploy.sh`); route yang diekspos: [README → API documentation](../README.md#api-documentation-swagger-ui) |
| Deploy lama / `docker compose pull` timeout (`pull gagal (exit 124, timeout)`) | Log job deploy, `ps -eo etimes,args \| grep 'compose pull'` di server | Koneksi server ke registry lambat; image berubah besar tiap commit (fat jar) | Pull dari registry tercepat (`DEPLOY_REGISTRY`), layered jar, timeout + retry → [kasus 4](#4-kasus-pull-image-lambat-saat-deploy-dev-server) |
| Deploy gagal di *Copy compose & config ke server*: `Host key verification failed` | Log job *Deploy (SSH)*: hanya `Host key verification failed.` (secret kosong / format salah) atau diawali `REMOTE HOST IDENTIFICATION HAS CHANGED` (key berbeda) | Secret `DEPLOY_KNOWN_HOSTS` kosong / salah / entri untuk port lain (`[<host>]:<port-lain>`); host key server berganti (reinstall) | Scan + **verifikasi fingerprint** lalu `gh secret set DEPLOY_KNOWN_HOSTS` → [bagian 6](#6-deploy-gagal-host-key-verification-failed-deploy_known_hosts) |
| Target Prometheus `book-service` **down** (dev server) | `curl -s 127.0.0.1:9090/api/v1/targets` (kolom `lastError`) | Container `api` mati, endpoint `prometheus` tidak diekspos, port bukan 8081 | [observability langkah 1.4 — Verifikasi](observability-dev-server.md#14-verifikasi) |
| Grafana dev tidak bisa dibuka / login gagal | *(laptop)* terminal tunnel masih jalan? `curl -s localhost:13000/api/health` (`database: ok`); di server `systemctl is-active grafana-server`, `ss -ltn \| grep 3000` | Tunnel belum dibuka / port lokal bentrok (pakai `13000`/`19090`); `ssh: hostname contains invalid characters` = perintah multi-baris rusak saat disalin → pakai versi **satu baris**; password admin belum di-reset dengan `--config` | [Akses via SSH tunnel](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel), [reset password admin](observability-dev-server.md#24-start--set-password-admin), [verifikasi](observability-dev-server.md#25-verifikasi) |
| Log dev tidak muncul di Loki (Grafana *Explore*) | `systemctl is-active loki alloy`, `curl -s 127.0.0.1:3100/ready`, `journalctl -u alloy -n 50`, `curl -s 127.0.0.1:12345/metrics \| grep loki_write_dropped` | Alloy tidak bisa baca Docker socket (user `alloy` belum di grup `docker` / belum restart), Loki belum *ready*, label filter salah (container bukan project `sesi12`) | `sudo usermod -aG docker alloy && sudo systemctl restart alloy`; cek target Alloy di http://127.0.0.1:12345 (via tunnel); [observability langkah 6.3](observability-dev-server.md#63-verifikasi). Log sebelum Alloy start memang tidak ada di Loki |
| Trace tidak muncul di Tempo (dev) | `docker exec sesi12-api-1 printenv OTLP_TRACING_ENABLED OTLP_TRACING_ENDPOINT`, `ss -ltn \| grep 4318`, `curl -s 127.0.0.1:12345/metrics \| grep otelcol_exporter_send_failed_spans`, log `api` berisi `Failed to export spans` | Variable belum di-set / belum redeploy; Alloy start sebelum `docker0` ada (receiver gagal bind `172.17.0.1:4318`); Tempo belum *ready*; span baru belum terindeks (± 1 menit) | Set variable ([observability 7.2](observability-dev-server.md#72-aplikasi-aktifkan-export-span-variable-environment-development)) lalu redeploy; drop-in `After=docker.service` + `sudo systemctl restart alloy`; buka trace per `traceId` dulu ([7.3](observability-dev-server.md#73-verifikasi)) |
| Grafana dev: klik `traceId` / `correlationId` / *Logs for this span* membuka query **kosong** (`traceId=""`), padahal health datasource OK | Baca nilai tersimpan read-only (tanpa password): perintah `python3` di [observability 7.4](observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana); dengan password: `curl -s -u admin:<pw> 127.0.0.1:3000/api/datasources/uid/tempo \| jq .jsonData.tracesToLogsV2.query` | Provisioning Grafana mengganti `${__value.raw}` / `${__trace.traceId}` di file datasource dengan environment variable (tidak ada → kosong) | File repo sudah memakai escape `$${...}` (diterapkan di dev 12/12/2026); salin ulang `loki-dev-server.yml` & `tempo-dev-server.yml` ke `/etc/grafana/provisioning/datasources/` + `sudo systemctl restart grafana-server` ([7.4](observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana)) |
| Port observability terbuka ke internet (`9100`, `3100`, `9096`, `3200`, `4317`, `9095`) | *(laptop)* `curl -m 5 http://<DEV_HOST>:<port>/` harus gagal; di server `ss -ltn` | Default paket: node-exporter, Loki & Tempo listen `0.0.0.0` | [observability 1.5 (node-exporter)](observability-dev-server.md#15-node-exporter-listen-hanya-di-localhost) & [6.2 (Loki)](observability-dev-server.md#62-konfigurasi-dari-repo) & [7.1 (Tempo)](observability-dev-server.md#71-install--konfigurasi) |
| Actuator dev 404 lewat `:8080` (mis. `/actuator/env`) | `curl -s <DEV_HOST>:8080/actuator \| jq '._links \| keys'`, `docker compose exec gateway printenv GATEWAY_ACTUATOR` | `GATEWAY_ACTUATOR` bukan `full` → hanya `/actuator/health`; endpoint tidak ada di `ACTUATOR_EXPOSURE_INCLUDE`/ada di `EXCLUDE`; `heapdump` **memang** dikecualikan | Set variable environment `development` ([deploy-dev langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)) lalu redeploy (*Run workflow*); daftar endpoint di [observability 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev) |
| Grafana stack lokal (Compose): datasource Loki/Tempo tidak ada, log/trace kosong, `Failed to export spans` | `docker compose ps loki tempo alloy grafana`, `curl -s localhost:12345/-/ready` | Grafana lama belum restart, `OTLP_TRACING_ENABLED` belum di `.env`, profile `observability` tidak jalan | [Bagian 5](#5-grafana-stack-lokal-docker-compose) |
| Gateway tidak start: `open() "/etc/nginx/actuator/<x>.conf" failed` | `docker compose logs gateway` | Nilai `GATEWAY_ACTUATOR` salah ketik | Pakai `none`, `health`, atau `full` (variable environment); deploy otomatis rollback |
| Port tidak bisa diakses | `docker compose ps`, `lsof -iTCP:8080 -sTCP:LISTEN` | Mapping port salah / bentrok | Ubah `*_HOST_PORT` di `.env` ([tabel port di README → Menjalankan](../README.md#menjalankan)), cek firewall |
| Flyway gagal saat start | `docker compose logs api \| grep -i flyway` | Checksum migration berubah, versi duplikat, SQL salah | **Jangan edit migration yang sudah jalan**; buat `V<n+1>_...` ([konvensi nama](../README.md#flyway-migration)); dev: `flyway repair` |
| Hibernate `Schema-validation: missing column` | log startup | Entity berubah tanpa migration | Tambah migration baru (lihat [konvensi di README](../README.md#flyway-migration)) |
| Pipeline gagal di test | Log job CI, artifact `surefire-reports` | Test butuh Docker (Testcontainers) | Pakai runner dengan Docker (`ubuntu-latest`), perbaiki test ([README → CI/CD](../README.md#cicd-github-actions)) |
| Pipeline gagal di scan | Laporan Trivy di log job | CVE HIGH/CRITICAL di dependency/base image | Upgrade versi (lihat [contoh tafsir finding](evidence/trivy-scan.md)) atau catat risiko di `.trivyignore`; gate scan di pipeline: [README → CI/CD](../README.md#cicd-github-actions) |
| Trivy fs `429 Too Many Requests` | Log job | Maven Central rate limit | Jalankan setelah `mvn verify` dan mount `~/.m2` (sudah di pipeline, [README → CI/CD](../README.md#cicd-github-actions)) |

## 2. Perintah diagnosa container

```shell
docker compose ps                               # status + (healthy/unhealthy)
docker compose logs -f api                      # log JSON (ECS)
docker compose logs gateway api | grep <correlationId>   # telusuri 1 request
docker inspect --format '{{json .State.Health}}' sesi12-api-1 | jq   # riwayat healthcheck
docker stats --no-stream                        # pemakaian CPU/memori vs limit
```

Format log JSON (ECS) & cara menelusuri satu request lewat `X-Correlation-Id`: [README → Observability](../README.md#observability).

Di dev server, lihat juga **tren** sebelum & selama insiden (latency, error rate, heap, pool HikariCP) di dashboard
Grafana *Book Service - Sesi 12* → [akses via SSH tunnel](#akses-grafana-dev-server).

Dev server: kondisi aplikasi **saat ini** langsung dari laptop lewat actuator (tanpa SSH, [observability 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)):

```shell
H=http://<DEV_HOST>:8080
curl -s $H/actuator/health | jq                                     # komponen mana yang DOWN + detail DB
curl -s $H/actuator/info | jq '.app.version, .git.commit.idAbbrev'  # versi & commit yang sedang jalan
curl -s $H/actuator/metrics/http.server.requests | jq '.measurements'    # total request, waktu total & max
```

Dev server: log juga tersimpan di **Loki** (15 hari, tetap ada setelah container dibuat ulang saat deploy) → Grafana
*Explore* → **Loki**, mis. `{env="dev", level=~"ERROR|WARN"}` atau `{env="dev"} | correlationId="<id>"`
([observability langkah 6.4](observability-dev-server.md#64-query-logql-berguna)). `docker compose logs` hanya berisi log container yang sedang jalan.

Lokal dengan Grafana stack Compose: log & trace yang sama ada di Loki/Tempo lokal (label `env="local"`) → Grafana
http://localhost:3000 → *Explore* → **Loki** `{env="local", level=~"ERROR|WARN"}`; tidak muncul → [bagian 5](#5-grafana-stack-lokal-docker-compose).

Filter log JSON dengan `jq`:

```shell
docker compose logs --no-log-prefix api | jq -c 'select(.log.level=="ERROR" or .log.level=="WARN") | {t:."@timestamp", lvl:.log.level, cid:.correlationId, msg:.message}'
```

## 3. Diagnosa JVM (slide "Debug & Diagnosa")

Image runtime hanya berisi **JRE** (tanpa `jcmd`). Jalankan container JDK sementara yang
berbagi PID namespace dengan container aplikasi, dengan user yang sama (`app` = uid 100):

```shell
JCMD="docker run --rm --pid=container:sesi12-api-1 --user 100:101 eclipse-temurin:25-jdk-alpine jcmd 1"
$JCMD Thread.print      # thread dump (ambil beberapa kali dengan jeda)
$JCMD GC.heap_info      # kondisi heap & GC
$JCMD VM.flags          # cek MaxRAMPercentage / MaxHeapSize / UseG1GC efektif
```

Flag JVM image (`MaxRAMPercentage`, `UseG1GC`) dijelaskan di [README → Docker image](../README.md#docker-image).
GC yang aktif juga terlihat tanpa `jcmd` di `jvm.garbageCollectors` pada
[`/actuator/info`](../README.md#actuator-info-actuatorinfo-port-8081-localhost).

Di **dev server** sebagian besar diagnosa bisa tanpa `jcmd` & tanpa SSH, lewat actuator lengkap di gateway
([observability 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)) — kolom *Dev (actuator)* di bawah, dengan `H=http://<DEV_HOST>:8080`.

| Masalah | Cara | Dev (actuator) |
|---|---|---|
| Bean / auto-config tidak aktif | jalankan dengan `--debug` → *conditions report* (`./mvnw spring-boot:run -Dspring-boot.run.arguments=--debug`) | `curl -s $H/actuator/conditions`, `$H/actuator/beans`, konfigurasi efektif `$H/actuator/configprops` (rahasia `******`) |
| Aplikasi hang / deadlock | `$JCMD Thread.print` beberapa kali, cari thread `BLOCKED` yang sama; Dev: lihat dulu panel *Latency p50 / p95 / p99* & *HTTP request rate per status* di Grafana ([akses](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)). | `curl -s -H 'Accept: text/plain' $H/actuator/threaddump > td-$(date +%s).txt` beberapa kali dengan jeda |
| Memori naik / GC | `$JCMD GC.heap_info`, metrics `jvm_memory_used_bytes` di Grafana (dev: [akses via SSH tunnel](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)) | `curl -s "$H/actuator/metrics/jvm.memory.used?tag=area:heap" \| jq`, `$H/actuator/metrics/jvm.gc.pause` |
| Koneksi DB bocor | set `DB_LEAK_DETECTION_MS=20000` → HikariCP me-log stack trace koneksi yang tidak dikembalikan; Dev: panel *HikariCP connections* (aktif/pending) di Grafana, alert `BookServiceDbPoolExhausted` ([akses](observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)). | `$H/actuator/metrics/hikaricp.connections.active` & `.pending` |
| Butuh log `DEBUG` sementara | ubah `logging.level` lalu redeploy | `curl -X POST -H 'Content-Type: application/json' -d '{"configuredLevel":"DEBUG"}' $H/actuator/loggers/id.autochem`; reset dengan body `{}` (hilang juga saat restart/redeploy) |
| Remote debug | **Jangan** di production terbuka. Lokal: `JAVA_TOOL_OPTIONS="-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005"` dan expose `127.0.0.1:5005` saja; atau jalankan dari IDE ([README → Menjalankan](../README.md#menjalankan), *Tanpa Docker untuk aplikasi*) | — |

> Default (production): actuator hanya `health`, `info`, `prometheus` di `127.0.0.1:8081`, dan gateway hanya membuka
> `GET /actuator/health` tanpa detail. Dev server membuka semuanya (`ACTUATOR_EXPOSURE_INCLUDE=*`, `GATEWAY_ACTUATOR=full`)
> **kecuali `heapdump`** — berisi isi memori JVM termasuk password DB; untuk analisis heap pakai `$JCMD GC.heap_info`
> atau `jcmd GC.heap_dump` di server (file tidak keluar dari server). Lihat [README → Observability](../README.md#observability).

## 4. Kasus: pull image lambat saat deploy (dev server)

### Gejala

* Job **Deploy (SSH)** berjalan lama di langkah *Deploy image N*; versi lama tetap jalan (tidak ada downtime).
* Run #18: `docker compose pull` menggantung > 5 menit tanpa progres (sebelum ada timeout) → run dibatalkan manual.
* Run #24/#25 (setelah ada timeout + retry):

  ```
  >> docker compose pull api (percobaan 1/3, timeout 300s)
  >> pull gagal (exit 124, timeout)
  >> docker compose pull api (percobaan 2/3, timeout 300s)
  >> pull gagal (exit 124, timeout)
  >> docker compose pull api (percobaan 3/3, timeout 300s)
  >> Deploy sukses: ghcr.io/hendisantika/belajar-sesi12:24 healthy
  ```

  Pull #24 butuh **10 m 24 d**, #25 **7 m 13 d**. Bila ketiga percobaan gagal, deploy batal dan versi lama tetap jalan.

### Diagnosa

1. **Di mana prosesnya tertahan** (di server, read-only):

   ```bash
   cd /opt/book-service
   docker compose ps -a --format '{{.Service}}\t{{.Image}}\t{{.Status}}'   # versi lama masih healthy?
   ps -eo etimes,args | grep -E 'compose (pull|up)|deploy.sh' | grep -v grep   # etimes = detik berjalan
   ```

   `docker compose pull` dengan `etimes` mendekati 300 → pull lambat, bukan aplikasi gagal start.

2. **Berapa besar yang diunduh ulang tiap deploy** (laptop): bandingkan digest layer dua tag berurutan.

   ```bash
   IMG=ghcr.io/hendisantika/belajar-sesi12
   for t in 23 24; do
     d=$(docker buildx imagetools inspect --raw $IMG:$t | python3 -c 'import json,sys
   print([m["digest"] for m in json.load(sys.stdin)["manifests"] if m["platform"]["architecture"]=="amd64"][0])')
     docker buildx imagetools inspect --raw "$IMG@$d" > /tmp/layers-$t.json
   done
   python3 -c 'import json
   a,b=[[(l["digest"],l["size"]) for l in json.load(open(f"/tmp/layers-{t}.json"))["layers"]] for t in (23,24)]
   old={d for d,_ in a}
   print(f"diunduh ulang: {sum(s for d,s in b if d not in old)/1e6:.1f} MB dari {sum(s for _,s in b)/1e6:.1f} MB")'
   ```

   Hasil saat itu: **62 MB** dari 140 MB diunduh ulang tiap deploy, termasuk layer `app.jar` 58 MB (semua dependency
   di satu layer, berubah setiap ada perubahan kode).

3. **Seberapa cepat registry dari server**: unduh satu layer yang sama ke `/dev/null` dari GHCR & Docker Hub
   (perintah lengkap di [`deploy-dev-server.md` langkah 5 → Ukur ulang kecepatan registry](deploy-dev-server.md#ukur-ulang-kecepatan-registry)).

   | Registry | Kecepatan dari dev server |
   |---|---|
   | GHCR | ~20 KB/s (4,9 MB dalam 240 d → 62 MB ≈ 50 menit) |
   | Docker Hub | ~50 MB/s (62 MB dalam 1,2 d) |

### Akar masalah

1. Jalur jaringan dev server (idcloudhost) → **GHCR sangat lambat**; Docker Hub tidak.
2. Image **fat jar**: setiap commit mengubah layer 58 MB, jadi setiap deploy mengunduh ulang ~62 MB.
3. `docker pull` tidak punya timeout bawaan → tanpa batas, deploy bisa menggantung (run #18).

### Perbaikan

| Masalah | Perbaikan | Lokasi |
|---|---|---|
| Pull menggantung | `timeout --kill-after=10 $PULL_TIMEOUT docker compose pull` + retry; atur via variable `DEPLOY_PULL_TIMEOUT` (default 300) & `DEPLOY_PULL_RETRIES` (default 3); job `timeout-minutes: 30` | `deploy/deploy.sh`, `.github/workflows/ci-cd.yml` |
| GHCR lambat dari server | Variable environment `DEPLOY_REGISTRY=dockerhub` (fallback otomatis ke GHCR bila push Docker Hub dilewati) — [cara aktifkan & verifikasi](deploy-dev-server.md#5-registry-image-docker-hub-deploy_registrydockerhub) | `ci-cd.yml` job `deploy` |
| 62 MB per deploy | **Layered jar** (`-Djarmode=tools extract --layers --launcher`): layer dependency stabil, yang berubah hanya `application` (~184 kB) + `apk upgrade` (~4 MB) | `Dockerfile` |
| Deploy tidak perlu untuk docs | `paths-ignore: [docs/**, **.md]` | `ci-cd.yml` |

### Hasil

Ringkasan yang sama ada di [README → Perbandingan pull image di dev server](../README.md#perbandingan-pull-image-di-dev-server).

| Run | Registry | Image | Durasi pull |
|---|---|---|---|
| #24 | GHCR | fat jar | 10 m 24 d (timeout 2×) |
| #25 | GHCR | fat jar | 7 m 13 d (timeout 1×) |
| #26 | Docker Hub | layered (pertama) | 19 d |
| #27 | Docker Hub | layered | 20 d (layer dependency & JRE *Already exists*) |

### Bila terjadi lagi

* Cek ulang kecepatan registry dari server (langkah 3); pindah `DEPLOY_REGISTRY` ke registry yang lebih cepat
  ([cara ganti & kembali ke GHCR](deploy-dev-server.md#fallback--kembali-ke-ghcr)).
* Pastikan layer dependency masih dipakai ulang: log deploy harus menunjukkan banyak `Already exists`.
  Bila semua layer diunduh ulang padahal `pom.xml` tidak berubah, cek apakah layered jar masih dipakai di `Dockerfile`.
* Perubahan `pom.xml` (dependency baru/upgrade) memang mengunduh ulang layer dependency sekali; deploy berikutnya cepat lagi.
* Setelah deploy, pastikan versi yang jalan = run terbaru: `curl -s http://<DEV_HOST>:8080/actuator/info | jq .app.version`
  (dev server, [observability 3.1](observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)).
* Jangan menjalankan `docker compose pull`/`up` manual di server tanpa konfigurasi dari pipeline (secret tidak ada di server,
  lihat catatan [deploy-dev langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)); redeploy lewat *Run workflow* ([langkah 6](deploy-dev-server.md#6-deploy)).

## 5. Grafana stack lokal (Docker Compose)

Untuk stack Prometheus, Grafana, Loki, Tempo & Alloy yang jalan lewat profile Compose `observability` di laptop
(instalasi: [`observability-docker-compose.md`](observability-docker-compose.md)). Dev server (native) punya baris sendiri di [tabel diagnosa cepat](#1-tabel-diagnosa-cepat).

Perintah diagnosa:

```shell
docker compose ps loki tempo alloy grafana                       # semua Up
curl -s localhost:3100/ready; echo                               # ready (± 30 dtk setelah start: "Ingester not ready")
curl -s localhost:3200/ready; echo                               # ready
curl -s localhost:12345/-/ready; echo                            # Alloy is ready.
curl -s localhost:12345/api/v0/web/components | jq -r '.[] | "\(.localID) \(.health.state)"'   # semua komponen healthy
curl -s localhost:3100/loki/api/v1/label/service/values; echo    # ["api","gateway"]
curl -s localhost:12345/metrics | grep -E '^loki_write_(sent|dropped)_entries_total|^otelcol_(receiver_accepted|exporter_sent|exporter_send_failed)_spans'
docker compose exec api printenv OTLP_TRACING_ENABLED OTLP_TRACING_ENDPOINT   # true  http://alloy:4318/v1/traces
docker compose logs --since 10m alloy | grep -E 'level=(error|warn)'
```

| Gejala | Cek | Penyebab | Perbaikan |
|---|---|---|---|
| Datasource **Loki/Tempo tidak ada** di Grafana | Grafana → *Connections → Data sources* | Container Grafana sudah jalan sebelum datasource baru ditambahkan (tidak dibuat ulang) | `docker compose restart grafana` |
| Datasource Loki/Tempo ada tapi **error** | `curl -s -u admin:<pw> localhost:3000/api/datasources/uid/loki/health` | Service `loki`/`tempo` belum jalan / belum *ready* | `docker compose up -d loki tempo`, tunggu `/ready` |
| **Log tidak muncul** di Loki | `label/service/values` kosong; komponen `loki.source.docker.sesi12` tidak *healthy* | `COMPOSE_PROJECT_NAME` bukan `sesi12` (filter Alloy); Alloy tidak bisa baca `/var/run/docker.sock`; Loki belum *ready* | Set `COMPOSE_PROJECT_NAME=sesi12` di `.env` lalu `docker compose up -d`; cek mount socket & `docker compose logs alloy` |
| Log ada, tapi **db/prometheus/grafana ikut masuk** | `label/service/values` | Filter `keep` (`api\|gateway`) di config Alloy diubah | Kembalikan [`config-compose.alloy`](../observability/alloy/config-compose.alloy) lalu `docker compose restart alloy` |
| **Trace tidak muncul** di Tempo | `printenv OTLP_TRACING_ENABLED` = `false`; `otelcol_receiver_accepted_spans_total` 0 | Variable tracing belum ada di `.env` (default: tidak export) | Tambah `TRACING_SAMPLING=1.0`, `OTLP_TRACING_ENABLED=true`, `OTLP_TRACING_ENDPOINT=http://alloy:4318/v1/traces` → `docker compose up -d api` |
| Span diterima Alloy tapi tidak sampai Tempo | `otelcol_exporter_send_failed_spans_total` > 0 | Tempo mati / belum *ready* | `docker compose up -d tempo`; `docker compose logs tempo` |
| Klik `traceId` / `correlationId` / *Logs for this span* membuka query **kosong** (`traceId=""`) | `curl -s -u admin:<pw> localhost:3000/api/datasources/uid/tempo \| jq .jsonData.tracesToLogsV2.query` | File datasource memakai `${__...}` tanpa escape → diganti environment variable (kosong) oleh provisioning | Tulis `$${__trace.traceId}` / `$${__value.raw}` di file provisioning (sudah di repo), lalu `docker compose restart grafana`. Dev server: [observability-dev 7.4](observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana) |
| Trace ada saat dibuka per ID, tapi **tidak ketemu di Search/TraceQL** | buka `localhost:3200/api/v2/traces/<traceId>` | Span baru belum terindeks | Tunggu ± 30–60 detik |
| Log `api` penuh **`Failed to export spans`** | `docker compose ps alloy` | `OTLP_TRACING_ENABLED=true` tapi profile `observability` tidak jalan (Alloy tidak ada) | Jalankan profile `observability` atau set `OTLP_TRACING_ENABLED=false` |
| **Port sudah dipakai** saat `up` | `lsof -nP -iTCP:<port> -sTCP:LISTEN` | Port `3000`/`3100`/`3200`/`9090`/`12345` dipakai proses lain | Ubah `*_HOST_PORT` di `.env` ([panduan langkah 6](observability-docker-compose.md#6-port--konfigurasi)) |
| Disk laptop penuh | `docker system df -v \| grep -E 'sesi12_(loki\|tempo\|alloy)-data'` | Data log/trace menumpuk (retensi 3 hari) | `docker compose stop loki tempo alloy` lalu `docker volume rm sesi12_loki-data sesi12_tempo-data sesi12_alloy-data` |

Smoke test CI tidak menjalankan profile `observability`; CI mematikan export span (`OTLP_TRACING_ENABLED=false`), jadi
gejala di atas tidak memengaruhi pipeline. Masalah umum ringkas juga ada di [panduan langkah 8](observability-docker-compose.md#8-masalah-umum).

## 6. Deploy gagal: `Host key verification failed` (`DEPLOY_KNOWN_HOSTS`)

Job *Deploy (SSH)* menulis repo secret `DEPLOY_KNOWN_HOSTS` ke `~/.ssh/known_hosts` runner dan menjalankan `ssh`/`scp`
dengan `BatchMode yes` → tidak ada prompt *"Are you sure you want to continue connecting"*; host key yang tidak dikenal
atau berbeda langsung ditolak. Isi secret = public host key server dalam format baris `known_hosts`
(port non-22 → `[<host>]:<port> ssh-ed25519 AAAA...`). Panduan lengkap: [deploy-dev langkah 4.1](deploy-dev-server.md#41-koneksi-ssh-deploy_known_hosts).

### Bedakan dari error SSH lain

| Pesan di log job | Artinya | Yang diperbaiki |
|---|---|---|
| hanya `Host key verification failed.` (tanpa peringatan lain) | secret kosong, atau entri ditulis untuk port lain (`[<host>]:<port-lain>` ≠ `DEPLOY_PORT`). Entri **tanpa** port (`<host>` saja) tetap diterima ([evidence](evidence/deploy-known-hosts-evidence.md#4-simulasi-runner-ssh--o-batchmodeyes-dengan-berbagai-isi-known_hosts)) | `DEPLOY_KNOWN_HOSTS` (bagian ini) |
| `WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED!` + `Host key verification failed` | host key server **berbeda** dari isi secret | verifikasi dulu (reinstall / regenerate key / MITM?), lalu perbarui secret |
| `Permission denied (publickey)` | host key **sudah cocok**; private key ditolak | `DEPLOY_SSH_KEY` / `authorized_keys` user `DEPLOY_USER` |
| `Connection timed out` / `Connection refused` | belum sampai tahap host key | `DEPLOY_HOST`, `DEPLOY_PORT`, firewall / `sshd` |

### Diagnosa (dari laptop)

```bash
REPO=hendisantika/belajar-sesi12
HOST=<ip-dev-server>                                  # DEPLOY_HOST secret → tidak bisa dibaca balik
PORT=$(gh variable get DEPLOY_PORT --repo $REPO)

gh secret list --repo $REPO | grep DEPLOY_KNOWN_HOSTS  # ada? kapan terakhir diubah (isi tidak bisa dibaca)
ssh-keyscan -p "$PORT" "$HOST" 2>/dev/null | ssh-keygen -lf -   # fingerprint yang dikirim server sekarang
ssh-keygen -F "[$HOST]:$PORT" -l                      # fingerprint di known_hosts laptop (bila pernah konek)
```

Fingerprint `SHA256:...` dari jaringan harus sama dengan yang dibaca **di server** lewat sesi tepercaya
(`sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`). Sama → secret yang salah; berbeda tanpa alasan → berhenti, cek ke admin server.

### Perbaikan

```bash
ssh-keyscan -p "$PORT" "$HOST" 2>/dev/null | gh secret set DEPLOY_KNOWN_HOSTS --repo $REPO   # di-pipe, tidak ditulis ke disk
```

Lalu *Actions → CI/CD → Re-run failed jobs* (atau *Run workflow*). Secret ini **repo secret**, bukan environment
`development`. Jangan membuat salinan dengan `--env development`: secret environment **menimpa** secret repo bernama sama,
sehingga ada dua sumber dan memperbarui yang repo tidak berefek.

### Pencegahan

* Setelah reinstall server / regenerate host key (`ssh-keygen -A`), perbarui secret **sebelum** deploy berikutnya.
* Jangan mengakali dengan `StrictHostKeyChecking no` di workflow — itu menghapus perlindungan MITM.
