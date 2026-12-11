# Kasus: Health DOWN karena PostgreSQL mati

Simulasi skenario troubleshooting (slide 19) pada stack Compose lokal, 11/12/2026 07:06 WIB.

## 1. Kondisi normal
```
$ curl -s -w " HTTP %{http_code} (%{time_total}s)" localhost:8081/actuator/health/readiness
{"components":{"db":{"details":{"database":"PostgreSQL","validationQuery":"isValid()"},"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"} HTTP 200 (0.016937s)
```

## 2. Inject failure: matikan database
```
$ docker compose stop db
 Container sesi12-db-1 Stopped 
$ curl -s -w " HTTP %{http_code} (%{time_total}s)" localhost:8081/actuator/health/readiness
{"components":{"db":{"details":{"error":"org.springframework.jdbc.CannotGetJdbcConnectionException: Failed to obtain JDBC Connection"},"status":"DOWN"},"readinessState":{"status":"UP"}},"status":"DOWN"} HTTP 503 (3.037904s)
$ curl -s -w " HTTP %{http_code} (%{time_total}s)" localhost:8081/actuator/health/liveness
{"status":"UP"} HTTP 200 (0.007512s)
$ curl -s -w " HTTP %{http_code} (%{time_total}s)" localhost:8080/api/books -H X-Correlation-Id: dbdown01
{"timestamp":"2026-12-11T00:06:28.329Z","status":500,"error":"Internal Server Error","path":"/api/books"} HTTP 500 (3.012408s)
```

Log aplikasi untuk request `dbdown01` (`docker compose logs api | grep dbdown01`, diringkas):
```
WARN error correlationId=dbdown01 | HHH000247: ErrorCode: 0, SQLState: 08001
WARN error correlationId=dbdown01 | BookHikariPool - Connection is not available, request timed out after 3001ms (total=0, active=0, idle=0, waiting=1)
WARN error correlationId=dbdown01 | HHH000247: ErrorCode: 0, SQLState: 08001
WARN error correlationId=dbdown01 | BookHikariPool - Connection is not available, request timed out after 3001ms (total=0, active=0, idle=0, waiting=1)
INFO CorrelationIdFilter correlationId=dbdown01 | GET /api/books -> 500 (3006 ms)
```

## 3. Perbaikan: nyalakan kembali database
```
$ docker compose start db
 Container sesi12-db-1 Started 
$ curl -s -w " HTTP %{http_code} (%{time_total}s)" localhost:8081/actuator/health/readiness
{"components":{"db":{"details":{"database":"PostgreSQL","validationQuery":"isValid()"},"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"} HTTP 200 (0.004926s)
```

## Analisis

| Gejala | Cek dengan | Penyebab | Perbaikan |
|---|---|---|---|
| `/actuator/health/readiness` → `DOWN` (HTTP 503), API → 500 | `curl /actuator/health`, `docker compose ps`, `docker compose logs api \| grep <correlationId>` | Container `db` berhenti → HikariCP tidak mendapat koneksi (`Connection is not available`) | `docker compose start db`; `depends_on: condition: service_healthy` + `restart: unless-stopped` |

* **Liveness tetap `UP`** → proses JVM sehat, jadi orkestrator **tidak** me-restart container
  (restart tidak menolong karena masalahnya di DB). Karena itu `db` hanya masuk grup `readiness`
  (`management.endpoint.health.group.readiness.include: readinessState, db`).
* **Readiness `DOWN`** → load balancer/orkestrator berhenti mengirim traffic ke instance ini sampai DB pulih.
* **Pelajaran dari percobaan pertama:** dengan default HikariCP `connection-timeout` = 30 detik,
  `/actuator/health/readiness` dan setiap request ikut **menggantung ~30 detik** (curl timeout,
  gateway membalas `504 Gateway Time-out` karena `proxy_read_timeout 5s`). Setelah
  `spring.datasource.hikari.connection-timeout=3000`, aplikasi **gagal cepat**: readiness `DOWN`
  dalam ±3 detik dan request mendapat `500` yang jelas di log dengan `correlationId`.
