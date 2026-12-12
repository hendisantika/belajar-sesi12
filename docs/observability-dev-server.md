# Install Prometheus, Grafana, Loki & Tempo di Dev Server (manual)

Deploy CI ke dev server **hanya** menjalankan aplikasi (`api` + `gateway`). Observability stack
di-install sekali secara manual sebagai service native (systemd), terpisah dari siklus deploy aplikasi.

> **Native (dokumen ini) vs Docker Compose.** Grafana stack yang sama (Prometheus, Grafana, Loki, Tempo, Alloy) juga
> bisa dijalankan di **laptop** lewat profile Compose `observability` → [`observability-docker-compose.md`](observability-docker-compose.md). Coba dulu di sana
> (satu perintah `docker compose up`), lalu pasang versi native ini di dev server. **Jangan** aktifkan profile
> `observability` di dev server: port-nya bentrok dengan service native dan deploy akan rollback
> ([deploy-dev-server.md langkah 7.2](deploy-dev-server.md#72-grafana-stack-docker-compose-vs-native-dev-server)).
> Pemetaan file & perbedaannya: [langkah 8](#8-padanan-dengan-grafana-stack-docker-compose).

Terkait di README:

* [Observability](../README.md#observability): sinyal yang dikumpulkan (health, metrics, tracing, log) & daftar alert rules.
* [Actuator info](../README.md#actuator-info-actuatorinfo-port-8081-localhost): isi `/actuator/info` (versi, commit, JVM, organisasi).
* [Observability → akses actuator per environment](../README.md#observability): `GATEWAY_ACTUATOR`, `ACTUATOR_EXPOSURE_INCLUDE/EXCLUDE`
  — dev server `full` (semua endpoint lewat `:8080`), production default `health` saja ([langkah 3.1](#31-actuator-lengkap-lewat-gateway-dev)).
* [CI/CD (GitHub Actions)](../README.md#cicd-github-actions): kenapa deploy dev hanya `api` + `gateway`, dan profile `observability` untuk lokal/CI.
* [Arsitektur](../README.md#arsitektur): diagram lokal (Prometheus/Grafana sebagai container) vs dev server (native + SSH tunnel).
* [`observability-docker-compose.md`](observability-docker-compose.md): Grafana stack yang sama (Prometheus, Grafana, Loki, Tempo, Alloy) via Docker Compose di laptop — cara cepat mencoba dashboard, log, trace
  & alert sebelum install di dev server.
* [Docker image](../README.md#docker-image): flag JVM (`MaxRAMPercentage`, `UseG1GC`) yang terlihat di panel heap/GC Grafana.
* [Evidence](../README.md#evidence-deliverable): contoh output health, metrics & log ([`health-log-evidence.md`](evidence/health-log-evidence.md)).
* Setup deploy dev server: [`deploy-dev-server.md`](deploy-dev-server.md) — dokumen ini adalah [langkah 7 (monitoring)](deploy-dev-server.md#7-langkah-berikutnya-monitoring)
  setelah [deploy pertama *healthy*](deploy-dev-server.md#6-deploy).
* Masalah Prometheus/Grafana dev sendiri (target down, Grafana tidak bisa dibuka/login): [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat)
  (baris *Target Prometheus down* & *Grafana dev tidak bisa dibuka*).
* Masalah aplikasi yang terlihat dari metrics/alert: [runbook troubleshooting](troubleshooting.md)
  ([diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat), [perintah container](troubleshooting.md#2-perintah-diagnosa-container), [diagnosa JVM](troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa)).

```
 book-service (container api) ── publish 127.0.0.1:8081/actuator/prometheus
      │     ▲ scrape 15s        node-exporter 127.0.0.1:9100 (metrics OS)
      │ Prometheus (native, 127.0.0.1:9090) ◄── Grafana (native, 127.0.0.1:3000) ──► Loki  (native, 127.0.0.1:3100)
      │                                            ▲                          └──► Tempo (native, 127.0.0.1:3200)
      │ laptop ── ssh -L 13000 -L 19090 ───────────┘                                  ▲ log    ▲ span (OTLP gRPC :4317)
      │                                                       Alloy (native) ─────────┴────────┘
      ├── log stdout (json-file) ─────────────────────────────► docker.sock
      └── span OTLP HTTP host.docker.internal:4318 ───────────► 172.17.0.1:4318 (IP docker0, bukan publik)

 laptop ── http://<DEV_HOST>:8080/actuator/** ── gateway ── api   (dev: GATEWAY_ACTUATOR=full, tanpa tunnel)
```

Prometheus, Grafana, Loki, Tempo & node-exporter **hanya listen di `127.0.0.1`**; receiver OTLP Alloy hanya di IP
`docker0` (`172.17.0.1`) → akses lewat SSH tunnel (Loki & Tempo dibuka dari Grafana, tidak perlu tunnel sendiri). Actuator aplikasi di dev server dibuka lengkap lewat gateway
publik `:8080` (kecuali `heapdump`) → cek cepat tanpa tunnel, lihat [langkah 3.1](#31-actuator-lengkap-lewat-gateway-dev).

Semua perintah dijalankan **di dev server** dengan `sudo`, kecuali yang ditandai *(laptop)*.

Ganti placeholder berikut dengan nilai dev server Anda (sama dengan secret/variable deploy di GitHub):

| Placeholder | Isi | Di GitHub (level repo) |
|---|---|---|
| `<DEV_HOST>` | IP / hostname dev server | secret `DEPLOY_HOST` |
| `<DEV_PORT>` | port SSH | variable `DEPLOY_PORT` |
| `<DEV_USERNAME>` | user SSH | secret `DEPLOY_USER` |
| *(tanpa placeholder)* | host key SSH server (format `known_hosts`) | secret `DEPLOY_KNOWN_HOSTS` — lihat di bawah |

Secret/variable koneksi SSH di atas: [deploy-dev-server.md langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server).

**`DEPLOY_KNOWN_HOSTS`** dipakai job deploy (bukan oleh stack observability), tapi host key-nya sama dengan yang
dicek laptop saat membuka [SSH tunnel](#3-akses-dari-laptop-ssh-tunnel) / `scp` config di dokumen ini. Port SSH dev bukan 22
→ entri ditulis `[<DEV_HOST>]:<DEV_PORT> ssh-ed25519 AAAA...`. Isi / perbarui *(laptop)*:

```bash
ssh-keyscan -p <DEV_PORT> <DEV_HOST> 2>/dev/null | ssh-keygen -lf -   # 1. fingerprint dari jaringan
ssh-keygen -F '[<DEV_HOST>]:<DEV_PORT>' -l                             # 2. fingerprint di known_hosts laptop (sudah pernah tunnel)
# di server: sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub   # atau cocokkan langsung di server
ssh-keyscan -p <DEV_PORT> <DEV_HOST> 2>/dev/null | gh secret set DEPLOY_KNOWN_HOSTS   # 3. simpan bila SHA256 sama
```

Laptop memperingatkan `REMOTE HOST IDENTIFICATION HAS CHANGED` saat membuka tunnel → deploy berikutnya juga akan gagal
`Host key verification failed`: verifikasi dulu ke server, baru perbarui secret **dan** `ssh-keygen -R '[<DEV_HOST>]:<DEV_PORT>'` di laptop.
Langkah lengkap: [deploy-dev 4.1](deploy-dev-server.md#41-koneksi-ssh-deploy_known_hosts) · diagnosa:
[runbook bagian 6](troubleshooting.md#6-deploy-gagal-host-key-verification-failed-deploy_known_hosts).

## 0. Prasyarat

```bash
curl -s 127.0.0.1:8081/actuator/prometheus | grep -m1 books_added_total   # app sudah jalan
# (laptop) sama, lewat gateway dev:  curl -s http://<DEV_HOST>:8080/actuator/prometheus | grep -m1 books_added_total
```

`books_added_total` = metrics bisnis aplikasi ([README → Observability](../README.md#observability)); muncul setelah
aplikasi start (nilai awal 0). Bila kosong, deploy aplikasi dulu (workflow CI/CD, lihat [README → CI/CD](../README.md#cicd-github-actions)
dan [deploy-dev-server.md langkah 6](deploy-dev-server.md#6-deploy)).
Container `api` ada tapi tidak *healthy* → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat).

## 1. Prometheus

### 1.1 Install

```bash
sudo apt update
sudo apt install -y prometheus
prometheus --version
```

### 1.2 Konfigurasi scrape & alert rules (dari repo)

Kirim file dari repo *(laptop, di folder project)*:

```bash
scp -P <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy \
  observability/prometheus/prometheus-dev-server.yml \
  observability/prometheus/alert-rules.yml \
  observability/grafana/dashboards/book-service.json \
  <DEV_USERNAME>@<DEV_HOST>:/tmp/
```

`~/.ssh/belajar-sesi12-deploy` = kunci SSH yang sama dengan pipeline deploy (private key-nya juga tersimpan di secret
`DEPLOY_SSH_KEY`, [deploy-dev-server.md langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)). Target scrape `127.0.0.1:8081` = port `api` yang di-publish
deploy (`API_HOST_PORT`, default 8081).

Pasang di server:

```bash
sudo cp -p /etc/prometheus/prometheus.yml /etc/prometheus/prometheus.yml.bak-$(date +%Y%m%d%H%M)
sudo install -m 644 /tmp/prometheus-dev-server.yml /etc/prometheus/prometheus.yml
sudo install -d -m 755 /etc/prometheus/rules
sudo install -m 644 /tmp/alert-rules.yml /etc/prometheus/rules/alert-rules.yml
promtool check config /etc/prometheus/prometheus.yml        # harus SUCCESS
```

### 1.3 Listen hanya di localhost & retensi data

Prinsip yang sama dengan PostgreSQL di dev server: tidak listen di IP publik ([deploy-dev-server.md langkah 2](deploy-dev-server.md#2-izinkan-koneksi-dari-container-docker)).

```bash
sudo cp -p /etc/default/prometheus /etc/default/prometheus.bak-$(date +%Y%m%d%H%M)
echo 'ARGS="--web.listen-address=127.0.0.1:9090 --storage.tsdb.retention.time=15d"' \
  | sudo tee /etc/default/prometheus
sudo systemctl enable --now prometheus
sudo systemctl restart prometheus
```

### 1.4 Verifikasi

```bash
systemctl is-active prometheus                                   # active
ss -ltn | grep ':9090'                                           # 127.0.0.1:9090 saja
curl -s 127.0.0.1:9090/api/v1/targets | python3 -c 'import json,sys
for t in json.load(sys.stdin)["data"]["activeTargets"]: print(t["labels"]["job"], t["scrapeUrl"], t["health"], t["lastError"])'
# book-service http://127.0.0.1:8081/actuator/prometheus up
curl -s 127.0.0.1:9090/api/v1/rules | grep -o '"name":"BookService[A-Za-z]*"'   # 4 alert rules
```

Target `book-service` **down** (ringkasannya juga ada di [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat)):

* `lastError` *connection refused* → container `api` mati / belum *healthy*: `docker compose ps` di `/opt/book-service`,
  lalu [runbook: perintah diagnosa container](troubleshooting.md#2-perintah-diagnosa-container)
  atau [tabel gejala deploy gagal](deploy-dev-server.md#6-deploy).
* `lastError` *404* → endpoint `prometheus` tidak diekspos: cek variable `ACTUATOR_EXPOSURE_INCLUDE` (dev `*`, harus
  mencakup `prometheus`) & `ACTUATOR_EXPOSURE_EXCLUDE` di environment `development`; dari laptop
  `curl -s -o /dev/null -w '%{http_code}' http://<DEV_HOST>:8080/actuator/prometheus` harus `200`.
* Port berbeda dari 8081 → samakan target di `/etc/prometheus/prometheus.yml` dengan `API_HOST_PORT`
  (variable environment `development`, [deploy-dev-server.md langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)).

### 1.5 node-exporter: listen hanya di localhost

Paket Ubuntu `prometheus` ikut memasang `prometheus-node-exporter` (metrics OS: CPU, memori, disk, network) yang
**default listen di `0.0.0.0:9100`** → terbuka ke internet bila firewall tidak aktif. Batasi ke localhost; Prometheus
men-scrape-nya lewat job `node` (sudah ada di `prometheus-dev-server.yml`):

```bash
sudo cp -p /etc/default/prometheus-node-exporter /etc/default/prometheus-node-exporter.bak-$(date +%Y%m%d%H%M)
sudo sed -i 's|^ARGS=.*|ARGS="--web.listen-address=127.0.0.1:9100"|' /etc/default/prometheus-node-exporter
sudo systemctl restart prometheus-node-exporter
ss -ltn | grep ':9100 '                                          # 127.0.0.1:9100 saja
```

*(laptop)* `curl -m 5 http://<DEV_HOST>:9100/metrics` harus **gagal/timeout**.

Contoh query di Prometheus/Grafana: `100 - avg(rate(node_cpu_seconds_total{mode="idle"}[5m]))*100` (CPU %),
`node_memory_MemAvailable_bytes`, `node_filesystem_avail_bytes{mountpoint="/"}`.

## 2. Grafana

### 2.1 Tambah repository resmi Grafana & install

```bash
sudo apt install -y apt-transport-https wget gnupg
sudo mkdir -p /etc/apt/keyrings
wget -q -O - https://apt.grafana.com/gpg.key | gpg --dearmor | sudo tee /etc/apt/keyrings/grafana.gpg >/dev/null
echo "deb [signed-by=/etc/apt/keyrings/grafana.gpg] https://apt.grafana.com stable main" \
  | sudo tee /etc/apt/sources.list.d/grafana.list
sudo apt update
sudo apt install -y grafana
dpkg -s grafana | grep '^Version'
```

### 2.2 Listen hanya di localhost, matikan sign-up

Seperti Prometheus (1.3): yang terbuka ke publik di dev server hanya gateway `:8080` ([diagram deploy-dev-server.md](deploy-dev-server.md)).

```bash
sudo cp -p /etc/grafana/grafana.ini /etc/grafana/grafana.ini.bak-$(date +%Y%m%d%H%M)
sudo sed -i \
  -e 's/^;\?http_addr =.*/http_addr = 127.0.0.1/' \
  -e 's/^;\?allow_sign_up =.*/allow_sign_up = false/' \
  /etc/grafana/grafana.ini
grep -E '^(http_addr|allow_sign_up)' /etc/grafana/grafana.ini
```

### 2.3 Provisioning datasource & dashboard (dari repo)

```bash
sudo tee /etc/grafana/provisioning/datasources/prometheus.yml >/dev/null <<'EOF'
apiVersion: 1
datasources:
  - name: Prometheus
    uid: prometheus          # dipakai dashboard book-service.json
    type: prometheus
    access: proxy
    url: http://127.0.0.1:9090
    isDefault: true
EOF

sudo install -d -o grafana -g grafana /var/lib/grafana/dashboards
sudo install -m 644 -o grafana -g grafana /tmp/book-service.json /var/lib/grafana/dashboards/
sudo tee /etc/grafana/provisioning/dashboards/sesi12.yml >/dev/null <<'EOF'
apiVersion: 1
providers:
  - name: sesi12
    folder: Sesi 12
    type: file
    options:
      path: /var/lib/grafana/dashboards
EOF
```

### 2.4 Start & set password admin

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now grafana-server
read -rsp 'Password admin Grafana: ' GPW; echo
sudo -u grafana grafana cli --homepath /usr/share/grafana --config /etc/grafana/grafana.ini \
  admin reset-admin-password "$GPW"
unset GPW
sudo systemctl restart grafana-server
```

> Password dibaca lewat prompt (tidak tersimpan di history shell). Grafana menyimpannya (ter-hash) di
> database internal `/var/lib/grafana/grafana.db`, bukan di file konfigurasi.
> `--config /etc/grafana/grafana.ini` wajib, agar yang diubah adalah database Grafana yang dipakai service.

### 2.5 Verifikasi

```bash
systemctl is-active grafana-server                    # active
ss -ltn | grep ':3000'                                # 127.0.0.1:3000 saja
curl -s 127.0.0.1:3000/api/health                     # "database": "ok"
```

Service tidak *active* / port tidak listen → `sudo journalctl -u grafana-server -n 50 --no-pager`
(biasanya salah ketik di `grafana.ini` atau file provisioning). Lihat juga [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat).

## 3. Akses dari laptop (SSH tunnel)

Grafana & Prometheus dev **tidak dibuka ke internet** (hanya `127.0.0.1` di server) → akses lewat SSH tunnel.

*(laptop)* buka tunnel dan **biarkan terminal ini tetap jalan** selama memakai Grafana:

```bash
ssh -p <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy -N -L 13000:127.0.0.1:3000 -L 19090:127.0.0.1:9090 <DEV_USERNAME>@<DEV_HOST>
```

Tunnel berhasil = terminal **diam tanpa output** (normal); tutup dengan `Ctrl+C`. Sengaja satu baris: versi multi-baris
(`\` di akhir baris) sering rusak saat disalin dari halaman/chat — indentasi tersalin sebagai *non-breaking space* atau
ada spasi setelah `\` → ssh membacanya sebagai host: `hostname contains invalid characters`.

User, host & port SSH sama dengan yang dipakai pipeline deploy ([deploy-dev-server.md langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)).

> **Kenapa port lokal 13000/19090, bukan 3000/9090?** Grafana stack Compose di laptop (profile `observability`,
> [`observability-docker-compose.md`](observability-docker-compose.md)) sudah memakai `127.0.0.1:3000` (Grafana lokal) & `:9090`
> (Prometheus lokal), juga `3100`/`3200`/`12345` (Loki/Tempo/Alloy lokal). Dengan `-L 3000:...` tunnel gagal (*Address already in use*) atau yang terbuka justru
> Grafana **lokal**, bukan dev. Bila stack lokal tidak jalan, `-L 3000:127.0.0.1:3000` juga boleh.

Buka di browser:

* Grafana dev: **http://localhost:13000**
* Prometheus dev: http://localhost:19090/targets (job `book-service`, `node`, `loki`, `tempo`, `alloy`, `prometheus` harus **UP**)

**Login Grafana:** user `admin`, password yang di-set saat [langkah 2.4](#24-start--set-password-admin) (tidak disimpan di
repo maupun GitHub). Lupa password → reset di server (password dibaca lewat prompt, tidak masuk history shell):

```bash
ssh -p <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy <DEV_USERNAME>@<DEV_HOST>
read -rsp 'Password admin Grafana baru: ' GPW; echo
sudo -u grafana grafana cli --homepath /usr/share/grafana --config /etc/grafana/grafana.ini \
  admin reset-admin-password "$GPW"
unset GPW
```

Yang bisa dilihat:

| Kebutuhan | Di Grafana |
|---|---|
| Dashboard aplikasi | *Dashboards → Sesi 12 → Book Service - Sesi 12* (panel & metrics: [README → Observability](../README.md#observability)) |
| Log | *Explore* → datasource **Loki** → `{service="api"}` atau `{env="dev"} \| correlationId="<id>"` ([langkah 6](#6-loki--alloy-log-container)) |
| Trace | *Explore* → datasource **Tempo** → *Search*, atau TraceQL `{ resource.service.name = "book-service" }` ([langkah 7](#7-tempo-tracing--korelasi-log--trace)) |
| Log → trace | baris log Loki → field `traceId` → **Lihat trace di Tempo** |
| Trace → log | span di Tempo → **Logs for this span** |

> Halaman tidak terbuka → pastikan terminal tunnel masih jalan (tidak ada error `bind`/`Connection refused`).
> `ssh: hostname contains invalid characters` → perintah tersalin dengan karakter tersembunyi; ketik ulang / salin versi satu baris di atas.
> Login `admin` ditolak → reset password di atas (wajib `--config`, agar database Grafana yang dipakai service yang diubah).
> Detail: [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (baris *Grafana dev tidak bisa dibuka*).

Membaca sinyal → tindakan:

| Terlihat di Grafana / alert | Cek cepat actuator (dev, [3.1](#31-actuator-lengkap-lewat-gateway-dev)) | Lanjut ke runbook |
|---|---|---|
| `BookServiceDown`, `BookServiceHighErrorRate` (5xx > 5%), readiness DOWN | `/actuator/health` (komponen mana yang `DOWN` + detail DB) | [Tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (health `DOWN`, DB, gateway `504`) |
| `BookServiceHighLatencyP95` (> 500 ms), `BookServiceDbPoolExhausted` | `/actuator/metrics/hikaricp.connections.pending`, `/actuator/threaddump` | [Tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (HikariCP timeout) & [perintah diagnosa container](troubleshooting.md#2-perintah-diagnosa-container) |
| Heap / GC pause naik, restart karena OOM | `/actuator/metrics/jvm.memory.used?tag=area:heap`, `/actuator/info` (GC & flag JVM) | [Diagnosa JVM](troubleshooting.md#3-diagnosa-jvm-slide-debug--diagnosa) (`jcmd GC.heap_info`, `Thread.print`, `VM.flags`) |


### 3.1 Actuator lengkap lewat gateway (dev)

Dev server memakai `GATEWAY_ACTUATOR=full`, `ACTUATOR_EXPOSURE_INCLUDE=*`, `ACTUATOR_EXPOSURE_EXCLUDE=heapdump`
(variable environment `development`, [deploy-dev-server.md langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)).
Semua endpoint actuator — kecuali `heapdump` — bisa dibuka dari laptop **tanpa SSH tunnel**:

*(laptop)*

```bash
H=http://<DEV_HOST>:8080
curl -s $H/actuator | jq '._links | keys'                       # daftar endpoint
curl -s $H/actuator/health | jq                                 # status + detail per komponen (db, diskSpace, ...)
curl -s $H/actuator/info | jq '.app.version, .git.commit.idAbbrev'   # versi (run number) & commit yang sedang jalan
curl -s "$H/actuator/metrics/jvm.memory.used?tag=area:heap" | jq '.measurements[0].value / 1048576 | floor'   # heap terpakai (MB)
curl -s $H/actuator/metrics/hikaricp.connections.active | jq '.measurements[0].value / 1048576 | floor'   # heap terpakai (MB)
curl -s $H/actuator/flyway | jq '.contexts[].flywayBeans.flyway.migrations[] | [.version, .state]'
curl -s -H 'Accept: text/plain' $H/actuator/threaddump > threaddump.txt   # pengganti jcmd Thread.print
```

| Endpoint | Kapan dipakai |
|---|---|
| `health` | Panel *Service up* turun / alert `BookServiceDown`: lihat komponen yang `DOWN` |
| `info` | Pastikan versi/commit yang jalan = run deploy terakhir |
| `metrics/<nama>` | Nilai saat ini satu metric (tanpa buka Grafana); deret waktu tetap di Grafana/Prometheus |
| `prometheus` | Isi mentah yang di-scrape Prometheus (debug target / metric hilang) |
| `loggers` | Ubah log level **saat runtime**, tanpa redeploy (lihat di bawah) |
| `threaddump` | Latency tinggi / hang: cari thread `BLOCKED` / menunggu koneksi HikariCP |
| `flyway`, `mappings`, `beans`, `conditions`, `configprops`, `env` | Cek migration, route, bean & konfigurasi efektif (nilai rahasia tampil `******`) |

Ubah log level sementara (kembali ke default saat container restart / redeploy):

```bash
curl -s -X POST -H 'Content-Type: application/json' -d '{"configuredLevel":"DEBUG"}' $H/actuator/loggers/id.autochem   # 204
curl -s $H/actuator/loggers/id.autochem      # {"configuredLevel":"DEBUG","effectiveLevel":"DEBUG"}
curl -s -X POST -H 'Content-Type: application/json' -d '{}' $H/actuator/loggers/id.autochem                            # reset
```

> **Hanya untuk dev.** Endpoint ini terbuka ke siapa saja yang bisa menjangkau `<DEV_HOST>:8080` (tanpa login),
> termasuk `POST /actuator/loggers`. `heapdump` sengaja dikecualikan karena berisi isi memori JVM (termasuk password DB).
> Production: **jangan** set ketiga variable di atas → gateway kembali ke default `health` (hanya `GET /actuator/health`,
> status tanpa detail, `DOWN` → HTTP 503) dan actuator lengkap hanya dari server (`127.0.0.1:8081`) / SSH tunnel.
> Lihat [README → Observability](../README.md#observability).

## 4. Bersihkan sisa container observability dari deploy lama

Deploy sebelumnya sempat membuat container Prometheus/Grafana (status `Created`, belum pernah jalan). Sekarang
deploy dev hanya `api` + `gateway` karena `COMPOSE_PROFILES` tanpa `observability`
([deploy-dev-server.md langkah 4](deploy-dev-server.md#4-konfigurasi--secret-di-github-tidak-ada-env-di-server)):

```bash
docker rm -f sesi12-prometheus-1 sesi12-grafana-1 2>/dev/null
docker volume rm sesi12_prometheus-data sesi12_grafana-data 2>/dev/null; true
rm -rf /opt/book-service/observability
```

## 5. Rollback / uninstall

```bash
sudo systemctl disable --now alloy tempo loki grafana-server prometheus
sudo apt remove -y alloy tempo loki grafana prometheus
sudo rm -f /etc/apt/sources.list.d/grafana.list /etc/apt/keyrings/grafana.gpg
```

Uninstall tidak memengaruhi aplikasi: container `api` + `gateway` tetap jalan dan deploy berikutnya tetap normal
([deploy-dev-server.md langkah 6](deploy-dev-server.md#6-deploy)). Pasang ulang kapan saja dengan mengikuti dokumen ini dari [langkah 0](#0-prasyarat).

## 6. Loki & Alloy (log container)

Log JSON `api` (ECS) & `gateway` (access log nginx) dikirim ke **Loki** oleh **Grafana Alloy**, lalu dicari di
Grafana (*Explore*). Keduanya service native dari repo apt Grafana yang sama dengan [langkah 2.1](#21-tambah-repository-resmi-grafana--install).

```
 container api, gateway ──(json-file log)──► Alloy ── discovery.docker (label com.docker.compose.project=sesi12)
                                               │      label: env, service, container, level
                                               │      structured metadata: correlationId
                                               ▼
                                   Loki 127.0.0.1:3100 (filesystem /var/lib/loki, retensi 15 hari) ◄── Grafana
```

> Padanan di laptop: service `loki` & `alloy` di Docker Compose ([`observability-docker-compose.md`](observability-docker-compose.md)), config
> `loki-compose.yaml` & `config-compose.alloy`. Bedanya di sini: native, listen `127.0.0.1`, label `env="dev"`, retensi 15 hari.

### 6.1 Install

```bash
sudo apt-get install -y loki alloy
```

> Paket `loki` **langsung start** dengan config bawaan yang listen di **`0.0.0.0:3100` & `0.0.0.0:9096`** dan
> menyimpan data di `/tmp/loki`. Lanjutkan langkah 6.2 segera (atau `sudo systemctl stop loki` dulu).

### 6.2 Konfigurasi dari repo

*(laptop, di folder project)*

```bash
scp -P <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy \
  observability/loki/loki-dev-server.yaml \
  observability/alloy/config-dev-server.alloy \
  observability/grafana/dev-server/datasources/loki-dev-server.yml \
  observability/prometheus/prometheus-dev-server.yml \
  <DEV_USERNAME>@<DEV_HOST>:/tmp/
```

Di server:

```bash
# Loki: localhost-only, filesystem, retensi 15 hari
sudo cp -p /etc/loki/config.yml /etc/loki/config.yml.bak-$(date +%Y%m%d%H%M)
sudo install -d -o loki -g nogroup -m 750 /var/lib/loki
sudo install -m 644 /tmp/loki-dev-server.yaml /etc/loki/config.yml
sudo -u loki loki -config.file /etc/loki/config.yml -verify-config
sudo systemctl restart loki && sudo rm -rf /tmp/loki        # sisa data config bawaan

# Alloy: baca log container lewat Docker socket -> user alloy masuk grup docker
sudo install -m 644 /tmp/config-dev-server.alloy /etc/alloy/config.alloy
sudo sed -i 's|^CUSTOM_ARGS=.*|CUSTOM_ARGS="--server.http.listen-addr=127.0.0.1:12345 --disable-reporting"|' /etc/default/alloy
sudo usermod -aG docker alloy
sudo systemctl enable --now alloy

# Prometheus: job node, loki, alloy
sudo cp -p /etc/prometheus/prometheus.yml /etc/prometheus/prometheus.yml.bak-$(date +%Y%m%d%H%M)
sudo install -m 644 /tmp/prometheus-dev-server.yml /etc/prometheus/prometheus.yml
promtool check config /etc/prometheus/prometheus.yml && sudo systemctl reload prometheus

# Grafana: datasource Loki (uid loki) + derived field correlationId (file memakai escape $${...}, lihat langkah 7.4)
sudo install -m 640 -o root -g grafana /tmp/loki-dev-server.yml /etc/grafana/provisioning/datasources/loki.yml
sudo systemctl restart grafana-server
```

> **Grup `docker` = setara root** (bisa menjalankan container apa pun). Ini cara standar Alloy membaca log
> container; Alloy hanya listen di `127.0.0.1:12345` dan hanya men-discover container project `sesi12`.

| File di repo | Di server | Isi |
|---|---|---|
| [`observability/loki/loki-dev-server.yaml`](../observability/loki/loki-dev-server.yaml) | `/etc/loki/config.yml` | listen `127.0.0.1:3100`/`9096`, TSDB v13, retensi 15 hari, structured metadata |
| [`observability/alloy/config-dev-server.alloy`](../observability/alloy/config-dev-server.alloy) | `/etc/alloy/config.alloy` | container `sesi12` → label `env`, `service`, `container`, `level`; `correlationId` sebagai structured metadata |
| [`observability/grafana/dev-server/datasources/loki-dev-server.yml`](../observability/grafana/dev-server/datasources/loki-dev-server.yml) | `/etc/grafana/provisioning/datasources/loki.yml` | datasource `Loki` + link *Semua log request ini* dari `correlationId` |

### 6.3 Verifikasi

```bash
systemctl is-active loki alloy                                   # active active
ss -ltn | grep -E ':(3100|9096|12345) '                          # 127.0.0.1 saja
curl -s 127.0.0.1:3100/ready                                     # ready
curl -s 127.0.0.1:3100/loki/api/v1/label/service/values          # ["api","gateway"]
curl -s 127.0.0.1:12345/metrics | grep -E '^loki_write_(sent|dropped)_entries_total'   # dropped 0
```

Telusuri satu request end-to-end *(laptop)*:

```bash
CID=cek-$(date +%s)
curl -s -o /dev/null -H "X-Correlation-Id: $CID" http://<DEV_HOST>:8080/api/books
echo $CID     # cari di Grafana Explore → Loki:  {env="dev"} | correlationId="<CID>"
```

Hasilnya 2 baris: access log `gateway` + log `api` dengan `correlationId` yang sama.

### 6.4 Query LogQL berguna

| Kebutuhan | Query |
|---|---|
| Semua log aplikasi | `{service="api"}` |
| Error & warning | `{env="dev", level=~"ERROR\|WARN"}` |
| Satu request (gateway + api) | `{env="dev"} \| correlationId="<id>"` — atau klik link *Semua log request ini* di baris log |
| Request 5xx di gateway | `{service="gateway"} \| json \| status >= 500` |
| Request lambat (> 0,5 dtk) | `{service="gateway"} \| json \| requestTimeSec > 0.5` |
| Log satu trace (dari Tempo) | `{env="dev"} \| traceId="<traceId>"` — atau klik link *Lihat trace di Tempo* di baris log |
| Jumlah log per level (grafik) | `sum by (service, level) (count_over_time({env="dev"}[5m]))` |

Catatan:

* Alloy hanya mengirim log **sejak ia start**; log lama tetap di `docker compose logs`.
* Container baru setelah deploy (image baru) otomatis ter-discover — tidak perlu ubah Alloy.
* Baris non-JSON (banner start nginx/JVM) tetap masuk, tanpa label `level`.
* Log tidak muncul → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (baris *Log dev tidak muncul di Loki*).

## 7. Tempo (tracing) & korelasi log ↔ trace

`book-service` mengirim **span** (Micrometer Tracing → OpenTelemetry, OTLP HTTP) ke Alloy, Alloy meneruskannya ke
**Tempo**. Setiap log aplikasi berisi `traceId`/`spanId` yang sama dengan span-nya, jadi di Grafana bisa lompat dua arah:

| Dari | Ke | Cara |
|---|---|---|
| Log (Loki) | Trace (Tempo) | baris log → field `traceId` → link **Lihat trace di Tempo** |
| Trace (Tempo) | Log (Loki) | span → tombol **Logs for this span** → `{env="dev"} \| traceId="..."` |
| `correlationId` (gateway/klien) | Trace | TraceQL `{ span.correlation.id = "<id>" }` (atribut span dari `CorrelationIdFilter`) |

> Padanan di laptop: service `tempo` & `alloy` di Docker Compose ([`observability-docker-compose.md`](observability-docker-compose.md)), aplikasi mengirim span ke
> `http://alloy:4318/v1/traces`. Di dev server Alloy native listen di IP `docker0` → endpoint `http://host.docker.internal:4318/v1/traces`.

### 7.1 Install & konfigurasi

```bash
sudo apt-get install -y tempo
```

> Sama seperti Loki, paket `tempo` **langsung start** dengan config bawaan yang listen di **`0.0.0.0`** (`3200`, `4317`,
> `9095`) dan menyimpan data di `/var/tempo`. Pasang config repo segera.

*(laptop)* kirim file: `scp -P <DEV_PORT> -i ~/.ssh/belajar-sesi12-deploy observability/tempo/tempo-dev-server.yaml
observability/alloy/config-dev-server.alloy observability/grafana/dev-server/datasources/*-dev-server.yml
observability/prometheus/prometheus-dev-server.yml <DEV_USERNAME>@<DEV_HOST>:/tmp/`

Di server:

```bash
# Tempo: localhost-only, storage lokal /var/lib/tempo, retensi 15 hari
sudo cp -p /etc/tempo/config.yml /etc/tempo/config.yml.bak-$(date +%Y%m%d%H%M)
sudo install -d -o tempo -g nogroup -m 750 /var/lib/tempo
sudo install -m 644 /tmp/tempo-dev-server.yaml /etc/tempo/config.yml
sudo systemctl restart tempo && sudo rm -rf /var/tempo          # sisa data config bawaan

# Alloy: receiver OTLP di 172.17.0.1:4318 -> harus start SETELAH Docker membuat docker0
sudo install -m 644 /tmp/config-dev-server.alloy /etc/alloy/config.alloy
sudo install -d /etc/systemd/system/alloy.service.d
printf '[Unit]\nAfter=docker.service\nWants=docker.service\n' | sudo tee /etc/systemd/system/alloy.service.d/after-docker.conf
sudo systemctl daemon-reload && sudo systemctl restart alloy

# Prometheus (job tempo) & Grafana (datasource Tempo + link traceId di Loki)
sudo install -m 644 /tmp/prometheus-dev-server.yml /etc/prometheus/prometheus.yml && sudo systemctl reload prometheus
sudo install -m 640 -o root -g grafana /tmp/loki-dev-server.yml  /etc/grafana/provisioning/datasources/loki.yml
sudo install -m 640 -o root -g grafana /tmp/tempo-dev-server.yml /etc/grafana/provisioning/datasources/tempo.yml
sudo systemctl restart grafana-server
```

| File di repo | Di server | Isi |
|---|---|---|
| [`observability/tempo/tempo-dev-server.yaml`](../observability/tempo/tempo-dev-server.yaml) | `/etc/tempo/config.yml` | `127.0.0.1:3200` (HTTP), `:4317` (OTLP gRPC), `:9097` (gRPC internal); semua path di `/var/lib/tempo`; retensi 360 jam (Tempo 3: di `backend_scheduler`/`backend_worker`) |
| [`observability/alloy/config-dev-server.alloy`](../observability/alloy/config-dev-server.alloy) | `/etc/alloy/config.alloy` | + `otelcol.receiver.otlp` (`172.17.0.1:4318`) → batch → Tempo; `traceId`/`spanId` log → structured metadata Loki |
| [`.../datasources/tempo-dev-server.yml`](../observability/grafana/dev-server/datasources/tempo-dev-server.yml) | `/etc/grafana/provisioning/datasources/tempo.yml` | datasource `Tempo` (uid `tempo`), trace → log Loki (`$${__trace.traceId}`, [7.4](#74-link-log--trace-kosong-escape--datasource-grafana)) |
| [`.../datasources/loki-dev-server.yml`](../observability/grafana/dev-server/datasources/loki-dev-server.yml) | `/etc/grafana/provisioning/datasources/loki.yml` | + derived field `traceId` → Tempo (`$${__value.raw}`, [7.4](#74-link-log--trace-kosong-escape--datasource-grafana)) |

### 7.2 Aplikasi: aktifkan export span (variable environment `development`)

```bash
gh variable set OTLP_TRACING_ENABLED  --repo $REPO --env development --body "true"
gh variable set OTLP_TRACING_ENDPOINT --repo $REPO --env development --body "http://host.docker.internal:4318/v1/traces"
gh variable set TRACING_SAMPLING      --repo $REPO --env development --body "1.0"   # dev: semua request ditrace
```

Berlaku setelah deploy berikutnya ([deploy-dev-server.md langkah 6](deploy-dev-server.md#6-deploy)). Default (lokal/CI/production
tanpa variable): `OTLP_TRACING_ENABLED=false` → span **tidak** dikirim, `traceId` tetap ada di log; sampling 10%.

### 7.3 Verifikasi

```bash
systemctl is-active tempo alloy                                  # active active
ss -ltn | grep -E ':(3200|4317|4318|9097) '                      # 127.0.0.1 & 172.17.0.1:4318 saja
curl -s 127.0.0.1:3200/ready                                     # ready
docker exec sesi12-api-1 printenv OTLP_TRACING_ENABLED           # true
curl -s 127.0.0.1:12345/metrics | grep -E '^otelcol_(receiver_accepted|exporter_sent|exporter_send_failed)_spans'
```

Satu request end-to-end *(laptop → server)*:

```bash
CID=trace-$(date +%s); curl -s -o /dev/null -H "X-Correlation-Id: $CID" http://<DEV_HOST>:8080/api/books; echo $CID
# di server: traceId dari log, lalu trace-nya di Tempo
TID=$(docker logs sesi12-api-1 2>&1 | grep "\"correlationId\":\"$CID\"" | tail -1 | jq -r .traceId)
curl -s 127.0.0.1:3200/api/v2/traces/$TID | jq '[.trace.resourceSpans[].scopeSpans[].spans[].name]'   # ["http get /api/books"]
```

Di Grafana *Explore* → **Tempo** → TraceQL `{ resource.service.name = "book-service" }` atau
`{ span.correlation.id = "<CID>" }` → buka trace → **Logs for this span**. Query log yang terbuka kosong
(`traceId=""`)? → [langkah 7.4](#74-link-log--trace-kosong-escape--datasource-grafana).

Catatan:

* Span baru bisa dicari (*Search*/TraceQL) setelah ± 30–60 detik; buka langsung per `traceId` bisa seketika.
* Trace berisi span HTTP server (`http get /api/books`, status, durasi, `correlation.id`). Query JDBC belum di-instrument.
* Gateway nginx tidak membuat span; `X-Correlation-Id` dari gateway menghubungkan access log gateway dengan trace.
* Trace tidak muncul → [runbook: tabel diagnosa cepat](troubleshooting.md#1-tabel-diagnosa-cepat) (baris *Trace tidak muncul di Tempo*).

### 7.4 Link log ↔ trace kosong: escape `$${...}` (datasource Grafana)

**Gejala:** klik `traceId` di log Loki, link `correlationId`, atau **Logs for this span** di Tempo membuka query
kosong (`{env="dev"} | traceId=""`). Health datasource tetap **OK**, jadi masalah ini tidak terlihat di halaman datasource.

**Penyebab:** saat provisioning, Grafana mengganti setiap `${NAMA}` di file `provisioning/datasources/*.yml` dengan
**environment variable**. `${__value.raw}` & `${__trace.traceId}` (variable Grafana) tidak ada di environment, jadi
berubah menjadi string kosong sebelum disimpan.

**Perbaikan:** tulis `$${...}` di file provisioning (escape `$`); Grafana menyimpannya sebagai `${...}`. File di repo sudah
memakainya ([`loki-dev-server.yml`](../observability/grafana/dev-server/datasources/loki-dev-server.yml),
[`tempo-dev-server.yml`](../observability/grafana/dev-server/datasources/tempo-dev-server.yml)):

```yaml
url: '{env="dev"} | correlationId="$${__value.raw}"'   # loki: derived field correlationId
url: '$${__value.raw}'                                 # loki: derived field traceId -> Tempo
query: '{env="dev"} | traceId="$${__trace.traceId}"'   # tempo: tracesToLogsV2
```

Terapkan ulang di server (dengan backup):

```bash
# dari laptop
scp -P <SSH_PORT> observability/grafana/dev-server/datasources/{loki,tempo}-dev-server.yml <SSH_USER>@<DEV_HOST>:/tmp/

# di server
D=/etc/grafana/provisioning/datasources; TS=$(date +%Y%m%d%H%M)
for n in loki tempo; do
  sudo cp -p $D/$n.yml /root/grafana-ds-$n.yml.bak-$TS
  sudo install -m 640 -o root -g grafana /tmp/$n-dev-server.yml $D/$n.yml
done
sudo systemctl restart grafana-server
curl -s 127.0.0.1:3000/api/health          # "database": "ok"
```

Verifikasi nilai yang **tersimpan**, tanpa password admin (membaca database Grafana read-only; `sqlite3` tidak terpasang):

```bash
sudo python3 -c '
import sqlite3, json
c = sqlite3.connect("file:/var/lib/grafana/grafana.db?mode=ro", uri=True)
for uid, j in c.execute("select uid, json_data from data_source where uid in (\"loki\", \"tempo\")"):
    d = json.loads(j)
    for f in d.get("derivedFields", []): print(uid, f["name"], "->", f["url"])
    if "tracesToLogsV2" in d: print(uid, "tracesToLogsV2 ->", d["tracesToLogsV2"]["query"])
'
# loki correlationId -> {env="dev"} | correlationId="${__value.raw}"
# loki traceId -> ${__value.raw}
# tempo tracesToLogsV2 -> {env="dev"} | traceId="${__trace.traceId}"
```

Dengan password admin, cara lain: `curl -s -u admin:<pw> 127.0.0.1:3000/api/datasources/uid/tempo | jq .jsonData.tracesToLogsV2.query`.
Rollback: salin kembali `/root/grafana-ds-<loki|tempo>.yml.bak-<TS>` ke `$D/<loki|tempo>.yml`, lalu restart `grafana-server`.

> Diterapkan di dev server 12/12/2026 (sebelumnya ketiga link kosong). Grafana Compose lokal memakai escape yang sama
> ([`observability-docker-compose.md`](observability-docker-compose.md); bukti: [evidence Grafana stack](evidence/grafana-stack-evidence.md)).

## 8. Padanan dengan Grafana stack Docker Compose

Komponen & config di dokumen ini punya pasangan untuk Docker Compose di laptop ([`observability-docker-compose.md`](observability-docker-compose.md)):

| Komponen | Dev server (native, dokumen ini) | Laptop (Docker Compose) |
|---|---|---|
| Prometheus | [`prometheus-dev-server.yml`](../observability/prometheus/prometheus-dev-server.yml) → `/etc/prometheus/prometheus.yml` | [`prometheus.yml`](../observability/prometheus/prometheus.yml) (service `prometheus`) |
| Loki | [`loki-dev-server.yaml`](../observability/loki/loki-dev-server.yaml) → `/etc/loki/config.yml` | [`loki-compose.yaml`](../observability/loki/loki-compose.yaml) (service `loki`) |
| Tempo | [`tempo-dev-server.yaml`](../observability/tempo/tempo-dev-server.yaml) → `/etc/tempo/config.yml` | [`tempo-compose.yaml`](../observability/tempo/tempo-compose.yaml) (service `tempo`) |
| Alloy | [`config-dev-server.alloy`](../observability/alloy/config-dev-server.alloy) → `/etc/alloy/config.alloy` | [`config-compose.alloy`](../observability/alloy/config-compose.alloy) (service `alloy`) |
| Datasource Grafana | [`grafana/dev-server/datasources/`](../observability/grafana/dev-server/datasources) → `/etc/grafana/provisioning/datasources/` | [`grafana/provisioning/datasources/`](../observability/grafana/provisioning/datasources) (di-mount ke service `grafana`) |
| Dashboard | [`book-service.json`](../observability/grafana/dashboards/book-service.json) (sama) | [`book-service.json`](../observability/grafana/dashboards/book-service.json) (sama) |

| | Dev server | Laptop |
|---|---|---|
| Listen | `127.0.0.1` (receiver OTLP Alloy: `172.17.0.1:4318`) | dalam network Compose; di host di-publish ke `127.0.0.1` |
| Endpoint span aplikasi | `http://host.docker.internal:4318/v1/traces` | `http://alloy:4318/v1/traces` |
| Label log `env` | `dev` | `local` |
| Retensi Loki/Tempo | 15 hari | 3 hari |
| Akses Grafana | SSH tunnel → http://localhost:13000 | http://localhost:3000 |
| User Alloy | `alloy` (grup `docker`) | root di container (mount `docker.sock` read-only) |

Ubah salah satu config? Ubah pasangannya juga bila perubahan berlaku untuk keduanya (mis. label atau stage
`loki.process` di Alloy), agar query di laptop & dev server tetap sama (selain label `env`).

