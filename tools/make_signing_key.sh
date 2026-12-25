#!/usr/bin/env bash
# version 1.1.1
# Makes the key that signs the app, in a folder of its own outside the repository. Needs only openssl, which Git Bash has.
# Usage: bash tools/make_signing_key.sh [folder]      (without a folder: tv-remote-key in your home folder)
set -euo pipefail
umask 077
folder="${1:-$HOME/tv-remote-key}"
if [ -e "$folder" ]; then
  if [ -s "$folder/tv-remote.p12" ] || [ -s "$folder/key-base64.txt" ]; then
    echo "There is already a key in $folder, so nothing was made. Keep it: only the same key can update the app." >&2
  else
    echo "$folder is there already, but holds no key. Remove that folder, or name another one, then run this again." >&2
  fi
  exit 1
fi
mkdir -p "$folder"; folder="$(cd "$folder" && pwd)"
start="$PWD"; whole=no
# A key that is not whole is removed, whatever stopped this.
tidy() {
  cd "$folder" && rm -f request.cnf private.pem certificate.pem said.txt
  cd "$start"
  [ "$whole" = yes ] || { rm -rf "$folder"; echo "No key was made. Nothing was left behind; you can run this again." >&2; }
}
trap tidy EXIT
cd "$folder"
if git rev-parse --is-inside-work-tree > /dev/null 2>&1; then
  echo "$folder is inside a Git repository. Choose a folder outside it." >&2
  exit 1
fi

echo "Making the key. This can take a minute."
openssl rand -hex 24 | tr -d '\r\n' > password.txt
printf '[req]\ndistinguished_name = name\nprompt = no\n[name]\nCN = TV Remote\n' > request.cnf
openssl req -x509 -newkey rsa:4096 -sha256 -days 10950 -config request.cnf \
  -keyout private.pem -passout file:password.txt -out certificate.pem 2> said.txt || { cat said.txt >&2; exit 1; }
# The same file cannot be named for both passwords in every openssl, so the new one comes from the environment.
KEY_PASSWORD="$(cat password.txt)" openssl pkcs12 -export -name tv-remote -inkey private.pem -in certificate.pem \
  -passin file:password.txt -passout env:KEY_PASSWORD -out unfinished.p12
fingerprint="$(openssl x509 -in certificate.pem -noout -fingerprint -sha256 | sed 's/.*=//; s/://g' | tr 'A-F' 'a-f' | tr -d '\r')"
openssl base64 -A -in unfinished.p12 | tr -d '\r\n' > key-base64.txt
mv unfinished.p12 tv-remote.p12
whole=yes

echo "The key is in $folder:"
echo "  tv-remote.p12    the key itself"
echo "  password.txt     its password"
echo "  key-base64.txt   the key as text, for the GitHub secret"
printf '%s\n' "$fingerprint" > fingerprint.txt
echo "  fingerprint.txt  the fingerprint of its certificate, which is no secret:"
echo "$fingerprint"
