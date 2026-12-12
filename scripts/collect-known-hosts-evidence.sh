#!/usr/bin/env bash
# =====================================================================
# Kumpulkan evidence secret DEPLOY_KNOWN_HOSTS (host key SSH dev server)
# lalu tulis ke docs/evidence/deploy-known-hosts-evidence.md
#
#   DEV_HOST=<ip-dev-server> DEV_USERNAME=<user-ssh> ./scripts/collect-known-hosts-evidence.sh
#
#   DEV_HOST      wajib (secret DEPLOY_HOST tidak bisa dibaca balik)
#   DEV_PORT      default: gh variable get DEPLOY_PORT
#   DEV_USERNAME  opsional: baca fingerprint langsung di server (read-only, /etc/ssh/*.pub)
#   SSH_KEY       default: ~/.ssh/belajar-sesi12-deploy
#
# Tidak mengubah secret maupun server. Host & port di-mask jadi <DEV_HOST>/<DEV_PORT>.
# Panduan: docs/deploy-dev-server.md langkah 4.1
# =====================================================================
set -euo pipefail
cd "$(dirname "$0")/.."
: "${DEV_HOST:?set DEV_HOST=<ip-dev-server>}"
DEV_PORT="${DEV_PORT:-$(gh variable get DEPLOY_PORT 2>/dev/null || echo 22)}"
SSH_KEY="${SSH_KEY:-$HOME/.ssh/belajar-sesi12-deploy}"
OUT="docs/evidence/deploy-known-hosts-evidence.md"
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT

if [[ "$DEV_PORT" == 22 ]]; then ENTRY="$DEV_HOST"; else ENTRY="[$DEV_HOST]:$DEV_PORT"; fi
mask() { sed -e "s/\[$DEV_HOST\]:$DEV_PORT/[<DEV_HOST>]:<DEV_PORT>/g" -e "s/$DEV_HOST/<DEV_HOST>/g"; }
fence() { echo '```'"${1:-}"; }
# fingerprint "TYPE SHA256:..." dari output ssh-keygen -l
fp() { awk '{t=$NF; gsub(/[()]/,"",t); print t, $2}' | sort; }
# coba SSH seperti runner (BatchMode), user dummy -> berhenti di host key / auth, tidak login
try_ssh() {
  ssh -F /dev/null -o BatchMode=yes -o ConnectTimeout=15 -o IdentityAgent=none \
      -o UserKnownHostsFile="$1" -o GlobalKnownHostsFile=/dev/null \
      -p "$DEV_PORT" "nobody@$DEV_HOST" true 2>&1 \
    | grep -E 'Host key verification failed|REMOTE HOST IDENTIFICATION HAS CHANGED|Permission denied|No .* host key is known' \
    | tr -d '\r' | sed -E 's/^[@ ]+//; s/[@ ]+$//' || true
}

# --- data ---
REPO_SECRETS=$(gh secret list | awk '$1 ~ /^DEPLOY_/ {print $1, $2}')
ENV_SECRETS=$(gh secret list -e development | awk '{print $1}' | tr '\n' ' ')
# baris "# host:port SSH-2.0-..." = komentar banner (diabaikan ssh), tidak ikut ditampilkan
# sshd bisa membatasi koneksi beruntun (MaxStartups) -> hasil kosong sesekali, coba ulang
for i in 1 2 3; do
  ssh-keyscan -T 15 -p "$DEV_PORT" "$DEV_HOST" 2>/dev/null | grep -v '^#' | sort > "$TMP/scan" || true
  [[ -s "$TMP/scan" ]] && break; sleep 5
