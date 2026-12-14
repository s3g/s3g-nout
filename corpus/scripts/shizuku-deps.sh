#!/usr/bin/env bash
set -euo pipefail

cache=$1
version=13.1.5
repository=https://repo.maven.apache.org/maven2/dev/rikka/shizuku
mkdir -p "$cache"
tmp=
trap 'if [[ -n "$tmp" ]]; then rm -f -- "$tmp"; fi' EXIT

fetch_pinned() {
    local archive="$cache/$1" url=$2 checksum=$3
    if [[ -f "$archive" ]] && printf '%s  %s\n' "$checksum" "$archive" | shasum -a 256 -c - --status; then
        return
    fi
    tmp=$(mktemp "$cache/download.XXXXXXXX")
    curl --fail --silent --show-error --location --proto '=https' "$url" --output "$tmp"
    printf '%s  %s\n' "$checksum" "$tmp" | shasum -a 256 -c - --status
    mv -f -- "$tmp" "$archive"
    tmp=
}

while read -r artifact checksum; do
    filename="$artifact-$version.aar"
    fetch_pinned "$filename" "$repository/$artifact/$version/$filename" "$checksum"
done <<'CHECKSUMS'
api 4def9bde498ef8626614c2fc5db9af4749c86f16f6c33e3f5658d35e70bab59b
provider b0f18cd9812464ec171c53cac93a819fe411718a3965c311f01eb4de265381b3
shared 4659642c9339be0a26e9c65bb8648f7ad6d8f4a465f557993ccbc78802381635
aidl 33fe7191cdd69fcb66d649264f3b0c47acb2f3d6343afc05b98dbbff6f221963
CHECKSUMS

fetch_pinned annotation-1.3.0.jar \
    https://dl.google.com/dl/android/maven2/androidx/annotation/annotation/1.3.0/annotation-1.3.0.jar \
    97dc45afefe3a1e421da42b8b6e9f90491477c45fc6178203e3a5e8a05ee8553
