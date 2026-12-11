# Vulnerability Scan (Trivy) — Temuan & Perbaikan

Scanner: Trivy 0.77.0, filter `--severity HIGH,CRITICAL --ignore-unfixed` (sama dengan gate di CI).

## 1. Sebelum perbaikan (`book-service:local`, base `eclipse-temurin:25-jre-alpine`)

```
$ trivy image --severity HIGH,CRITICAL --ignore-unfixed book-service:local
```

| Package | CVE | Severity | Installed | Fixed | Judul |
|---|---|---|---|---|---|
| busybox | CVE-2026-140044 | HIGH | 1.37.0-r31 | 1.37.0-r32 | busybox: BusyBox: Information disclosure via unconfigured HTTP daemon document root |
| busybox-binsh | CVE-2026-140044 | HIGH | 1.37.0-r31 | 1.37.0-r32 | busybox: BusyBox: Information disclosure via unconfigured HTTP daemon document root |
| libcrypto3 | CVE-2026-107494 | HIGH | 3.5.9-r1 | 3.5.10-r0 | openssl: OpenSSL: Denial of Service via unbounded QUIC frame queueing |
| libcrypto3 | CVE-2026-124709 | HIGH | 3.5.9-r1 | 3.5.9-r2 | openssl: openssl: Denial of Service via memory leak in QUIC stream handling |
| libssl3 | CVE-2026-107494 | HIGH | 3.5.9-r1 | 3.5.10-r0 | openssl: OpenSSL: Denial of Service via unbounded QUIC frame queueing |
| libssl3 | CVE-2026-124709 | HIGH | 3.5.9-r1 | 3.5.9-r2 | openssl: openssl: Denial of Service via memory leak in QUIC stream handling |
| openssl | CVE-2026-107494 | HIGH | 3.5.9-r1 | 3.5.10-r0 | openssl: OpenSSL: Denial of Service via unbounded QUIC frame queueing |
| openssl | CVE-2026-124709 | HIGH | 3.5.9-r1 | 3.5.9-r2 | openssl: openssl: Denial of Service via memory leak in QUIC stream handling |
| ssl_client | CVE-2026-140044 | HIGH | 1.37.0-r31 | 1.37.0-r32 | busybox: BusyBox: Information disclosure via unconfigured HTTP daemon document root |

Total: **9 temuan HIGH** di paket OS Alpine; **0** temuan di `app/app.jar` (dependency Java).

## 2. Tafsir satu finding

**`CVE-2026-107494` — openssl: OpenSSL: Denial of Service via unbounded QUIC frame queueing**

| Pertanyaan | Jawaban |
|---|---|
| Paket & versi terpasang | `openssl` (juga `libssl3`, `libcrypto3`) versi `3.5.9-r1`, berasal dari **base image** Alpine, bukan dari kode kita |
| Severity | HIGH — dampak *Denial of Service* |
| Apakah terpakai? | Kerentanan ada di jalur **QUIC** OpenSSL. Aplikasi Java memakai TLS dari JDK (JSSE), bukan OpenSSL; tapi paket tetap ada di image, dipakai tool OS (`wget`/`ssl_client`) → tetap diperbaiki, bukan diabaikan |
| Perbaikan tersedia? | Ya, versi `3.5.10-r0` sudah ada di repository Alpine |
| Tindakan | Tambah `apk upgrade --no-cache` di runtime stage Dockerfile, rebuild, scan ulang. Jangka panjang: Dependabot (ecosystem `docker`) menaikkan tag base image |
| Jika belum ada fix | Catat risiko di `.trivyignore` (CVE + alasan + tanggal review), bukan mematikan gate |

## 3. Setelah perbaikan

```dockerfile
RUN apk upgrade --no-cache \
 && addgroup -S app && adduser -S app -G app
```

```
$ trivy image --severity HIGH,CRITICAL --ignore-unfixed --exit-code 1 book-service:local
┌────────────────────────────────────┬────────┬─────────────────┐
│               Target               │  Type  │ Vulnerabilities │
├────────────────────────────────────┼────────┼─────────────────┤
│ book-service:local (alpine 3.24.4) │ alpine │        0        │
├────────────────────────────────────┼────────┼─────────────────┤
│ app/app.jar                        │  jar   │        0        │
└────────────────────────────────────┴────────┴─────────────────┘
exit code 0  -> gate lolos, image boleh di-push
```

## 4. SCA dependency Maven (`pom.xml`)

```
$ trivy fs --scanners vuln --severity HIGH,CRITICAL pom.xml   # ~/.m2 di-mount agar tidak kena rate-limit Maven Central
pom.xml   pom   0
```

> Catatan: tanpa cache `~/.m2`, Trivy mengunduh POM dari Maven Central dan bisa kena `429 Too Many Requests`. Di CI, SCA dijalankan **setelah** `mvn verify` dengan `~/.m2` di-mount ke container Trivy.
