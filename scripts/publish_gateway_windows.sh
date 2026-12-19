#!/usr/bin/env bash
# Run after exact-source CI and Windows installer smoke pass on main.
set -euo pipefail

[[ "$GITHUB_REF" == refs/heads/main && "$(git rev-parse HEAD)" == "$GITHUB_SHA" ]]
canonical=$(PYTHONPATH=gateway python3 -c 'from v14 import VERSION; print(VERSION)')
if [[ "$canonical" == 20.* ]]; then
    python3 scripts/check_gateway_generation.py --require-release-qualification
    qualification=$(mktemp)
    python3 scripts/qualify_gateway_exclusive.py --output "$qualification" --require-certified || {
        rm -f "$qualification"
        exit 1
    }
    rm -f "$qualification"
fi
version=$canonical
payload=dist/windows
if [[ "${1:-}" == --v17-transition ]]; then
    [[ "$canonical" == 18.0.0 ]]
    version=17.0.2
    payload=dist/windows/v17-transition
fi
[[ "$version" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$ ]]
tag="gateway-v$version"
zip="Gateway-$version-windows-x64.zip"
installer="Gateway-$version-windows-x64-setup.exe"
android_version=$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)"$/\1/p' app/build.gradle.kts)
android_code=$(sed -n 's/^[[:space:]]*versionCode = \([0-9]*\)$/\1/p' app/build.gradle.kts)
[[ "$android_version" =~ ^[0-9]+(\.[0-9]+)+$ && "$android_code" =~ ^[0-9]+$ ]]
cd "$payload"
verify_provenance() {
    gh attestation verify "$1" --repo "$GITHUB_REPOSITORY" --deny-self-hosted-runners \
        --signer-workflow "$GITHUB_REPOSITORY/.github/workflows/gateway-windows-installer.yml" \
        --source-digest "$GITHUB_SHA" --signer-digest "$GITHUB_SHA"
}

# The Windows runner writes its checksum file with CRLF on Windows.
tr -d '\r' < SHA256SUMS.txt > checksums.txt
sha256sum "$zip" "$installer" > expected-checksums.txt
cmp checksums.txt expected-checksums.txt
jq -e --arg version "$version" '.version == $version and (.passed | length > 0)' smoke-results.json > /dev/null
unzip -p "$zip" release.json |
    jq -e --arg version "$version" --arg sha "$GITHUB_SHA" '.version == $version and .sourceCommit == $sha' > /dev/null

signature_note='The installer has no Windows Authenticode signature.'
if [[ -f authenticode.json || "${version%%.*}" -ge 20 ]]; then
    [[ "${GATEWAY_WINDOWS_SIGNER_SHA256:-}" =~ ^[a-fA-F0-9]{64}$ ]]
    jq -es --arg version "$version" --arg sha "$GITHUB_SHA" --arg signer "$GATEWAY_WINDOWS_SIGNER_SHA256" \
        --arg digest "$(sha256sum "$installer" | cut -d' ' -f1)" '
        length == 1 and (.[0] | .version == $version and .revision == $sha and
        .timestamped == true and .sha256 == $digest and
        (.signer | ascii_downcase) == ($signer | ascii_downcase))' authenticode.json >/dev/null
    signature_note='The Windows installer has a verified timestamped Authenticode signature.'
elif [[ -n "${GATEWAY_WINDOWS_SIGNER_SHA256:-}" && "${1:-}" != --v17-transition ]]; then
    echo "::error::Missing configured Windows signing receipt." >&2
    exit 1
fi
for name in "$zip" "$installer"; do verify_provenance "$name"; done

# A lost create/upload response can leave an unpublished release on GitHub.
# Continue only when its tag and immutable source match this validated package.
releases="repos/$GITHUB_REPOSITORY/releases"
lookup() {
    gh api --paginate --slurp "$releases?per_page=100" |
        jq -ce --arg tag "$tag" '[.[][] | select(.tag_name == $tag)] | if length > 1 then error("Duplicate release") else . end'
}
tag_commit() {
    git ls-remote origin "refs/tags/$tag" "refs/tags/$tag^{}" |
        awk -v ref="refs/tags/$tag" '$2 == ref {direct=$1} $2 == ref "^{}" {peeled=$1} END {print (peeled ? peeled : direct)}'
}
matches=$(lookup)
existing_tag=$(tag_commit)
if [[ -n "$existing_tag" && "$existing_tag" != "$GITHUB_SHA" ]]; then
    echo "::error::The existing Windows tag points to another commit."
    exit 1
fi
if [[ "$matches" == '[]' && -n "$existing_tag" ]]; then
    echo "::error::A tag already exists without a matching release."
    exit 1
fi

