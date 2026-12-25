#!/usr/bin/env bash
# Sign only the exact bundle downloaded from the qualification job.
set -euo pipefail
umask 077
for name in PLAY_KEYSTORE_BASE64 PLAY_KEYSTORE_PASSWORD PLAY_KEY_ALIAS PLAY_KEY_PASSWORD PLAY_CERT_SHA256 RUNNER_TEMP GITHUB_SHA; do
  if [[ -z "${!name:-}" ]]; then
    echo "::error::Missing Play signing input $name"
    exit 1
  fi
done
[[ "$PLAY_CERT_SHA256" =~ ^[0-9a-f]{64}$ ]]
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ ]]
mapfile -t bundles < <(find build/play-unsigned -type f -name '*.aab')
[[ "${#bundles[@]}" == 1 ]]
python3 scripts/play_delivery/check_bundle.py "${bundles[0]}"
key_directory=$(mktemp -d "$RUNNER_TEMP/play-upload.XXXXXXXX")
trap 'rm -rf -- "$key_directory"' EXIT
trap 'exit 1' HUP INT TERM
key="$key_directory/upload.keystore"
printf '%s' "$PLAY_KEYSTORE_BASE64" | base64 --decode > "$key"
unset PLAY_KEYSTORE_BASE64
fingerprint=$(keytool -exportcert -keystore "$key" -storepass:env PLAY_KEYSTORE_PASSWORD -alias "$PLAY_KEY_ALIAS" | sha256sum)
if [[ "${fingerprint%% *}" != "$PLAY_CERT_SHA256" ]]; then
  echo "::error::Play upload certificate does not match the approved fingerprint."
  exit 1
fi
mkdir -p build/play-signed
bundle="build/play-signed/gpt-mobile-${GITHUB_SHA}.aab"
cp "${bundles[0]}" "$bundle"
jarsigner -keystore "$key" -storepass:env PLAY_KEYSTORE_PASSWORD -keypass:env PLAY_KEY_PASSWORD \
  -sigalg SHA256withRSA -digestalg SHA-256 "$bundle" "$PLAY_KEY_ALIAS"
jarsigner -verify "$bundle"
(cd build/play-signed && sha256sum ./*.aab > SHA256SUMS.txt)
