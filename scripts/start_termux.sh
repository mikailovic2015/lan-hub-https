#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CERT_DIR="$HOME/lan_cert"
CERT="$CERT_DIR/cert.pem"
KEY="$CERT_DIR/key.pem"
MODE="${1:-start}"

find_ip() {
  local ip_value=""
  if command -v ip >/dev/null 2>&1; then
    ip_value="$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for (i=1;i<=NF;i++) if ($i=="src") {print $(i+1); exit}}')"
    if [[ -z "$ip_value" ]]; then
      ip_value="$(ip -o -4 addr show up scope global 2>/dev/null | awk '{split($4,a,"/"); print a[1]; exit}')"
    fi
  elif command -v ifconfig >/dev/null 2>&1; then
    ip_value="$(ifconfig 2>/dev/null | awk '/inet / && $2 !~ /^127\./ {print $2; exit}')"
  fi
  [[ -n "$ip_value" ]] || { echo "ERROR: активный IPv4 Wi-Fi/Ethernet не найден" >&2; return 1; }
  printf '%s' "$ip_value"
}

IP="$(find_ip)"
mkdir -p "$CERT_DIR"

cert_has_ip() {
  [[ -s "$CERT" ]] && openssl x509 -in "$CERT" -noout -ext subjectAltName 2>/dev/null | grep -Fq "IP Address:$IP"
}

case "$MODE" in
  --check)
    python3 -m py_compile "$ROOT_DIR/local_hub.py" || { echo "ERROR: py_compile завершился ошибкой" >&2; exit 1; }
    bash -n "$ROOT_DIR/scripts/start_termux.sh" || { echo "ERROR: bash -n завершился ошибкой" >&2; exit 1; }
    cert_has_ip || { echo "ERROR: сертификат отсутствует или SAN не содержит $IP; запустите скрипт без --check" >&2; exit 1; }
    ;;
  --stop)
    pkill -f '[p]ython3 .*local_hub\.py' 2>/dev/null || true
    echo "IPv4=$IP"
    echo "URL=https://$IP:8080"
    echo "CERT=$CERT"
    exit 0
    ;;
  start)
    if ! cert_has_ip; then
      openssl req -x509 -newkey rsa:2048 -nodes \
        -keyout "$KEY" -out "$CERT" -days 825 \
        -subj "/CN=$IP" \
        -addext "subjectAltName=IP:$IP,DNS:localhost,IP:127.0.0.1"
    fi
    python3 -m py_compile "$ROOT_DIR/local_hub.py" || { echo "ERROR: py_compile завершился ошибкой" >&2; exit 1; }
    bash -n "$ROOT_DIR/scripts/start_termux.sh" || { echo "ERROR: bash -n завершился ошибкой" >&2; exit 1; }
    ;;
  *)
    echo "Использование: $0 [--check|--stop]" >&2
    exit 2
    ;;
esac

echo "IPv4=$IP"
echo "URL=https://$IP:8080"
echo "CERT=$CERT"
if [[ "$MODE" == "start" ]]; then
  cd "$ROOT_DIR"
  exec python3 local_hub.py
fi
