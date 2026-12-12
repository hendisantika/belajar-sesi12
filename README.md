# belajar-sesi12

[![CI/CD](https://github.com/hendisantika/belajar-sesi12/actions/workflows/ci-cd.yml/badge.svg)](https://github.com/hendisantika/belajar-sesi12/actions/workflows/ci-cd.yml)
![Java](https://img.shields.io/badge/Java-25-orange?logo=openjdk)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-brightgreen?logo=springboot)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-19-blue?logo=postgresql)
![Flyway](https://img.shields.io/badge/Flyway-12-red?logo=flyway)

**Spring Boot Training — Modul 03 · Sesi 12: Docker, CI/CD & Production Observability.**

Implementasi materi `Sesi 12 - Docker, CI-CD & Production Observability.pptx` memakai basis kode
[spring-boot-rest-api-postgresql](https://github.com/hendisantika/spring-boot-rest-api-postgresql)
(Book REST API), dengan *enhancement* **Flyway PostgreSQL**.

| Materi slide | Implementasi |
|---|---|
| Docker multi-stage, non-root, image hygiene | [`Dockerfile`](Dockerfile), [`.dockerignore`](.dockerignore) |
| Docker Compose: gateway + service + database, tanpa commit secret | [`docker-compose.yml`](docker-compose.yml), [`gateway/templates/default.conf.template`](gateway/templates/default.conf.template), [`.env.example`](.env.example) |
| CI/CD: compile, test, vulnerability scan, image build, deploy | [`.github/workflows/ci-cd.yml`](.github/workflows/ci-cd.yml), [`deploy/deploy.sh`](deploy/deploy.sh), [`docs/deploy-dev-server.md`](docs/deploy-dev-server.md) (setup dev server) |
| Actuator health/probes, Prometheus metrics, tracing, log JSON | [`application.yml`](src/main/resources/application.yml), [`application-docker.yml`](src/main/resources/application-docker.yml) |
| correlationId lintas layanan | [`CorrelationIdFilter`](src/main/java/id/autochem/sesi12/config/CorrelationIdFilter.java) + nginx `X-Correlation-Id` |
| Micrometer → Prometheus → Grafana + alert, log (Loki) & trace (Tempo) | [`observability/`](observability), [`docs/observability-docker-compose.md`](docs/observability-docker-compose.md) (Grafana stack via Docker Compose di laptop), [`docs/observability-dev-server.md`](docs/observability-dev-server.md) (install manual di dev server) |
| Troubleshooting container unhealthy & pipeline gagal | [`docs/troubleshooting.md`](docs/troubleshooting.md): [diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat), [perintah container](docs/troubleshooting.md#2-perintah-diagnosa-container), [diagnosa JVM](docs/troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa), [kasus pull image lambat](docs/troubleshooting.md#4-kasus-pull-image-lambat-saat-deploy-dev-server) |
| **Deliverable: health/log evidence** | [`docs/evidence/`](docs/evidence) |

## Arsitektur

```
             :8080                  :8081 (localhost)
  client ──► gateway (nginx) ──► api / book-service ──► db (PostgreSQL 19 (alpine 3.24))
             X-Correlation-Id      Flyway, Actuator,        volume pgdata
             access log JSON       log JSON (ECS)
                │                       ▲   │ span OTLP (alloy:4318)
                │ log stdout gateway+api│   ▼
                └──────────► alloy ─────┼───────► tempo :3200 (trace)
                  (docker.sock)  │      │
                                 └──────┼───────► loki :3100 (log)
                     prometheus ────────┘ scrape /actuator/prometheus tiap 15s
                         ▲
                     grafana :3000 (dashboard "Book Service - Sesi 12", Explore Loki & Tempo)
```

Diagram di atas = lokal (Docker Compose, profile `local-db,observability`) → [Grafana stack via Docker Compose](#grafana-stack-via-docker-compose-lokal). Di **dev server**:

```
  internet ─► :8080 gateway ─► api :8081 (127.0.0.1) ─► PostgreSQL 19 di host (host.docker.internal)
              (container, deploy via pipeline)    ▲
                                                  │ scrape 15s
              Prometheus 127.0.0.1:9090 (native) ─┘ ◄── Grafana 127.0.0.1:3000 (native) ──► Loki 127.0.0.1:3100 (native)
               └ scrape node-exporter 127.0.0.1:9100     ▲                             └──► Tempo 127.0.0.1:3200 (native)
  laptop ── ssh -L 13000 -L 19090 (tunnel) ──────────────┘                                  ▲ log & span
                                     Alloy (native) ─ log container api & gateway (docker.sock)
                                                    ─ span OTLP dari api via host.docker.internal:4318 (IP docker0)
                                     (monitoring, log & trace tidak dibuka ke publik)

  laptop ─► :8080/actuator/** ─► gateway ─► api   (dev: GATEWAY_ACTUATOR=full, semua endpoint kecuali heapdump)
```

Akses Grafana dev (tunnel port lokal `13000`, login `admin`): [Akses Grafana dev server](#akses-grafana-dev-server).
Setup: [`docs/deploy-dev-server.md`](docs/deploy-dev-server.md) (aplikasi) & [`docs/observability-dev-server.md`](docs/observability-dev-server.md) (Prometheus, Grafana, Loki, Tempo & Alloy).
Salah satu komponen tidak jalan (gateway `504`, api *unhealthy*, db, target Prometheus down)? → [runbook troubleshooting](docs/troubleshooting.md).

## Tech stack

* Java 25 (Eclipse Temurin), Spring Boot 4.2 (Web MVC, Data JPA, Data REST)
* PostgreSQL 19 (alpine 3.24) + **Flyway** (`ddl-auto: validate`)
* springdoc-openapi 3 (Swagger UI / OpenAPI 3), Spring Data JPA pagination (`PagedModel`), JPA Specification (dynamic query)
* Spring Boot Actuator, Micrometer (Prometheus registry, Tracing → OpenTelemetry + exporter OTLP)
* Testcontainers 2 (integration test)
* Docker multi-stage, Docker Compose, nginx
* Grafana stack: Prometheus, Grafana, **Loki** (log), **Tempo** (trace), **Alloy** (collector) — via Docker Compose (lokal) & native (dev server)
* GitHub Actions + Trivy (SCA & image scan), GHCR

## Flyway migration

Lokasi: [`src/main/resources/db/migration`](src/main/resources/db/migration).
Konvensi penamaan: **`Vx_DDMMYYYY_HHMM__description.sql`**

| File | Isi |
|---|---|
| `V1_11122026_0645__create_book_and_tag_table.sql` | sequence `book_seq`, tabel `book`, `tag` |
| `V2_11122026_0646__add_audit_columns_and_name_index.sql` | kolom `created_at`/`updated_at`, index `name` |
| `V3_11122026_0647__insert_sample_books.sql` | data contoh |
| `V4_11122026_1250__add_trigram_index_for_book_search.sql` | extension `pg_trgm`, index GIN trigram `name`/`description`, index `tag` (dynamic query) |

* Flyway mengubah `_` di bagian versi menjadi titik → `V1_11122026_0645` dibaca sebagai versi **`1.11122026.0645`**.
  Angka `x` di depan menentukan urutan, tanggal & jam menjadi penanda kapan migration dibuat.
* Ekstensi memakai huruf kecil **`.sql`** (suffix default Flyway).
* Migration yang **sudah dijalankan tidak boleh diedit** (checksum akan gagal divalidasi). Perubahan skema = file baru
  dengan `x` berikutnya, misal `V4_12122026_0900__add_isbn_column.sql`.
* Hibernate hanya `validate`; skema 100% dikelola Flyway.
* V4 membuat extension `pg_trgm` (trusted, cukup **owner database**, bukan superuser) → di dev server `book_db` dimiliki
  `book_app` ([deploy-dev langkah 1](docs/deploy-dev-server.md#1-database--user-khusus-aplikasi)); cek riwayat migration di server: [deploy-dev langkah 6](docs/deploy-dev-server.md#6-deploy).
* Flyway gagal saat start / `Schema-validation: missing column` → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat).

## Menjalankan

### Prasyarat

* JDK 25 (untuk build/test lokal) dan Docker (Testcontainers & Compose)

### 1. Test

```shell
./mvnw clean verify      # unit + integration test (PostgreSQL via Testcontainers)
```

Test gagal karena Docker tidak jalan / Testcontainers tidak menemukan Docker → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat) (baris *Pipeline gagal di test*).

### 2. Seluruh stack dengan Docker Compose

```shell
cp .env.example .env     # isi DB_PASS & GRAFANA_ADMIN_PASSWORD (.env TIDAK di-commit)
                         # COMPOSE_PROFILES=local-db,observability -> PostgreSQL + Grafana stack ikut jalan
docker compose up -d --build
docker compose ps        # tunggu db, api, gateway -> (healthy)
```

| Service | URL |
|---|---|
| API lewat gateway | http://localhost:8080/api/books |
| Actuator lewat gateway (default `GATEWAY_ACTUATOR=health`: status saja) | http://localhost:8080/actuator/health |
| Actuator (langsung ke service, localhost saja) | http://localhost:8081/actuator/health |
| Actuator lengkap di **dev server** (`GATEWAY_ACTUATOR=full`) | http://<dev-host>:8080/actuator ([contoh](docs/observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)) |
| Prometheus | http://localhost:9090 |
| Grafana (dashboard *Sesi 12 → Book Service*, *Explore* Loki & Tempo) | http://localhost:3000 |
| Loki API / Tempo API / UI Alloy | http://localhost:3100 · http://localhost:3200 · http://localhost:12345 |

**Grafana stack** (Prometheus, Grafana, Loki, Tempo, Alloy) ikut jalan lewat profile `observability`: log container
`api` & `gateway` → Loki, span aplikasi → Tempo, lompat log ↔ trace di Grafana. Panduan lengkap (konfigurasi `.env`
tracing, verifikasi, query, masalah umum): [`docs/observability-docker-compose.md`](docs/observability-docker-compose.md); ringkasan: [Observability → Grafana stack via Docker Compose](#grafana-stack-via-docker-compose-lokal).

Grafana stack di atas hanya untuk lokal (profile `observability`). Di dev server semuanya di-install
manual dan diakses lewat SSH tunnel → [Akses Grafana dev server](#akses-grafana-dev-server) (port lokal `13000`/`19090` agar tidak bentrok dengan `3000`/`9090` di atas).

Port bentrok (mis. PostgreSQL lokal sudah memakai 5432)? Ubah `*_HOST_PORT` di `.env`.
Container tidak *healthy* / restart terus? → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat) & [perintah diagnosa container](docs/troubleshooting.md#2-perintah-diagnosa-container).

### 3. Tanpa Docker untuk aplikasi (IDE)

```shell
docker compose up -d db
DB_PASS=<isi sesuai .env> ./mvnw spring-boot:run
```

Bean/auto-config tidak aktif, hang, atau perlu remote debug → [runbook: diagnosa JVM](docs/troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa).

## Actuator info (`/actuator/info`, port 8081 localhost)

| Key | Isi | Sumber |
|---|---|---|
| `app.version` | GitHub run number image | build-arg `VERSION` → env `APP_VERSION` |
| `app.organization.name` | nama organisasi (default `Autochem`) | env / GitHub variable `APP_ORGANIZATION` ([dev: langkah 4](docs/deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)) |
| `git.branch`, `git.commit.id`, `git.commit.idAbbrev` | commit yang di-build | build-arg CI `BRANCH`, `REVISION` → env `GIT_BRANCH`, `GIT_COMMIT` (tanpa `.git` di image) |
| `spring-boot.version` | versi Spring Boot | `SpringBootVersion` |
| `jvm.type`, `jvm.name`, `jvm.vendor`, `jvm.mode`, `jvm.garbageCollectors` | tipe JVM (HotSpot/OpenJ9/GraalVM) & GC aktif | `RuntimeInfoContributor` |
| `java`, `build` | runtime Java & info build Maven | bawaan Spring Boot |

Build lokal dengan info git: `GIT_COMMIT=$(git rev-parse HEAD) GIT_BRANCH=$(git branch --show-current) docker compose up -d --build`.

Dev server: `/actuator/info` juga bisa dibuka dari luar lewat gateway → cek versi & commit yang sedang jalan setelah deploy:

```shell
curl -s http://<dev-host>:8080/actuator/info | jq '{version: .app.version, commit: .git.commit.idAbbrev, gc: .jvm.garbageCollectors}'
# {"version":"29","commit":"f806306","gc":["G1 Young Generation","G1 Concurrent GC","G1 Old Generation"]}
```

Health/readiness `DOWN` → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat). Detail GC/heap di luar `/actuator/info`
(`jcmd GC.heap_info`, `VM.flags`) → [runbook: diagnosa JVM](docs/troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa)
(di dev server bisa lewat actuator: kolom *Dev (actuator)*).

## API documentation (Swagger UI)

| URL (lewat gateway) | Isi |
|---|---|
| http://localhost:8080/swagger-ui/index.html | Swagger UI (alias `/swagger-ui.html`) |
| http://localhost:8080/v3/api-docs | OpenAPI 3 JSON (hanya `/api/**`) |

* Dibangun dengan **springdoc-openapi 3** (`OpenApiConfig`), server URL relatif `/` agar *Try it out* bekerja di belakang gateway.
* Versi API di Swagger (dan `/actuator/info`) = **GitHub run number image** (`APP_VERSION`, ditanam saat build); build lokal = `local`.
* Matikan untuk production: `SWAGGER_ENABLED=false` (Compose `.env` / GitHub variable `SWAGGER_ENABLED`) → `/swagger-ui` & `/v3/api-docs` 404.
* Dev server: http://<dev-host>:8080/swagger-ui/index.html (cek setelah deploy: [deploy-dev langkah 6](docs/deploy-dev-server.md#6-deploy))
* Swagger UI 404 padahal `SWAGGER_ENABLED=true` (mis. setelah ubah route gateway) → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat)
  (baris *Route baru di gateway tetap 404*).

## API endpoints

| Method | Endpoint | Keterangan |
|---|---|---|
| `POST` | `/api/books` | Tambah buku |
| `GET` | `/api/books` | Daftar buku: **pagination + dynamic query** (lihat di bawah) |
| `GET` | `/api/books/{id}` | Buku by id (404 bila tidak ada) |
| `PUT` | `/api/books/{id}` | Update buku |
| `DELETE` | `/api/books/{id}` | Hapus buku |
| `DELETE` | `/api/books` | Hapus semua buku |

### Pagination & dynamic query (`GET /api/books`)

| Parameter | Arti |
|---|---|
| `name` | nama **mengandung** teks (case-insensitive), mis. `name=naru` |
| `description` | deskripsi mengandung teks (case-insensitive) |
| `tag` | punya tag persis (case-insensitive), mis. `tag=manga` |
| `createdFrom` / `createdTo` | rentang waktu dibuat, ISO-8601 (`2026-12-01T00:00:00Z`) |
| `page` | nomor halaman, mulai `0` |
| `size` | default `20`, maksimal `100` |
| `sort` | `id`, `name`, `description`, `createdAt`, `updatedAt` + `,asc`/`,desc` (lainnya 400) |

Semua filter opsional dan digabung dengan **AND** (JPA `Specification`, `BookSpecifications`).
Pencarian *contains* memakai index **GIN pg_trgm** (migration `V4_11122026_1250__add_trigram_index_for_book_search.sql`).

```shell
curl -X GET 'http://localhost:8080/api/books?name=naru&tag=manga&page=0&size=10&sort=name,asc' \
  -H 'accept: application/json'
```

Respons **Spring Data JPA pagination** (`Page` dibungkus `org.springframework.data.web.PagedModel`, `application/json`):

```json
{
  "content": [ { "id": 1, "name": "Naruto", "description": "Shinobi story", "tags": ["manga", "ninja"], "...": "..." } ],
  "page": { "size": 10, "number": 0, "totalElements": 1, "totalPages": 1 }
}
```

`PagedModel` dipakai (bukan serialisasi `PageImpl` langsung) agar struktur JSON stabil antar versi Spring Data.

```shell
curl -X POST localhost:8080/api/books -H 'Content-Type: application/json' \
  -H 'X-Correlation-Id: 7f3a91' \
  -d '{"name":"Naruto","description":"Shinobi story","tags":["manga","ninja"]}'
```

Screenshot Postman: [`docs/img`](docs/img).

## Docker image

* **Build stage** `maven:3.10.0-eclipse-temurin-25`: `pom.xml` di-copy dulu → `dependency:go-offline` (layer cache), baru source.
  Fat jar dipecah dengan `java -Djarmode=tools -jar app.jar extract --layers --launcher`.
* **Runtime stage** `eclipse-temurin:25-jre-alpine`: hanya JRE + aplikasi, `apk upgrade` (patch CVE OS), user **non-root** `app`.
* **Layered jar**: layer `dependencies` → `spring-boot-loader` → `snapshot-dependencies` → `application`
  (paling jarang → paling sering berubah). Layer dependency (~58 MB terkompresi) tetap identik selama `pom.xml`
  tidak berubah, sehingga deploy hanya mengunduh layer `application` (~184 kB) + `apk upgrade` (~4 MB).
  Entry point: `org.springframework.boot.loader.launch.JarLauncher`.
* `-XX:MaxRAMPercentage=75` → heap mengikuti limit memori container (limit 512m → heap max 384 MB).
* `-XX:+UseG1GC` → G1 GC eksplisit; tanpa flag ini JVM memilih Serial GC karena memori container < ~1.8 GB (cek `jvm.garbageCollectors` di `/actuator/info`).
* `HEALTHCHECK` ke `/actuator/health/liveness`; label OCI `version` (run number) & `revision` (commit SHA) diisi CI.
* Image runtime tanpa `jcmd`: thread dump, heap & flag JVM efektif lewat container JDK sementara → [runbook: diagnosa JVM](docs/troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa).

### Perbandingan pull image di dev server

Diukur 11/12/26 dari log job deploy (`docker compose pull api`, timeout 300 detik/percobaan, maks. 3 percobaan):

| Run | Registry | Image | Durasi pull | Keterangan |
|---|---|---|---|---|
| #24 | GHCR | fat jar | **10 m 24 d** | timeout 2×, baru berhasil di percobaan 3/3 |
| #25 | GHCR | fat jar | **7 m 13 d** | timeout 1×, berhasil di percobaan 2/3 |
| #26 | Docker Hub | layered (pertama) | **19 d** | semua layer baru diunduh sekali |
| #27 | Docker Hub | layered | **20 d** | layer dependency & JRE *Already exists*, hanya layer berubah yang diunduh |

Kecepatan unduh satu layer 62 MB yang sama dari dev server (`curl` ke `/dev/null`):

| Registry | Kecepatan | Waktu 62 MB |
|---|---|---|
| GHCR | ~20 KB/s | ~50 menit (4,9 MB dalam 240 d) |
| Docker Hub | ~50 MB/s | 1,2 d |

Data unduhan per deploy (perubahan kode saja):

| Image | Layer berubah tiap commit | Diunduh per deploy |
|---|---|---|
| Fat jar (`app.jar` 1 layer) | `app.jar` 58 MB + `apk upgrade` ~4 MB | **~62 MB** |
| Layered jar | `application` ~184 kB + `apk upgrade` ~4 MB | **~4 MB** |

Kesimpulan: penyebab utama pull lambat adalah koneksi dev server ke GHCR; dev server kini pull dari Docker Hub
(variable environment `DEPLOY_REGISTRY=dockerhub`, fallback otomatis ke GHCR bila push Docker Hub dilewati),
dan layered jar mengecilkan unduhan per deploy ±15×. Setup, verifikasi & cara ukur ulang:
[`docs/deploy-dev-server.md` langkah 5 — Registry image: Docker Hub](docs/deploy-dev-server.md#5-registry-image-docker-hub-deploy_registrydockerhub).
Gejala, langkah diagnosa & akar masalah lengkap: [runbook kasus 4 — pull image lambat](docs/troubleshooting.md#4-kasus-pull-image-lambat-saat-deploy-dev-server).

## CI/CD (GitHub Actions)

```
push/PR ─► build-test ──────────────► image ─────────────────────────────────► deploy
           mvn verify (Testcontainers)   docker build -t ghcr.io/..:<run_number>          (main + DEPLOY_ENABLED)
           Trivy fs pom.xml (SCA gate)   Trivy image HIGH/CRITICAL (gate)          SSH -> deploy.sh
                                         smoke test Compose (health + log)         rollback bila unhealthy
                                         push GHCR & Docker Hub :<run_number> & :latest (main saja)
```

* Image **hanya di-push bila semua gate lolos** (test, SCA, image scan, smoke test).
  Pipeline gagal di test / scan / Trivy `429` → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat).
* Push/PR yang **hanya mengubah dokumentasi** (`docs/**`, `*.md`) tidak menjalankan pipeline (`paths-ignore`); jalankan manual via *Run workflow* bila perlu.
* Tag image = **GitHub run number** (`github.run_number`, mis. `:12`) → urut & mudah rollback. Commit SHA tetap
  tercatat di label `org.opencontainers.image.revision` (`docker inspect`), dan run number di `org.opencontainers.image.version`.
* Registry: **GHCR** `ghcr.io/hendisantika/belajar-sesi12` (selalu) dan **Docker Hub** (opsional):
  * Variable `DOCKERHUB_USERNAME` (username bukan rahasia) — `gh variable set DOCKERHUB_USERNAME --body <username>`
  * Secret `DOCKERHUB_TOKEN` (*Docker Hub → Account settings → Personal access tokens*, scope Read & Write) — `gh secret set DOCKERHUB_TOKEN`
  * Nama repository default `<username>/belajar-sesi12`, ubah lewat variable `DOCKERHUB_REPOSITORY`.
  * Tanpa variable/secret di atas, langkah ini dilewati dengan *warning*.
* Deploy opsional — atur di *Settings → Secrets and variables → Actions*:
  * Variable `DEPLOY_ENABLED=true`, opsional `DEPLOY_DIR` (default `/opt/book-service`) dan `DEPLOY_PORT` (port SSH, default `22`)
  * Secrets `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_SSH_KEY`, `DEPLOY_KNOWN_HOSTS` (repo secret)
  * `DEPLOY_KNOWN_HOSTS` = **public host key server** dalam format baris `~/.ssh/known_hosts`. Workflow menulisnya ke
    `~/.ssh/known_hosts` runner; dengan `BatchMode yes`, `ssh`/`scp` hanya mau konek bila host key server cocok (cegah MITM).
    * Port non-22 → host ditulis `[<host>]:<port>`, mis. `[203.0.113.10]:2222 ssh-ed25519 AAAA...`; port 22 → `<host>` saja.
      Isi umumnya 3 baris (ed25519, ecdsa, rsa); satu baris yang cocok sudah cukup.
    * Isi / perbarui (mis. setelah server di-reinstall), langsung di-pipe tanpa ditulis ke disk:

      ```bash
      ssh-keyscan -p <DEPLOY_PORT> <DEPLOY_HOST> 2>/dev/null | gh secret set DEPLOY_KNOWN_HOSTS
      ```
    * **Verifikasi fingerprint dulu** — `ssh-keyscan` menerima key apa pun yang dikirim server saat itu:

      ```bash
      ssh-keyscan -p <DEPLOY_PORT> <DEPLOY_HOST> 2>/dev/null | ssh-keygen -lf -   # dari laptop / runner
      sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub                       # di server (via konsol/SSH tepercaya)
      ```
      Fingerprint `SHA256:...` harus sama. Bila server sudah ada di `~/.ssh/known_hosts` laptop: `ssh-keygen -F '[<host>]:<port>' -l`.
    * Salah / kosong → langkah *Copy compose & config ke server* gagal `Host key verification failed`; host key berubah
      tanpa alasan jelas → jangan langsung di-scan ulang, cek dulu ke admin server.
  * Job deploy memakai GitHub environment **`development`** (dev server). Untuk server produksi, buat environment `production` terpisah dengan *required reviewers*.
  * Di server cukup Docker + Compose. **Tidak ada `.env` di server** ([deploy-dev langkah 4](docs/deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)): `DB_PASS` & `GRAFANA_ADMIN_PASSWORD`
    (Secrets) serta `DB_URL`, `DB_USER`, `DB_NAME`, `COMPOSE_PROFILES` (Variables) disimpan di environment
    `development` dan dikirim lewat stdin SSH ke `deploy.sh`. Image GHCR & Docker Hub public, tidak perlu `docker login`.
  * Registry pull di server: variable `DEPLOY_REGISTRY` (`ghcr` default / `dockerhub`); `DEPLOY_PULL_TIMEOUT`, `DEPLOY_PULL_RETRIES`.
    Dev server memakai `dockerhub` → [langkah 5 di `docs/deploy-dev-server.md`](docs/deploy-dev-server.md#5-registry-image-docker-hub-deploy_registrydockerhub).
  * Dev server memakai **PostgreSQL yang terinstall di host** (bukan container `db`) → ikuti
    [`docs/deploy-dev-server.md`](docs/deploy-dev-server.md): variable `COMPOSE_PROFILES` tanpa `local-db` + `DB_URL=jdbc:postgresql://host.docker.internal:5432/book_db`.
  * Tracing: variable `OTLP_TRACING_ENABLED`, `OTLP_TRACING_ENDPOINT`, `TRACING_SAMPLING`. Environment `development` =
    `true` / `http://host.docker.internal:4318/v1/traces` / `1.0` (span ke Tempo); tanpa variable → span tidak dikirim.
  * Actuator: variable `GATEWAY_ACTUATOR`, `ACTUATOR_EXPOSURE_INCLUDE`, `ACTUATOR_EXPOSURE_EXCLUDE`. Environment `development` =
    `full` / `*` / `heapdump` (actuator lengkap); environment `production` nanti **tanpa** variable ini → hanya `GET /actuator/health`
    ([Observability](#observability), [observability-dev 3.1](docs/observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev)).
  * Deploy dev hanya menjalankan **`api` + `gateway`**. Prometheus & Grafana ada di profile `observability`
    (aktif di lokal/CI); di dev server di-install manual → [`docs/observability-dev-server.md`](docs/observability-dev-server.md) ([Prometheus](docs/observability-dev-server.md#1-prometheus), [Grafana](docs/observability-dev-server.md#2-grafana)).

**Setup dev server** ([`docs/deploy-dev-server.md`](docs/deploy-dev-server.md)):

| Langkah | Isi |
|---|---|
| [1. Database & user](docs/deploy-dev-server.md#1-database--user-khusus-aplikasi) | `book_db` milik `book_app` (cukup untuk extension `pg_trgm` di V4) |
| [2. Izinkan koneksi dari Docker](docs/deploy-dev-server.md#2-izinkan-koneksi-dari-container-docker) | `listen_addresses` + `pg_hba` untuk subnet Docker, PostgreSQL start setelah `docker.service` |
| [3. Uji dari network Docker](docs/deploy-dev-server.md#3-uji-dari-dalam-network-docker-sebelum-deploy) | `psql` dari container sebelum deploy |
| [4. Konfigurasi & secret](docs/deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server) | secret/variable environment `development`, tanpa `.env` di server |
| [5. Registry Docker Hub](docs/deploy-dev-server.md#5-registry-image-docker-hub-deploy_registrydockerhub) | `DEPLOY_REGISTRY=dockerhub`, verifikasi, fallback ke GHCR |
| [6. Deploy](docs/deploy-dev-server.md#6-deploy) | verifikasi di server + tabel gejala deploy gagal → runbook |
| [7. Monitoring](docs/deploy-dev-server.md#7-langkah-berikutnya-monitoring) | lanjut ke Prometheus & Grafana native |

## Observability

| Sinyal | Implementasi |
|---|---|
| Health | `/actuator/health`, `/actuator/health/liveness` (proses hidup), `/actuator/health/readiness` (termasuk DB) |
| Metrics | `/actuator/prometheus` — HTTP latency histogram, JVM, HikariCP, metrics bisnis `books_added_total`, `books_removed_total` |
| Tracing | Micrometer Tracing → **OpenTelemetry**, `traceId`/`spanId` otomatis di setiap log (termasuk access log), `correlationId` jadi atribut span `correlation.id`, sampling 10% (`TRACING_SAMPLING`). Export span OTLP hanya bila `OTLP_TRACING_ENABLED=true` (`OTLP_TRACING_ENDPOINT`). Dev server: sampling 1.0 → **Alloy → Tempo**, lompat log ↔ trace di Grafana → [observability-dev langkah 7](docs/observability-dev-server.md#7-tempo-tracing--korelasi-log--trace) |
| Log | Profile `docker`: JSON **ECS** (siap ELK/Loki) berisi `correlationId`, `traceId`, `spanId`; gateway nginx juga log JSON. Dev server: dikirim **Alloy → Loki**, dicari di Grafana *Explore* (label `service`, `level`; `correlationId` sebagai structured metadata) → [observability-dev langkah 6](docs/observability-dev-server.md#6-loki--alloy-log-container) |
| Alert | [`alert-rules.yml`](observability/prometheus/alert-rules.yml): service down, error rate 5xx > 5%, latency p95 > 500ms, pool HikariCP habis ([alert → tindakan](docs/observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)) |

**Akses actuator diatur per environment** (tanpa ubah kode), dua lapis:

| Variable | Lapis | Default (production) | Dev server |
|---|---|---|---|
| `ACTUATOR_EXPOSURE_INCLUDE` | endpoint yang diekspos aplikasi (port 8081) | `health,info,prometheus` | `*` |
| `ACTUATOR_EXPOSURE_EXCLUDE` | endpoint yang dikecualikan | *(kosong)* | `heapdump` |
| `GATEWAY_ACTUATOR` | yang dibuka gateway publik `:8080` | `health` | `full` |

Mode gateway ([`gateway/actuator/`](gateway/actuator)):

* `none` → tidak ada `/actuator` dari publik.
* `health` → hanya `GET /actuator/health`, diteruskan ke health group `public` (`livenessState`, `readinessState`, `db`):
  status + status per komponen **tanpa detail** (versi DB, disk, query). `DOWN` → HTTP **503** (monitor uptime eksternal).
* `full` → semua `/actuator/**` yang diekspos aplikasi (`env`, `configprops`, `loggers`, `metrics`, `threaddump`, ...).
  **Hanya untuk dev.** `heapdump` tetap dikecualikan karena berisi isi memori (termasuk password DB); nilai di
  `env`/`configprops` disamarkan (`******`) oleh Spring Boot.

```shell
curl -s localhost:8080/actuator/health
# {"components":{"db":{"status":"UP"},"livenessState":{"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}

# coba mode dev di laptop
GATEWAY_ACTUATOR=full ACTUATOR_EXPOSURE_INCLUDE='*' ACTUATOR_EXPOSURE_EXCLUDE=heapdump docker compose up -d
curl -s localhost:8080/actuator | jq '._links | keys'
```

**Dev server** (variable environment `development`: `full` / `*` / `heapdump`) — semua endpoint terbuka lewat
`http://<dev-host>:8080/actuator`, tanpa SSH tunnel:

| Endpoint | Kapan dipakai |
|---|---|
| `health` | detail per komponen (`db`, `diskSpace`, `livenessState`, `readinessState`, ...) saat alert `BookServiceDown` |
| `info` | versi (run number) & commit yang sedang jalan |
| `metrics/<nama>` | nilai saat ini (`jvm.memory.used`, `hikaricp.connections.pending`, `http.server.requests`); tren tetap di Grafana |
| `prometheus` | isi mentah yang di-scrape Prometheus |
| `loggers` | ubah log level saat runtime (`POST`), kembali ke default saat restart/redeploy |
| `threaddump` | latency tinggi / hang, pengganti `jcmd Thread.print` |
| `flyway`, `mappings`, `beans`, `conditions`, `configprops`, `env` | migration, route, bean & konfigurasi efektif (nilai rahasia `******`) |
| `heapdump` | **404** — sengaja dikecualikan (isi memori JVM, termasuk password DB) |

Contoh lengkap: [observability-dev langkah 3.1](docs/observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev); dipakai di runbook
([tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat), [diagnosa JVM](docs/troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa)).

> Tanpa autentikasi: siapa pun yang menjangkau `<dev-host>:8080` bisa membaca endpoint ini dan mengubah log level.
> Karena itu `full` **hanya untuk dev**; production memakai default (`health`).

Config gateway adalah **template** ([`gateway/templates/default.conf.template`](gateway/templates/default.conf.template)):
image nginx me-render `${GATEWAY_*}` saat container start; `deploy.sh` me-render ulang sebelum reload.

### Grafana stack via Docker Compose (lokal)

Seluruh Grafana stack bisa dijalankan di laptop bersama aplikasi lewat profile Compose `observability`
(panduan lengkap: [`docs/observability-docker-compose.md`](docs/observability-docker-compose.md)).

| Komponen | Image | Fungsi | URL |
|---|---|---|---|
| Prometheus | `prom/prometheus:v3.16.0` | metrics `/actuator/prometheus` + alert rules | http://localhost:9090 |
| Grafana | `grafana/grafana:13.3.2` | dashboard, *Explore* log & trace | http://localhost:3000 |
| Loki | `grafana/loki:3.7.11` | log (LogQL), retensi 3 hari | http://localhost:3100 |
| Tempo | `grafana/tempo:3.1.2` | trace (TraceQL), retensi 3 hari | http://localhost:3200 |
| Alloy | `grafana/alloy:v1.22.1` | log container `api`/`gateway` → Loki; span OTLP `alloy:4318` → Tempo | http://localhost:12345 |

Semua port hanya di `127.0.0.1`. Isi `.env` (dari [`.env.example`](.env.example)):

```dotenv
COMPOSE_PROFILES=local-db,observability
GRAFANA_ADMIN_PASSWORD=ganti-dengan-password-kuat
TRACING_SAMPLING=1.0
OTLP_TRACING_ENABLED=true
OTLP_TRACING_ENDPOINT=http://alloy:4318/v1/traces
```

```shell
docker compose up -d --build
docker compose restart grafana        # hanya bila Grafana sudah jalan sebelumnya (muat datasource Loki/Tempo baru)

# cek cepat: 1 request -> log di Loki & trace di Tempo
CID=cek-$(date +%s); curl -s -o /dev/null -H "X-Correlation-Id: $CID" localhost:8080/api/books; sleep 15
curl -sG localhost:3100/loki/api/v1/query_range --data-urlencode "query={env=\"local\"} | correlationId=\"$CID\"" | jq -r '.data.result[].stream.service'   # api, gateway
```

Di Grafana (http://localhost:3000, login `admin`): *Explore* → **Loki** `{service="api"}` / **Tempo**
`{ resource.service.name = "book-service" }`; dari log klik `traceId` → **Lihat trace di Tempo**, dari span →
**Logs for this span**. Label `env="local"` (dev server: `env="dev"`). Masalah umum (datasource tidak muncul, log/trace
kosong, `Failed to export spans`): [panduan langkah 8](docs/observability-docker-compose.md#8-masalah-umum).

> **Link log ↔ trace & escape `$${...}`.** Provisioning Grafana mengganti `${...}` di file datasource dengan environment
> variable, sehingga `${__value.raw}` / `${__trace.traceId}` menjadi kosong dan link di atas membuka query kosong
> (`traceId=""`) walau health datasource OK. File datasource di repo
> ([lokal](observability/grafana/provisioning/datasources), [dev server](observability/grafana/dev-server/datasources))
> karena itu menulis `$${__value.raw}` & `$${__trace.traceId}`. Grafana lama yang masih memuat versi tanpa escape →
> `docker compose restart grafana`; dev server → [observability-dev 7.4](docs/observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana).
> Bukti nilai tersimpan: [evidence Grafana stack](docs/evidence/grafana-stack-evidence.md) (bagian 6).

### Akses Grafana dev server

Grafana, Prometheus, Loki & Tempo di dev server **hanya listen di `127.0.0.1`** (tidak dibuka ke internet) → akses
lewat SSH tunnel. Jalankan dari laptop dan **biarkan terminalnya tetap jalan** (berhasil = terminal diam tanpa output,
tutup dengan `Ctrl+C`):

```shell
ssh -p <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy -N -L 13000:127.0.0.1:3000 -L 19090:127.0.0.1:9090 <DEV_USERNAME>@<DEV_HOST>
```

`<DEV_PORT>`, `<DEV_USERNAME>`, `<DEV_HOST>` = koneksi SSH yang sama dengan pipeline deploy
([deploy-dev langkah 4](docs/deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)).

| Buka | URL |
|---|---|
| Grafana dev (login `admin`) | http://localhost:13000 |
| Prometheus dev (target harus **UP**) | http://localhost:19090/targets |

* Port lokal `13000`/`19090`, bukan `3000`/`9090`: port itu dipakai Grafana/Prometheus **lokal** dari Docker Compose.
* Password `admin` di-set saat instalasi ([observability-dev langkah 2.4](docs/observability-dev-server.md#24-start--set-password-admin)), tidak
  disimpan di repo/GitHub. Lupa → reset di server ([langkah 3](docs/observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel)).
* Perintah sengaja **satu baris**: versi multi-baris (`\` di akhir baris) sering rusak saat disalin →
  `ssh: hostname contains invalid characters`.

| Kebutuhan | Di Grafana |
|---|---|
| Dashboard aplikasi | *Dashboards → Sesi 12 → Book Service - Sesi 12* |
| Log | *Explore* → **Loki** → `{service="api"}` atau `{env="dev"} \| correlationId="<id>"` |
| Trace | *Explore* → **Tempo** → *Search* / TraceQL `{ resource.service.name = "book-service" }` |
| Log → trace | baris log Loki → field `traceId` → **Lihat trace di Tempo** |
| Trace → log | span di Tempo → **Logs for this span** |

Halaman tidak terbuka / login ditolak → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat)
(baris *Grafana dev tidak bisa dibuka*). Link log → trace / trace → log membuka query kosong (`traceId=""`) → perbaikan
escape `$${...}` di datasource ([observability-dev 7.4](docs/observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana);
sudah diterapkan di dev 12/12/2026).

Dev server: Prometheus, Grafana, Loki, Tempo & Alloy di-install manual (native, localhost-only, akses via SSH tunnel) →
[`docs/observability-dev-server.md`](docs/observability-dev-server.md):

| Langkah | Isi |
|---|---|
| [0. Prasyarat](docs/observability-dev-server.md#0-prasyarat) | app sudah jalan & `/actuator/prometheus` terisi |
| [1. Prometheus](docs/observability-dev-server.md#1-prometheus) | install apt, scrape `127.0.0.1:8081`, 4 alert rules, listen localhost, retensi 15 hari; [1.5 node-exporter](docs/observability-dev-server.md#15-node-exporter-listen-hanya-di-localhost) hanya `127.0.0.1:9100` (default paket `0.0.0.0`) |
| [2. Grafana](docs/observability-dev-server.md#2-grafana) | repo resmi Grafana, provisioning datasource & dashboard *Book Service*, password admin |
| [3. Akses dari laptop](docs/observability-dev-server.md#3-akses-dari-laptop-ssh-tunnel) | SSH tunnel port lokal `13000`/`19090`, login & reset password admin + tabel *sinyal → tindakan* ke runbook |
| [3.1 Actuator lengkap lewat gateway](docs/observability-dev-server.md#31-actuator-lengkap-lewat-gateway-dev) | `curl <dev-host>:8080/actuator/...` tanpa tunnel: health detail, metrics, loggers, threaddump |
| [4. Bersihkan sisa container](docs/observability-dev-server.md#4-bersihkan-sisa-container-observability-dari-deploy-lama) | hapus container/volume Prometheus/Grafana dari deploy lama |
| [5. Rollback / uninstall](docs/observability-dev-server.md#5-rollback--uninstall) | hentikan & hapus service |
| [6. Loki & Alloy](docs/observability-dev-server.md#6-loki--alloy-log-container) | log container `api` & `gateway` → Loki (retensi 15 hari), datasource Loki + link `correlationId`, contoh LogQL |
| [7. Tempo & korelasi log ↔ trace](docs/observability-dev-server.md#7-tempo-tracing--korelasi-log--trace) | span OTLP → Alloy → Tempo (retensi 15 hari), datasource Tempo, link `traceId` Loki ↔ Tempo, TraceQL `correlation.id`; [7.4](docs/observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana): escape `$${...}` agar link tidak kosong |

Verifikasi: [Prometheus (1.4)](docs/observability-dev-server.md#14-verifikasi) (target `book-service` **up**, 4 alert rules) &
[Grafana (2.5)](docs/observability-dev-server.md#25-verifikasi). Bermasalah → [runbook: tabel diagnosa cepat](docs/troubleshooting.md#1-tabel-diagnosa-cepat)
(baris *Target Prometheus down* & *Grafana dev tidak bisa dibuka*).

Menelusuri satu request:

```shell
docker compose logs gateway api | grep 7f3a91
```

Health `DOWN`, gateway `504`, container restart → [runbook troubleshooting](docs/troubleshooting.md) (diagnosa cepat, perintah
container, diagnosa JVM).

## Evidence (deliverable)

```shell
./scripts/collect-evidence.sh    # -> docs/evidence/health-log-evidence.md
./scripts/simulate-db-down.sh    # -> docs/evidence/troubleshooting-db-down.md
./scripts/collect-grafana-stack-evidence.sh   # -> docs/evidence/grafana-stack-evidence.md (butuh profile observability)
DEV_HOST=<ip-dev-server> DEV_USERNAME=<user-ssh> ./scripts/collect-known-hosts-evidence.sh   # -> docs/evidence/deploy-known-hosts-evidence.md
```

* [Health, metrics & log evidence](docs/evidence/health-log-evidence.md)
* [Kasus troubleshooting: DB mati → readiness DOWN](docs/evidence/troubleshooting-db-down.md)
* [Grafana stack via Docker Compose: log di Loki, trace di Tempo, link log ↔ trace di Grafana](docs/evidence/grafana-stack-evidence.md)
* [Trivy: tafsir satu finding & perbaikannya](docs/evidence/trivy-scan.md)
* [Secret `DEPLOY_KNOWN_HOSTS`: verifikasi fingerprint host key & simulasi runner SSH](docs/evidence/deploy-known-hosts-evidence.md)
* [Runbook troubleshooting](docs/troubleshooting.md): container unhealthy, pipeline gagal, diagnosa JVM, [pull image lambat](docs/troubleshooting.md#4-kasus-pull-image-lambat-saat-deploy-dev-server)

## Kriteria selesai

- [x] Stack berjalan (`docker compose ps` → healthy)
- [x] Pipeline build & test lulus ([run #48684495820](https://github.com/hendisantika/belajar-sesi12/actions/runs/48684495820), image ter-push ke GHCR)
- [x] Health endpoint dan log terverifikasi
- [x] Artefak di-commit ke repository
- [x] Deploy otomatis ke dev server (job *Deploy (SSH)*, [`docs/deploy-dev-server.md`](docs/deploy-dev-server.md))
- [x] Grafana stack (Prometheus, Grafana, Loki, Tempo, Alloy): lokal via Docker Compose ([panduan](docs/observability-docker-compose.md)) & native di dev server ([`docs/observability-dev-server.md`](docs/observability-dev-server.md))
- [x] Runbook troubleshooting container unhealthy & pipeline gagal ([`docs/troubleshooting.md`](docs/troubleshooting.md))