{
    printf 'Gateway source: %s\n\n' "$GITHUB_SHA"
    printf 'Android source at this revision: v%s (build %s). Android packaging and publication use the signed Android release workflow.\n\n' "$android_version" "$android_code"
    if [[ "$version" == 17.0.2 && "$canonical" == 18.0.0 ]]; then
        printf 'This transition release upgrades the v17 updater. After Gateway restarts, check for updates again to install Gateway 18. Automatic updates continue when idle.\n\n'
    fi
    printf 'The installer and portable ZIP carry GitHub Actions signed provenance for this source revision. %s CI verified the installer and update smoke scenarios. Physical Android and Windows integration requires its own observed results.\n' "$signature_note"
    if [[ -f "../../docs/repairs/post-1349-github-read-recovery-2026-11-17.md" ]]; then
        printf '\n[Feature delivery and qualification](https://github.com/%s/blob/%s/docs/repairs/post-1349-github-read-recovery-2026-11-17.md)\n' "$GITHUB_REPOSITORY" "$GITHUB_SHA"
    fi
} > release-notes.md

if [[ "$matches" == '[]' ]]; then
    if ! gh api --method POST "$releases" -f tag_name="$tag" -f target_commitish="$GITHUB_SHA" \
        -f name="Gateway $version for Windows" -F draft=true -f make_latest=false -F body=@release-notes.md --silent; then
        echo 'Checking the result of the Windows draft creation.' >&2
    fi
    # A successful create can precede visibility in the release listing.
    # Reconcile the same tag after either response without issuing a second POST.
    for delay in 0 1 2 4 8 16; do
        if (( delay > 0 )); then sleep "$delay"; fi
        matches=$(lookup)
        if [[ "$matches" != '[]' ]]; then break; fi
    done
    if [[ "$matches" == '[]' ]]; then
        printf '::error::GitHub has not listed the new Windows draft for %s. Retry to reconcile the existing draft.\n' "$tag" >&2
        exit 1
    fi
fi
if ! release_id=$(jq -er --arg sha "$GITHUB_SHA" '.[0] | select(.target_commitish == $sha and .prerelease == false) | .id | numbers' <<< "$matches"); then
    printf '::error::The Windows release for %s does not match the pinned source and stable release type.\n' "$tag" >&2
    exit 1
fi
[[ "$release_id" =~ ^[1-9][0-9]*$ ]]
state="$releases/$release_id"
assets=("$zip" "$installer" SHA256SUMS.txt smoke-results.json)
receipt=$(gh api "$state")
verify_asset() {
    local name="$1" digest size
    digest=$(sha256sum "$name" | cut -d' ' -f1)
    size=$(stat -c %s "$name")
    jq -e --arg name "$name" --arg digest "sha256:$digest" --argjson size "$size" '
        [.assets[] | select(.name == $name)] | length == 1 and .[0].state == "uploaded" and
        .[0].digest == $digest and .[0].size == $size' <<< "$receipt" > /dev/null
}
# Adding an asset is safe only on this same-source draft. Never replace a file.
for name in "${assets[@]}"; do
    if ! jq -e --arg name "$name" 'any(.assets[]; .name == $name)' <<< "$receipt" > /dev/null; then
        jq -e '.draft == true' <<< "$receipt" > /dev/null
        if ! gh release upload "$tag" "$name" --repo "$GITHUB_REPOSITORY"; then
            echo "Checking whether GitHub received $name." >&2
        fi
        receipt=$(gh api "$state")
    fi
    verify_asset "$name"
done
jq -e '(.assets | length) == 4' <<< "$receipt" > /dev/null
if jq -e '.draft == true' <<< "$receipt" > /dev/null; then
    if ! gh api --method PATCH "$state" -F draft=false -f make_latest=false --silent; then
        echo 'Checking the result of Windows publication.' >&2
    fi
fi
receipt=$(gh api "$state")
jq -er --arg tag "$tag" --arg sha "$GITHUB_SHA" '
    select(.tag_name == $tag and .target_commitish == $sha and .draft == false and .prerelease == false
        and .published_at != null and (.assets | length) == 4) | .html_url' <<< "$receipt"
[[ "$(tag_commit)" == "$GITHUB_SHA" ]]
for name in "${assets[@]}"; do verify_asset "$name"; done
# Re-fetch the published files and compare bytes, including the smoke receipt.
downloads=$(mktemp -d)
trap 'rm -rf -- "$downloads"' EXIT
gh release download "$tag" --repo "$GITHUB_REPOSITORY" --dir "$downloads" --pattern "$zip" --pattern "$installer" \
    --pattern SHA256SUMS.txt --pattern smoke-results.json
for name in "${assets[@]}"; do cmp -- "$name" "$downloads/$name"; done
for name in "$zip" "$installer"; do verify_provenance "$downloads/$name"; done


# Publish the bridge only after the destination is independently downloadable.
if [[ "$canonical" == 18.0.0 && "$version" == "$canonical" ]]; then
    cd ../..
    bash scripts/publish_gateway_windows.sh --v17-transition
fi