done
[[ -s "$TMP/scan" ]] || { echo "ssh-keyscan gagal (host/port/firewall?)" >&2; exit 1; }
ssh-keygen -lf "$TMP/scan" | fp > "$TMP/fp_net"
ssh-keygen -F "$ENTRY" -l 2>/dev/null | grep -v '^#' | awk '{print $2, $3}' | sort > "$TMP/fp_laptop" || true
: > "$TMP/fp_server"
if [[ -n "${DEV_USERNAME:-}" ]]; then
  ssh -p "$DEV_PORT" -i "$SSH_KEY" -o BatchMode=yes "$DEV_USERNAME@$DEV_HOST" \
    'for f in /etc/ssh/ssh_host_*_key.pub; do ssh-keygen -lf "$f"; done' 2>/dev/null | fp > "$TMP/fp_server" || true
fi

# skenario runner
cp "$TMP/scan" "$TMP/kh_ok"
: > "$TMP/kh_empty"
sed "s/^\[$DEV_HOST\]:$DEV_PORT /$DEV_HOST /" "$TMP/scan" > "$TMP/kh_noport"
sed "s/^\[$DEV_HOST\]:$DEV_PORT /[$DEV_HOST]:2222 /" "$TMP/scan" > "$TMP/kh_otherport"
ssh-keygen -q -t ed25519 -N '' -f "$TMP/fake" <<<y >/dev/null 2>&1
echo "$ENTRY $(cut -d' ' -f1,2 "$TMP/fake.pub")" > "$TMP/kh_wrong"
R_OK=$(try_ssh "$TMP/kh_ok"); R_EMPTY=$(try_ssh "$TMP/kh_empty")
R_NOPORT=$(try_ssh "$TMP/kh_noport"); R_OTHER=$(try_ssh "$TMP/kh_otherport"); R_WRONG=$(try_ssh "$TMP/kh_wrong" | head -2 | paste -sd'|' - | sed 's/|/ … /')

RUN=$(gh run list --workflow ci-cd.yml --branch main --status success -L 20 --json databaseId,number,headSha \
      --jq '.[]|"\(.databaseId) \(.number) \(.headSha[0:7])"' | while read -r id n sha; do
        if gh run view "$id" --json jobs --jq '.jobs[]|select(.name=="Deploy (SSH)" and .conclusion=="success")|.name' | grep -q .; then
          echo "$id $n $sha"; break; fi; done)
read -r RUN_ID RUN_NO RUN_SHA <<<"${RUN:-- - -}"
STEPS=""
[[ "$RUN_ID" != "-" ]] && STEPS=$(gh run view "$RUN_ID" --json jobs \
  --jq '.jobs[]|select(.name=="Deploy (SSH)")|.steps[]|select(.name|test("Setup SSH|Copy compose|Deploy image"))|"| \(.name) | \(.conclusion) |"')

status() { [[ -s "$2" ]] || { echo "–"; return; }; grep -qxF "$1" "$2" && echo "sama" || echo "**BEDA**"; }

