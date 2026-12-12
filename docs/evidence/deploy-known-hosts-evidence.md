# Evidence: secret `DEPLOY_KNOWN_HOSTS` (host key SSH dev server)

Dibuat oleh `scripts/collect-known-hosts-evidence.sh` pada 13/12/2026 06:12 WIB. Host & port di-mask
(`<DEV_HOST>`, `<DEV_PORT>`). Public host key & fingerprint bukan rahasia; isi secret tidak bisa (dan tidak) dibaca.
Panduan: [deploy-dev 4.1](../deploy-dev-server.md#41-koneksi-ssh-deploy_known_hosts) ·
diagnosa: [runbook bagian 6](../troubleshooting.md#6-deploy-gagal-host-key-verification-failed-deploy_known_hosts) ·
ringkas: [README → CI/CD](../../README.md#cicd-github-actions).

## 1. Lokasi secret

Repo secret `DEPLOY_*` (nama & tanggal terakhir diubah, `gh secret list`):

```
DEPLOY_HOST 2026-12-11T01:16:47Z
DEPLOY_KNOWN_HOSTS 2026-12-11T01:18:42Z
DEPLOY_SSH_KEY 2026-12-11T01:19:12Z
DEPLOY_USER 2026-12-11T01:16:55Z
```

Secret environment `development`: `DB_PASS GRAFANA_ADMIN_PASSWORD` → **tidak ada** salinan `DEPLOY_KNOWN_HOSTS` di environment
(secret environment bernama sama akan menimpa repo secret).

## 2. Isi yang disimpan: hasil `ssh-keyscan`

Port SSH bukan 22 → entri `[<DEV_HOST>]:<DEV_PORT>`. Key dipotong agar ringkas:

```
[<DEV_HOST>]:<DEV_PORT> ecdsa-sha2-nistp256 AAAAE2VjZHNhLXNoYTItbmlzdHAyNTYAAAAIbmlz...
[<DEV_HOST>]:<DEV_PORT> ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJUia7oYq2UX+KJs...
[<DEV_HOST>]:<DEV_PORT> ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAABgQC5z/acDNII...
```

Perintah (dari laptop, di-pipe tanpa ditulis ke disk):

```bash
ssh-keyscan -p <DEV_PORT> <DEV_HOST> 2>/dev/null | gh secret set DEPLOY_KNOWN_HOSTS
```

## 3. Verifikasi fingerprint (sebelum menyimpan)

| Tipe | Dari jaringan (`ssh-keyscan \| ssh-keygen -lf -`) | Di server (`/etc/ssh/ssh_host_*_key.pub`) | Di `known_hosts` laptop |
|---|---|---|---|
| ECDSA | `SHA256:mcxRJL6qWAVPs0x2pJFwxRXyGlJlqGZsl3oDQmkSiNk` | sama | sama |
| ED25519 | `SHA256:hA0aaXeZ/XMazT0UA7z8cPREC8FMzafkwf2w686tuCo` | sama | sama |
| RSA | `SHA256:1w30Jf5rSUPXvuCTGWzQXVcmUp5VIDG1Krc+0pGDxOQ` | sama | sama |

Semua `sama` → isi `ssh-keyscan` dapat dipercaya (bukan key dari pihak di tengah jalan).

## 4. Simulasi runner: `ssh -o BatchMode=yes` dengan berbagai isi `known_hosts`

User dummy `nobody` → koneksi berhenti di cek host key atau autentikasi, **tidak login**. Laptop: `OpenSSH_10.3p1`;
hasil yang sama dicek dengan OpenSSH 9.6p1 (container `ubuntu:24.04` = versi runner `ubuntu-latest`).

| Isi `known_hosts` (= isi secret) | Hasil | Arti |
|---|---|---|
| hasil `ssh-keyscan` (benar) | `nobody@<DEV_HOST>: Permission denied (publickey).` | host key **lolos**; gagal hanya karena user dummy (di CI: login dengan `DEPLOY_SSH_KEY`) |
| kosong | `Host key verification failed.` | secret belum diisi |
| `<DEV_HOST>` saja (tanpa port) | `nobody@<DEV_HOST>: Permission denied (publickey).` | tetap **diterima**: OpenSSH mencocokkan nama host juga; format standar tetap `[<DEV_HOST>]:<DEV_PORT>` |
| entri port lain `[<DEV_HOST>]:2222` | `Host key verification failed.` | port SSH diganti tanpa memperbarui secret |
| key lain (palsu) | `WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED! … Host key verification failed.` | host key berbeda: reinstall / MITM → verifikasi dulu |

## 5. Dipakai pipeline

Run CI/CD sukses terakhir dengan job *Deploy (SSH)*: **#36** (commit `0a53f86`).

| Step | Hasil |
|---|---|
| Setup SSH | success |
| Copy compose & config ke server | success |
| Deploy image 36 (dockerhub) | success |

*Setup SSH* menulis secret ke `~/.ssh/known_hosts` runner; *Copy compose & config* adalah koneksi SSH pertama yang
memakainya → `success` berarti host key cocok.
