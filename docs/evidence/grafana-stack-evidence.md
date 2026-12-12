# Evidence Sesi 12 — Grafana Stack via Docker Compose (Loki, Tempo, Alloy, Grafana)

Diambil: 12/12/2026 09:12 WIB dengan `./scripts/collect-grafana-stack-evidence.sh` dari stack Compose profile
`observability` (Docker 29.10.1). Panduan instalasi:
[`observability-docker-compose.md`](../observability-docker-compose.md).

## 1. Container Grafana stack
```
SERVICE      IMAGE                     STATUS
alloy        grafana/alloy:v1.22.1     Up 5 hours
grafana      grafana/grafana:13.3.2    Up About a minute
loki         grafana/loki:3.7.11       Up 5 hours
prometheus   prom/prometheus:v3.16.0   Up 24 hours
tempo        grafana/tempo:3.1.2       Up 5 hours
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
loki_write_sent_entries_total 5040
otelcol_exporter_sent_spans_total 360
otelcol_receiver_accepted_spans_total 360
```

## 3. Aplikasi mengirim span ke Alloy
```
$ docker compose exec api printenv OTLP_TRACING_ENABLED OTLP_TRACING_ENDPOINT
true
http://alloy:4318/v1/traces
```

## 4. Log di Loki: satu request lintas gateway & api

Request: `curl -H 'X-Correlation-Id: grafana-stack-1797041517' localhost:8080/api/books?name=naru`
```
$ curl -s localhost:3100/loki/api/v1/label/service/values
["api","gateway"]

# LogQL: {env="local"} | correlationId="grafana-stack-1797041517"
api level=INFO traceId=34e775bfbfdb54cd171b1eba9823e9ad | GET /api/books -> 200 (11 ms)
gateway level=INFO traceId=- | GET /api/books?name=naru 200
```

## 5. Trace di Tempo
```
# traceId dari log api: 34e775bfbfdb54cd171b1eba9823e9ad
$ curl -s localhost:3200/api/v2/traces/34e775bfbfdb54cd171b1eba9823e9ad
service=book-service span="http get /api/books" correlation.id=grafana-stack-1797041517 status=200 uri=/api/books

# TraceQL: { span.correlation.id = "grafana-stack-1797041517" }
traceID=34e775bfbfdb54cd171b1eba9823e9ad root=book-service "http get /api/books" 12ms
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

# Dashboard
Sesi 12 / Book Service - Sesi 12
```

## 7. Prometheus: target scrape
```
book-service http://api:8080/actuator/prometheus up
```

## Kesimpulan

* Log `gateway` & `api` untuk satu request (`correlationId=grafana-stack-1797041517`) terkumpul di Loki lewat Alloy (label `env="local"`).
* `traceId` di log `api` membuka trace yang sama di Tempo; TraceQL `span.correlation.id` menemukan trace dari `correlationId`.
* Grafana: datasource Loki → Tempo (`traceId`) & Tempo → Loki (*Logs for this span*) terpasang lewat provisioning.
* Masalah: [runbook bagian 5](../troubleshooting.md#5-grafana-stack-lokal-docker-compose).
