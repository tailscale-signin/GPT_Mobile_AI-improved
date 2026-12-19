#!/usr/bin/env bash
# This step owns the private key for the duration of signing only.
set -euo pipefail
umask 077
for name in KEYSTORE_BASE64 KEYSTORE_PASSWORD KEY_ALIAS KEY_PASSWORD EXPECTED_CERT_SHA256 RUNNER_TEMP ANDROID_HOME; do
  if [[ -z "${!name:-}" ]]; then
    echo "::error::Missing required signing input $name. Use the approved existing release key."
    exit 1
  fi
done
[[ "$EXPECTED_CERT_SHA256" =~ ^[0-9a-f]{64}$ ]] || exit 1
key_directory=$(mktemp -d "$RUNNER_TEMP/android-sign.XXXXXXXXXX")
trap 'rm -rf -- "$key_directory"' EXIT
trap 'exit 1' HUP INT TERM
key="$key_directory/release.keystore"
printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$key"
unset KEYSTORE_BASE64
fingerprint=$(keytool -exportcert -keystore "$key" -storepass:env KEYSTORE_PASSWORD -alias "$KEY_ALIAS" | sha256sum)
if [[ "${fingerprint%% *}" != "$EXPECTED_CERT_SHA256" ]]; then
  echo "::error::The release keystore does not match the approved signing certificate."
  exit 1
fi
mkdir release-artifacts
signer="$ANDROID_HOME/build-tools/37.0.0/apksigner"
for abi in arm64-v8a universal x86_64; do
  "$signer" sign --ks "$key" --ks-pass env:KEYSTORE_PASSWORD --ks-key-alias "$KEY_ALIAS" --key-pass env:KEY_PASSWORD \
    --out "release-artifacts/app-$abi-release.apk" "release-inputs/app-$abi-release-unsigned.apk"
done
cp release-inputs/app-release.aab release-artifacts/app-release.aab
jarsigner -keystore "$key" -storepass:env KEYSTORE_PASSWORD -keypass:env KEY_PASSWORD \
  -sigalg SHA256withRSA -digestalg SHA-256 release-artifacts/app-release.aab "$KEY_ALIAS"
jarsigner -verify release-artifacts/app-release.aab
