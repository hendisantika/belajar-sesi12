# Deploy ke Dev Server (PostgreSQL terinstall di host)

Dev server memakai **PostgreSQL 19 native** (paket Ubuntu, service `postgresql`), bukan container `db`.
Container `api` menjangkaunya lewat `host.docker.internal` (= IP bridge `docker0`, `172.17.0.1`).

```
 internet ─► :8080 gateway ─► api ──(host.docker.internal:5432)──► PostgreSQL 19 di host
                               │                                    listen: localhost, 172.17.0.1
                               └── network sesi12_backend (172.16.0.0/12)   pg_hba: 172.16.0.0/12
```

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

## 3. Uji dari dalam network Docker (sebelum deploy)

```bash
docker run --rm --add-host host.docker.internal:host-gateway \
  -e PGPASSWORD='<PASSWORD_KUAT>' postgres:19-alpine3.24 \
  psql -h host.docker.internal -U book_app -d book_db -c 'select current_user, inet_client_addr();'
```

Harus menampilkan `book_app` dan IP client `172.x.x.x`. Bila `connection refused` → cek langkah 2 (`ss -ltn`);
bila `no pg_hba.conf entry` → cek baris `pg_hba.conf`; bila *timeout* → firewall host memblokir dari bridge Docker.

## 4. `.env` di `/opt/book-service`

```dotenv
COMPOSE_PROFILES=
DB_URL=jdbc:postgresql://host.docker.internal:5432/book_db
DB_NAME=book_db
DB_USER=book_app
DB_PASS=<PASSWORD_KUAT>
```

`COMPOSE_PROFILES` **kosong** → service `db` tidak dijalankan. `DB_HOST_PORT` tidak dipakai lagi.

Bersihkan sisa container/volume `db` dari percobaan deploy sebelumnya (data kosong, aman dihapus):

```bash
docker rm -f sesi12-db-1 2>/dev/null; docker volume rm sesi12_pgdata 2>/dev/null; true
```

## 5. Deploy

Jalankan workflow (*Actions → CI/CD → Run workflow*, atau push ke `main`). Verifikasi di server:

```bash
cd /opt/book-service && docker compose ps
curl -s localhost:8081/actuator/health/readiness      # db UP
sudo -u postgres psql -d book_db -c 'select version, script, success from flyway_schema_history;'
```
