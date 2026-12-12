# Evidence Sesi 12 — Grafana Stack via Docker Compose (Loki, Tempo, Alloy, Grafana)

Diambil: 12/12/2026 12:37 WIB dengan `./scripts/collect-grafana-stack-evidence.sh` dari stack Compose profile
`observability` (Docker 29.10.1). Panduan instalasi:
[`observability-docker-compose.md`](../observability-docker-compose.md).

## 1. Container Grafana stack
```
SERVICE      IMAGE                     STATUS
alloy        grafana/alloy:v1.22.1     Up 8 hours
grafana      grafana/grafana:13.3.2    Up 3 hours
loki         grafana/loki:3.7.11       Up 8 hours
prometheus   prom/prometheus:v3.16.0   Up 28 hours
tempo        grafana/tempo:3.1.2       Up 8 hours
```

## 2. Ready & komponen Alloy
```
$ curl -s localhost:3100/ready
ready

$ curl -s localhost:3200/ready
ready

$ curl -s localhost:12345/-/ready
Alloy is ready.


$ curl -s localhost:12345/api/v0/web/components | jq -r '.[] | "\(.localID) \(.health.state)"'
discovery.docker.sesi12 healthy
discovery.relabel.sesi12 healthy
loki.process.sesi12 healthy
loki.source.docker.sesi12 healthy
loki.write.local healthy
otelcol.exporter.otlp.tempo healthy
otelcol.processor.batch.app healthy
otelcol.receiver.otlp.app healthy

$ curl -s localhost:12345/metrics   # total log & span yang dikirim Alloy
loki_write_dropped_entries_total 0
loki_write_sent_entries_total 6362
otelcol_exporter_sent_spans_total 2403
otelcol_receiver_accepted_spans_total 2403
```

## 3. Aplikasi mengirim span ke Alloy
```
$ docker compose exec api printenv OTLP_TRACING_ENABLED OTLP_TRACING_ENDPOINT
true
http://alloy:4318/v1/traces
```

## 4. Log di Loki: satu request lintas gateway & api

Request: `curl -H 'X-Correlation-Id: grafana-stack-1797053786' localhost:8080/api/books?name=naru`
```
$ curl -s localhost:3100/loki/api/v1/label/service/values
["api","gateway"]

# LogQL: {env="local"} | correlationId="grafana-stack-1797053786"
api level=INFO traceId=44b068f8282c31ddede6600a0c6f2cc1 | GET /api/books -> 200 (34 ms)
gateway level=INFO traceId=- | GET /api/books?name=naru 200
```

## 5. Trace di Tempo
```
# traceId dari log api: 44b068f8282c31ddede6600a0c6f2cc1
$ curl -s localhost:3200/api/v2/traces/44b068f8282c31ddede6600a0c6f2cc1
service=book-service span="http get /api/books" correlation.id=grafana-stack-1797053786 status=200 uri=/api/books

# TraceQL: { span.correlation.id = "grafana-stack-1797053786" }
traceID=44b068f8282c31ddede6600a0c6f2cc1 root=book-service "http get /api/books" 35ms
```

## 6. Grafana: datasource & korelasi log ↔ trace
```
prometheus {"status":"OK","message":"Successfully queried the Prometheus API."}
loki       {"status":"OK","message":"Data source successfully connected."}
tempo      {"status":"OK","message":"Data source is working"}

# Loki derived fields (log -> trace / log -> log)
correlationId -> loki: {env="local"} | correlationId="${__value.raw}"
traceId -> tempo: ${__value.raw}

# Tempo tracesToLogsV2 (trace -> log)
datasource=loki query={env="local"} | traceId="${__trace.traceId}"

# Cek: link log <-> trace tidak kosong (escape $${...} di file provisioning)
OK: 3/3 link berisi variable Grafana ${__...}

# Dashboard
Sesi 12 / Book Service - Sesi 12
```

Sumber di file provisioning (ditulis `$${...}` agar tidak diganti environment variable oleh Grafana):
```yaml
loki.yml:18:          url: '{env="local"} | correlationId="$${__value.raw}"'
loki.yml:25:          url: '$${__value.raw}'
tempo.yml:16:        query: '{env="local"} | traceId="$${__trace.traceId}"'
```

### 6.1 Perbaikan escape `$${...}` (sebelum → sesudah)

Provisioning Grafana mengganti `${NAMA}` di file datasource dengan environment variable. Sebelum perbaikan
([#75](https://github.com/hendisantika/belajar-sesi12/issues/75)) file memakai `${__value.raw}` / `${__trace.traceId}` tanpa escape,
sehingga nilai tersimpan kosong walau health datasource **OK**. Hasil saat pertama kali evidence ini diambil (12/12/2026 09:08 WIB):

| Link | Sebelum (tanpa escape) | Sesudah (`$${...}`) |
|---|---|---|
| Log → log (`correlationId`) | `{env="local"} \| correlationId=""` | `{env="local"} \| correlationId="${__value.raw}"` |
| Log → trace (`traceId`) | *(kosong)* | `${__value.raw}` |
| Trace → log (*Logs for this span*) | `{env="local"} \| traceId=""` | `{env="local"} \| traceId="${__trace.traceId}"` |

Dev server (native) diperbaiki dengan escape yang sama di file (`grafana/dev-server/datasources/`) pada 12/12/2026; nilai tersimpan
dibaca read-only dari `/var/lib/grafana/grafana.db` ([observability-dev 7.4](../observability-dev-server.md#74-link-log--trace-kosong-escape--datasource-grafana)):

```
loki correlationId -> {env="dev"} | correlationId="${__value.raw}"
loki traceId -> ${__value.raw}
tempo tracesToLogsV2 -> {env="dev"} | traceId="${__trace.traceId}"
```

## 7. Prometheus: target scrape
```
book-service http://api:8080/actuator/prometheus up
```

## Kesimpulan

* Log `gateway` & `api` untuk satu request (`correlationId=grafana-stack-1797053786`) terkumpul di Loki lewat Alloy (label `env="local"`).
* `traceId` di log `api` membuka trace yang sama di Tempo; TraceQL `span.correlation.id` menemukan trace dari `correlationId`.
* Grafana: datasource Loki → Tempo (`traceId`) & Tempo → Loki (*Logs for this span*) terpasang lewat provisioning; variable Grafana di file ditulis `$${...}` agar tidak kosong ([6.1](#61-perbaikan-escape--sebelum--sesudah)).
* Masalah: [runbook bagian 5](../troubleshooting.md#5-grafana-stack-lokal-docker-compose).
