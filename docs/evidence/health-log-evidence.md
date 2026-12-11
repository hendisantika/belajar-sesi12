# Evidence Sesi 12 — Health, Metrics & Log

Diambil: 11/12/2026 07:06 WIB dari `docker compose up -d --build` (Docker 29.10.1).

## 1. Status container (`docker compose ps`)
```
SERVICE      IMAGE                    STATUS
api          book-service:local       Up 28 seconds (healthy)
db           postgres:17-alpine       Up 33 seconds (healthy)
gateway      nginx:1.29-alpine        Up 17 seconds (healthy)
grafana      grafana/grafana:12.1.1   Up 27 seconds
prometheus   prom/prometheus:v3.5.0   Up 28 seconds
```

## 2. Image runtime: ukuran, user non-root, health status
```
$ docker image ls book-service:local
REPOSITORY:TAG       SIZE
book-service:local   439MB
$ docker run --rm --entrypoint id book-service:local
uid=101(app) gid=102(app) groups=102(app)
$ docker inspect --format '{{.State.Health.Status}}' <api>
healthy
```

## 3. Health endpoint
```
$ curl -s localhost:8081/actuator/health
{"components":{"db":{"details":{"database":"PostgreSQL","validationQuery":"isValid()"},"status":"UP"},"diskSpace":{"details":{"total":269426429952,"free":202822356992,"threshold":10485760,"path":"/app/.","exists":true},"status":"UP"},"livenessState":{"status":"UP"},"ping":{"status":"UP"},"readinessState":{"status":"UP"},"ssl":{"details":{"expiringChains":[],"invalidChains":[],"validChains":[]},"status":"UP"}},"groups":["liveness","readiness"],"status":"UP"}
$ curl -s localhost:8081/actuator/health/liveness
{"status":"UP"}
$ curl -s localhost:8081/actuator/health/readiness
{"components":{"db":{"details":{"database":"PostgreSQL","validationQuery":"isValid()"},"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}
$ curl -s localhost:8080/health   # gateway
{"status":"UP","service":"gateway"}
$ curl -s -o /dev/null -w '%{http_code}' localhost:8081/actuator/env   # endpoint sensitif tidak diekspos
404
```

## 4. Flyway migration (`flyway_schema_history`)
```
 installed_rank |     version     |           description            |                         script                         | success 
----------------+-----------------+----------------------------------+--------------------------------------------------------+---------
              1 | 1.11122026.0645 | create book and tag table        | V1_11122026_0645__create_book_and_tag_table.sql        | t
              2 | 2.11122026.0646 | add audit columns and name index | V2_11122026_0646__add_audit_columns_and_name_index.sql | t
              3 | 3.11122026.0647 | insert sample books              | V3_11122026_0647__insert_sample_books.sql              | t
(3 rows)

```

## 5. Telusuri satu request lintas layanan via `correlationId`

Request lewat gateway (nginx) → book-service → PostgreSQL:
```
$ curl -si -X POST localhost:8080/api/books -H 'X-Correlation-Id: 7f3a91' -H 'Content-Type: application/json' -d '{"name":"Boruto","description":"Next generation","tags":["manga","ninja"]}'
HTTP/1.1 201 
X-Correlation-Id: 7f3a91
{"name":"Boruto","description":"Next generation","tags":["manga","ninja"],"createdAt":"2026-12-11T00:06:16.246530Z","id":52,"updatedAt":"2026-12-11T00:06:16.246553Z"}

$ curl -si localhost:8080/api/books/999999   # tanpa header -> gateway membuat correlationId ($request_id)
HTTP/1.1 404 
X-Correlation-Id: 6a438825cda68de31db521bfe14569e8
```

Cari di log semua service: `docker compose logs gateway api | grep 7f3a91`
```
{"service":"gateway","time":"2026-12-11T00:06:16+00:00","level":"INFO","correlationId":"7f3a91","method":"POST","uri":"/api/books","status":201,"requestTimeSec":0.027,"upstream":"172.25.0.3:8080","upstreamTimeSec":"0.028"}
{"@timestamp":"2026-12-11T00:06:16.253394967Z","log":{"level":"INFO","logger":"com.hendisantika.springbootrestapipostgresql.controller.BookRestController"},"process":{"pid":1,"thread":{"name":"http-nio-8080-exec-6"}},"service":{"name":"book-service","version":"0.0.1-SNAPSHOT","environment":"docker"},"message":"Book created id=52 name=Boruto","correlationId":"7f3a91","traceId":"6b1b3e7897abd47fb9b657e4fe884cb2","spanId":"b9b657e4fe884cb2","ecs":{"version":"8.11"}}
{"@timestamp":"2026-12-11T00:06:16.254774800Z","log":{"level":"INFO","logger":"com.hendisantika.springbootrestapipostgresql.config.CorrelationIdFilter"},"process":{"pid":1,"thread":{"name":"http-nio-8080-exec-6"}},"service":{"name":"book-service","version":"0.0.1-SNAPSHOT","environment":"docker"},"message":"POST /api/books -> 201 (26 ms)","correlationId":"7f3a91","ecs":{"version":"8.11"}}
```

Contoh satu baris log JSON (ECS) dari book-service, diformat:
```json
{
    "@timestamp": "2026-12-11T00:06:16.253394967Z",
    "log": {
        "level": "INFO",
        "logger": "com.hendisantika.springbootrestapipostgresql.controller.BookRestController"
    },
    "process": {
        "pid": 1,
        "thread": {
            "name": "http-nio-8080-exec-6"
        }
    },
    "service": {
        "name": "book-service",
        "version": "0.0.1-SNAPSHOT",
        "environment": "docker"
    },
    "message": "Book created id=52 name=Boruto",
    "correlationId": "7f3a91",
    "traceId": "6b1b3e7897abd47fb9b657e4fe884cb2",
    "spanId": "b9b657e4fe884cb2",
    "ecs": {
        "version": "8.11"
    }
}
```

## 6. Metrics Prometheus
```
$ curl -s localhost:8081/actuator/prometheus | grep -E '^(books_|hikaricp_connections_active|jvm_memory_max_bytes.*heap)'
books_added_total{application="book-service"} 1.0
books_removed_total{application="book-service"} 0.0
hikaricp_connections_active{application="book-service",pool="BookHikariPool"} 0.0
jvm_memory_max_bytes{application="book-service",area="heap",id="Eden Space"} 1.0747904E8
jvm_memory_max_bytes{application="book-service",area="heap",id="Survivor Space"} 1.3369344E7
jvm_memory_max_bytes{application="book-service",area="heap",id="Tenured Gen"} 2.68435456E8

$ curl -s localhost:9090/api/v1/targets   # target scrape
book-service http://api:8080/actuator/prometheus up

$ curl -s localhost:9090/api/v1/rules   # alert rules
BookServiceDown inactive
BookServiceHighErrorRate inactive
BookServiceHighLatencyP95 inactive
BookServiceDbPoolExhausted inactive

$ curl -s localhost:3000/api/health   # Grafana
{"database":"ok","version":"12.1.1","commit":"df5de8219b41d1e639e003bf5f3a85913761d167"}
```
