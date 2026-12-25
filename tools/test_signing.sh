#!/usr/bin/env bash
# version 1.1.0
# Tries the two scripts above on each other with a key that is thrown away. Usage: bash tools/test_signing.sh unsigned.apk
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; unsigned="$(realpath "$1")"
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
fail() { echo "FAILED: $*" >&2; exit 1; }

made="$(bash "$here/make_signing_key.sh" "$work/key" | tail -1)"
[ "$(find "$work/key" -type f | wc -l)" = 4 ] || fail "the key's folder does not hold just its four files"
bash "$here/make_signing_key.sh" "$work/key" 2> /dev/null && fail "a second key was made over the first"
cp -r "$work/key" "$work/fewer"; rm "$work/fewer/key-base64.txt"
said="$(bash "$here/make_signing_key.sh" "$work/fewer" 2>&1 || true)"; [[ "$said" == *"Keep it"* ]] || fail "a key without its text is not called a key"
mkdir "$work/broken"; printf '#!/bin/sh\n[ "$1" = req ] && { echo no >&2; exit 1; }\nexec %s "$@"\n' "$(command -v openssl)" > "$work/broken/openssl"; chmod +x "$work/broken/openssl"
PATH="$work/broken:$PATH" bash "$here/make_signing_key.sh" "$work/half" > /dev/null 2>&1 && fail "a failed key passed for a key"
[ ! -e "$work/half" ] || fail "half a key was left behind"
KEY_BASE64="$(cat "$work/key/key-base64.txt")"; KEY_PASSWORD="$(cat "$work/key/password.txt")"; export KEY_BASE64 KEY_PASSWORD
bash "$here/sign.sh" "$unsigned" "$work/app.apk" > "$work/said"
[ "$(cat "$work/app.apk.fingerprint")" = "$made" ] || fail "the app carries another certificate than the key"
grep -qF -e "$KEY_PASSWORD" -e "$KEY_BASE64" "$work/said" && fail "a secret was printed"
KEY_BASE64="$(printf '%s\r\n' "$KEY_BASE64")" KEY_PASSWORD="$(printf '%s\r\n' "$KEY_PASSWORD")" bash "$here/sign.sh" "$unsigned" "$work/pasted.apk" > /dev/null || fail "a line end after a secret"
KEY_PASSWORD=wrong bash "$here/sign.sh" "$unsigned" "$work/no.apk" > /dev/null 2>&1 && fail "a wrong password was accepted"
KEY_PASSWORD="" bash "$here/sign.sh" "$unsigned" "$work/no.apk" > /dev/null 2>&1 && fail "a missing secret was accepted"
echo "Signing works."
