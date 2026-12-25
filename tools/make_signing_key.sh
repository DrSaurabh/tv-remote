#!/usr/bin/env bash
# version 1.0.0
# Makes the key that signs the app, in a folder of its own outside the repository. Needs only openssl, which Git Bash has.
# Usage: bash tools/make_signing_key.sh [folder]      (without a folder: tv-remote-key in your home folder)
set -euo pipefail
umask 077
folder="${1:-$HOME/tv-remote-key}"
if [ -e "$folder" ]; then
  echo "There is already something at $folder, so nothing was made." >&2
  echo "If that is your key, keep it: only the same key can update the app." >&2
  exit 1
fi
mkdir -p "$folder"; folder="$(cd "$folder" && pwd)"
cd "$folder"
if git rev-parse --is-inside-work-tree > /dev/null 2>&1; then
  cd / && rmdir "$folder"
  echo "$folder is inside a Git repository. Choose a folder outside it." >&2
  exit 1
fi
trap 'rm -f request.cnf private.pem certificate.pem' EXIT

openssl rand -hex 24 | tr -d '\r\n' > password.txt
printf '[req]\ndistinguished_name = name\nprompt = no\n[name]\nCN = TV Remote\n' > request.cnf
openssl req -x509 -newkey rsa:4096 -sha256 -days 10950 -config request.cnf \
  -keyout private.pem -passout file:password.txt -out certificate.pem 2> /dev/null
# The same file cannot be named for both passwords in every openssl, so the new one comes from the environment.
KEY_PASSWORD="$(cat password.txt)" openssl pkcs12 -export -name tv-remote -inkey private.pem -in certificate.pem \
  -passin file:password.txt -passout env:KEY_PASSWORD -out tv-remote.p12
openssl base64 -A -in tv-remote.p12 | tr -d '\r\n' > key-base64.txt

echo "The key is in $folder:"
echo "  tv-remote.p12    the key itself"
echo "  password.txt     its password"
echo "  key-base64.txt   the key as text, for the GitHub secret"
echo "Fingerprint of its certificate:"
openssl x509 -in certificate.pem -noout -fingerprint -sha256 | sed 's/.*=//; s/://g' | tr 'A-F' 'a-f'
