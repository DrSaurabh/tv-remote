#!/usr/bin/env bash
# version 1.0.0
# Signs an app. Usage: KEY_BASE64=... KEY_PASSWORD=... bash tools/sign.sh unsigned.apk signed.apk
set -euo pipefail
umask 077
unsigned="$1"; signed="$2"
for name in KEY_BASE64 KEY_PASSWORD; do
  [ -n "${!name:-}" ] || { echo "The secret $name is missing. The guide says how to store it." >&2; exit 1; }
done
tools="$(find "${ANDROID_HOME:?}/build-tools" -mindepth 1 -maxdepth 1 -name '[0-9]*' | grep -E '/[0-9.]+$' | sort -V | tail -1)"
key="$(mktemp)"
trap 'rm -f "$key"' EXIT
# Spaces and line ends that slipped in while pasting do no harm.
printf '%s' "$KEY_BASE64" | tr -d '[:space:]' | base64 -d > "$key" || { echo "KEY_BASE64 is not whole. Copy it again." >&2; exit 1; }
KEY_PASSWORD="$(printf '%s' "$KEY_PASSWORD" | tr -d '[:space:]')"; export KEY_PASSWORD

"$tools/zipalign" -c -P 16 4 "$unsigned" || { echo "The unsigned app is not aligned." >&2; exit 1; }
"$tools/apksigner" sign --ks "$key" --ks-type PKCS12 --ks-pass env:KEY_PASSWORD --min-sdk-version 29 --out "$signed" "$unsigned"
rm -f "$signed.idsig"
"$tools/apksigner" verify --min-sdk-version 29 --print-certs "$signed" | grep "SHA-256 digest" | head -1 | sed 's/.*: //' > "$signed.fingerprint"
echo "Signed. Fingerprint of the certificate: $(cat "$signed.fingerprint")"