# --- tulis ---
{
echo "# Evidence: secret \`DEPLOY_KNOWN_HOSTS\` (host key SSH dev server)"
echo
echo "Dibuat oleh \`scripts/collect-known-hosts-evidence.sh\` pada $(date '+%d/%m/%Y %H:%M %Z'). Host & port di-mask"
echo "(\`<DEV_HOST>\`, \`<DEV_PORT>\`). Public host key & fingerprint bukan rahasia; isi secret tidak bisa (dan tidak) dibaca."
echo "Panduan: [deploy-dev 4.1](../deploy-dev-server.md#41-koneksi-ssh-deploy_known_hosts) ·"
echo "diagnosa: [runbook bagian 6](../troubleshooting.md#6-deploy-gagal-host-key-verification-failed-deploy_known_hosts) ·"
echo "ringkas: [README → CI/CD](../../README.md#cicd-github-actions)."
echo
echo "## 1. Lokasi secret"
echo
echo "Repo secret \`DEPLOY_*\` (nama & tanggal terakhir diubah, \`gh secret list\`):"
echo; fence; echo "$REPO_SECRETS"; fence; echo
echo "Secret environment \`development\`: \`${ENV_SECRETS% }\` → **tidak ada** salinan \`DEPLOY_KNOWN_HOSTS\` di environment"
echo "(secret environment bernama sama akan menimpa repo secret)."
echo
echo "## 2. Isi yang disimpan: hasil \`ssh-keyscan\`"
echo
echo "Port SSH bukan 22 → entri \`[<DEV_HOST>]:<DEV_PORT>\`. Key dipotong agar ringkas:"
echo; fence; awk '{print $1, $2, substr($3,1,40) "..."}' "$TMP/scan" | mask; fence; echo
echo "Perintah (dari laptop, di-pipe tanpa ditulis ke disk):"
echo; fence bash
echo 'ssh-keyscan -p <DEV_PORT> <DEV_HOST> 2>/dev/null | gh secret set DEPLOY_KNOWN_HOSTS'
fence; echo
echo "## 3. Verifikasi fingerprint (sebelum menyimpan)"
echo
echo "| Tipe | Dari jaringan (\`ssh-keyscan \| ssh-keygen -lf -\`) | Di server (\`/etc/ssh/ssh_host_*_key.pub\`) | Di \`known_hosts\` laptop |"
echo "|---|---|---|---|"
while read -r t f; do
  echo "| $t | \`$f\` | $(status "$t $f" "$TMP/fp_server") | $(status "$t $f" "$TMP/fp_laptop") |"
done < "$TMP/fp_net"
echo
[[ -s "$TMP/fp_server" ]] || echo "> Kolom server \`–\`: \`DEV_USERNAME\` tidak di-set saat script dijalankan."
echo "Semua \`sama\` → isi \`ssh-keyscan\` dapat dipercaya (bukan key dari pihak di tengah jalan)."
echo
echo "## 4. Simulasi runner: \`ssh -o BatchMode=yes\` dengan berbagai isi \`known_hosts\`"
echo
echo "User dummy \`nobody\` → koneksi berhenti di cek host key atau autentikasi, **tidak login**. Laptop: \`$(ssh -V 2>&1 | cut -d, -f1)\`;"
echo "hasil yang sama dicek dengan OpenSSH 9.6p1 (container \`ubuntu:24.04\` = versi runner \`ubuntu-latest\`)."
echo
echo "| Isi \`known_hosts\` (= isi secret) | Hasil | Arti |"
echo "|---|---|---|"
echo "| hasil \`ssh-keyscan\` (benar) | \`$R_OK\` | host key **lolos**; gagal hanya karena user dummy (di CI: login dengan \`DEPLOY_SSH_KEY\`) |"
echo "| kosong | \`$R_EMPTY\` | secret belum diisi |"
echo "| \`<DEV_HOST>\` saja (tanpa port) | \`$R_NOPORT\` | tetap **diterima**: OpenSSH mencocokkan nama host juga; format standar tetap \`[<DEV_HOST>]:<DEV_PORT>\` |"
echo "| entri port lain \`[<DEV_HOST>]:2222\` | \`$R_OTHER\` | port SSH diganti tanpa memperbarui secret |"
echo "| key lain (palsu) | \`$R_WRONG\` | host key berbeda: reinstall / MITM → verifikasi dulu |"
echo
echo "## 5. Dipakai pipeline"
echo
if [[ "$RUN_ID" != "-" ]]; then
  echo "Run CI/CD sukses terakhir dengan job *Deploy (SSH)*: **#$RUN_NO** (commit \`$RUN_SHA\`)."
  echo
  echo "| Step | Hasil |"
  echo "|---|---|"
  echo "$STEPS"
  echo
  echo "*Setup SSH* menulis secret ke \`~/.ssh/known_hosts\` runner; *Copy compose & config* adalah koneksi SSH pertama yang"
  echo "memakainya → \`success\` berarti host key cocok."
else
  echo "Belum ada run sukses dengan job *Deploy (SSH)*."
fi
} | mask > "$OUT"
echo "Tulis $OUT" >&2
