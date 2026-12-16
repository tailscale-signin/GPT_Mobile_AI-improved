#!/usr/bin/env bash
# The hosted runner may only have the Microsoft package feed configured.
set -euo pipefail
. /etc/os-release
[[ ${ID:-} == ubuntu && ${VERSION_CODENAME:-} == noble && $(dpkg --print-architecture) == amd64 ]]
sources=$(mktemp --suffix=.list)
trap 'rm -f "$sources"' EXIT
keyring=/usr/share/keyrings/ubuntu-archive-keyring.gpg
test -r "$keyring"
cat > "$sources" <<EOF
deb [arch=amd64 signed-by=$keyring] https://archive.ubuntu.com/ubuntu noble main universe
deb [arch=amd64 signed-by=$keyring] https://archive.ubuntu.com/ubuntu noble-updates main universe
deb [arch=amd64 signed-by=$keyring] https://security.ubuntu.com/ubuntu noble-security main universe
EOF
options=(-o "Dir::Etc::sourcelist=$sources" -o Dir::Etc::sourceparts=- -o Acquire::Retries=3)
# A mirror can rotate indexes between Release and Packages downloads.
# Retry the entire signed index transaction, preserving the final apt error.
for attempt in 1 2 3; do
    if sudo apt-get "${options[@]}" -o APT::Update::Error-Mode=any update; then
        break
    else
        status=$?
        if (( attempt == 3 || status != 100 )); then
            exit "$status"
        fi
        sleep "$((attempt * 10))"
    fi
done
sudo apt-get "${options[@]}" --no-install-recommends -y install "$@"
