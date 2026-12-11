# Runbook Troubleshooting — Container Unhealthy & Pipeline Gagal

Prinsip: **mulai dari log, metrics, dan health sebelum menebak.**

## 1. Tabel diagnosa cepat

| Gejala | Cek dengan | Penyebab umum | Perbaikan |
|---|---|---|---|
| Container restart terus | `docker compose ps`, `docker logs <c>`, `docker inspect -f '{{.State.OOMKilled}} {{.State.ExitCode}}' <c>` | OOMKilled (exit 137), env var hilang | Naikkan `deploy.resources.limits.memory` / atur `-XX:MaxRAMPercentage`, lengkapi `.env` |
| Health `DOWN` | `curl localhost:8081/actuator/health` | DB belum siap / mati, kredensial salah | `depends_on: condition: service_healthy`, cek `DB_*` di `.env` — lihat [evidence](evidence/troubleshooting-db-down.md) |
| Health menggantung / gateway `504` | `curl -w '%{time_total}'`, log `HikariPool ... request timed out` | `connection-timeout` HikariCP terlalu besar | `DB_CONNECT_TIMEOUT_MS=3000` (default di project ini) |
| `db` restart terus setelah upgrade image PostgreSQL (mis. 17 → 19) | `docker compose logs db` → *"in 18+, these Docker images are configured to store database data in a format which is compatible with pg_ctlcluster"* | Image 18+ menyimpan data di `/var/lib/postgresql/<versi>/docker`; volume lama di-mount ke `/var/lib/postgresql/data` | Mount volume ke `/var/lib/postgresql`. Data lama **tidak** otomatis ter-upgrade: `pg_dump`/restore atau `pg_upgrade`; lokal cukup `docker compose down -v` |
| `db` gagal start: `failed to bind host port 127.0.0.1:5432/tcp: address already in use` | `ss -ltnp \| grep 5432` di server | Server sudah punya PostgreSQL sendiri di port 5432 | Pakai PostgreSQL host: `COMPOSE_PROFILES=` + `DB_URL=...host.docker.internal...` ([panduan](deploy-dev-server.md)); atau ubah `DB_HOST_PORT` |
| Route baru di gateway (mis. `/swagger-ui`) tetap 404 setelah ubah `gateway/nginx.conf` | `docker compose exec gateway grep <path> /etc/nginx/conf.d/default.conf` | File di-mount, tapi nginx belum reload (container tidak dibuat ulang) | `docker compose exec gateway nginx -t && docker compose exec gateway nginx -s reload` (otomatis di `deploy.sh`) |
| Port tidak bisa diakses | `docker compose ps`, `lsof -iTCP:8080 -sTCP:LISTEN` | Mapping port salah / bentrok | Ubah `*_HOST_PORT` di `.env`, cek firewall |
| Flyway gagal saat start | `docker compose logs api \| grep -i flyway` | Checksum migration berubah, versi duplikat, SQL salah | **Jangan edit migration yang sudah jalan**; buat `V<n+1>_...`; dev: `flyway repair` |
| Hibernate `Schema-validation: missing column` | log startup | Entity berubah tanpa migration | Tambah migration baru (lihat konvensi di README) |
| Pipeline gagal di test | Log job CI, artifact `surefire-reports` | Test butuh Docker (Testcontainers) | Pakai runner dengan Docker (`ubuntu-latest`), perbaiki test |
| Pipeline gagal di scan | Laporan Trivy di log job | CVE HIGH/CRITICAL di dependency/base image | Upgrade versi (lihat [contoh tafsir finding](evidence/trivy-scan.md)) atau catat risiko di `.trivyignore` |
| Trivy fs `429 Too Many Requests` | Log job | Maven Central rate limit | Jalankan setelah `mvn verify` dan mount `~/.m2` (sudah di pipeline) |

## 2. Perintah diagnosa container

```shell
docker compose ps                               # status + (healthy/unhealthy)
docker compose logs -f api                      # log JSON (ECS)
docker compose logs gateway api | grep <correlationId>   # telusuri 1 request
docker inspect --format '{{json .State.Health}}' sesi12-api-1 | jq   # riwayat healthcheck
docker stats --no-stream                        # pemakaian CPU/memori vs limit
```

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

| Masalah | Cara |
|---|---|
| Bean / auto-config tidak aktif | jalankan dengan `--debug` → *conditions report* (`./mvnw spring-boot:run -Dspring-boot.run.arguments=--debug`) |
| Aplikasi hang / deadlock | `$JCMD Thread.print` beberapa kali, cari thread `BLOCKED` yang sama |
| Memori naik / GC | `$JCMD GC.heap_info`, metrics `jvm_memory_used_bytes` di Grafana |
| Koneksi DB bocor | set `DB_LEAK_DETECTION_MS=20000` → HikariCP me-log stack trace koneksi yang tidak dikembalikan |
| Remote debug | **Jangan** di production terbuka. Lokal: `JAVA_TOOL_OPTIONS="-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=*:5005"` dan expose `127.0.0.1:5005` saja |

> Endpoint actuator `threaddump`/`heapdump`/`env` **sengaja tidak diekspos** (lihat `management.endpoints.web.exposure.include`).
