#!/usr/bin/env bash
# Sign a verified modular build using the existing release identity.
set -euo pipefail
umask 077
for name in KEYSTORE_BASE64 KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD EXPECTED_CERT_SHA256 RUNNER_TEMP ANDROID_HOME; do
  [[ -n "${!name:-}" ]] || { echo "Missing $name" >&2; exit 1; }
done
[[ "$EXPECTED_CERT_SHA256" =~ ^[0-9a-f]{64}$ ]] || exit 1
directory=${1:?modular directory required}
key_directory=$(mktemp -d "$RUNNER_TEMP/modular-sign.XXXXXXXXXX")
trap 'rm -rf -- "$key_directory"' EXIT
trap 'exit 1' HUP INT TERM
key="$key_directory/release.keystore"
printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$key"
unset KEYSTORE_BASE64
fingerprint=$(keytool -exportcert -keystore "$key" -storepass:env KEYSTORE_PASSWORD -alias "$KEY_ALIAS" | sha256sum)
[[ "${fingerprint%% *}" == "$EXPECTED_CERT_SHA256" ]] || { echo "Release signer mismatch" >&2; exit 1; }
signer="$ANDROID_HOME/build-tools/37.0.0/apksigner"
for module in base compute speech local images voice memory documents maps; do
  "$signer" sign --ks "$key" --ks-pass env:KEYSTORE_PASSWORD --ks-key-alias "$KEY_ALIAS" --key-pass env:KEY_PASSWORD \
    --out "$key_directory/$module.apk" "$directory/$module.apk"
  "$signer" verify "$key_directory/$module.apk"
  mv "$key_directory/$module.apk" "$directory/$module.apk"
done
python3 scripts/modular/release_catalog.py "$directory" --cert "$EXPECTED_CERT_SHA256" --apksigner "$signer"
