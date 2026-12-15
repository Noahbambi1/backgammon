#!/bin/bash
# Writes android/keystore.properties (git-ignored) for release signing. Run it yourself in Terminal:
# it asks for the upload key's password, checks it against the key, and never shows or logs it.
set -euo pipefail
KEY="${1:-$HOME/keys/backgammon-upload.jks}"
OUT="$(cd "$(dirname "$0")" && pwd)/keystore.properties"
[ -f "$KEY" ] || { echo "No key at $KEY"; exit 1; }
read -r -s -p "Upload key password: " BG_PASS; echo
export BG_PASS
if ! keytool -list -keystore "$KEY" -alias upload -storepass:env BG_PASS >/dev/null 2>&1; then
  echo "That password does not open the key (or it has no alias \"upload\"). Nothing was written."; exit 1
fi
ESC="${BG_PASS//\\/\\\\}"                       # a backslash is special in .properties files
case "$ESC" in [[:space:]]*) ESC="\\$ESC";; esac # so is a leading space
umask 077
rm -f "$OUT"
printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=upload\nkeyPassword=%s\n' "$KEY" "$ESC" "$ESC" > "$OUT"
echo "Password is correct. Saved $OUT"
