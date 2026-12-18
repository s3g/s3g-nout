#!/bin/bash
# Mount SLAB's scoped WebDAV share with Apple's built-in filesystem client.
set -euo pipefail
mountpoint="$HOME/Volumes/s3g SLAB"
adb_bin=$(command -v adb || true)
if [[ -z "$adb_bin" ]]; then
    for tool in /opt/homebrew/bin/adb /usr/local/bin/adb "$HOME/Library/Android/sdk/platform-tools/adb"; do
        if [[ -x "$tool" ]]; then adb_bin=$tool; break; fi
    done
fi
[[ -n "$adb_bin" ]] || { echo "Install Android SDK Platform-Tools (adb) on the Mac."; exit 1; }
mounted_url() {
    /sbin/mount | /usr/bin/awk -v suffix=" on $mountpoint (webdav" 'index($0,suffix) {print $1}'
}
responding() {
    local status
    /usr/bin/curl --noproxy '*' --silent --fail --max-time 4 -X OPTIONS -D - -o /dev/null "$1" |
        /usr/bin/grep -iq '^X-SLAB-Share: 1' || return 1
    status=$(/usr/bin/curl --noproxy '*' --silent --max-time 8 -X PROPFIND -H 'Depth: 1' \
        -o /dev/null -w '%{http_code}' "$1") && [[ "$status" == 207 ]]
}
mkdir -p "$HOME/Volumes"
mountlock="$HOME/Volumes/.slab-usb-mount.lock"
/usr/bin/shlock -p "$$" -f "$mountlock" || { echo "Mount SLAB is already connecting."; exit 1; }
trap 'rm -f "$mountlock"' EXIT
serial=$("$adb_bin" -d get-serialno) || { echo "Connect one USB THOR, unlock it, and allow USB debugging on this Mac."; exit 1; }
device=("$adb_bin" -s "$serial")
socket=localabstract:com.s3g.slab.finder.v1
existing=$(mounted_url)
if [[ -n "$existing" ]]; then
    if [[ ! "$existing" =~ ^http://127\.0\.0\.1:([0-9]+)/$ ]]; then
        echo "Another volume is mounted at $mountpoint. Eject it before mounting SLAB."
        exit 1
    fi
    previous=${BASH_REMATCH[1]}
    if "${device[@]}" forward --list | /usr/bin/grep -Fxq "$serial tcp:$previous $socket" && responding "$existing"; then
        /usr/bin/open "$mountpoint"
        exit 0
    fi
fi
port=$("${device[@]}" forward tcp:0 "$socket")
[[ "$port" =~ ^[0-9]+$ ]] || { echo "ADB could not allocate a USB forwarding port."; exit 1; }
release() {
    if "$adb_bin" -s "$serial" forward --list 2>/dev/null | /usr/bin/grep -Fxq "$serial tcp:$port $socket"; then
        "$adb_bin" -s "$serial" forward --remove "tcp:$port" >/dev/null 2>&1 || true
    fi
}
trap 'release; rm -f "$mountlock"' EXIT
url="http://127.0.0.1:$port/"
if ! responding "$url"; then
    echo "On the THOR open SLAB → Setup → Files → USB Finder, then run Mount SLAB again."
    exit 1
fi
if [[ -n "$existing" ]]; then
    /sbin/umount "$mountpoint" || { echo "Close files on the disconnected volume, eject it, and run Mount SLAB again."; exit 1; }
fi
mkdir -p "$mountpoint"
if [[ -n "$(ls -A "$mountpoint")" ]]; then echo "The mount folder is in use: $mountpoint"; exit 1; fi
/sbin/mount_webdav -S -v "s3g SLAB" "$url" "$mountpoint"
echo "Mounted s3g SLAB. Eject the volume in Finder when finished."
# A transient user job watches this mount even after Terminal closes. It names
# the exact ADB mapping so a newer mount or another app's forward stays intact.
watch_mount() {
    while /sbin/mount | /usr/bin/grep -Fq "$url on $mountpoint (webdav"; do
        /bin/sleep 3
    done
    release
}
label="com.s3g.slab.finder.$port"
watcher="$(declare -f release watch_mount)"
watcher+='
adb_bin=$1
serial=$2
port=$3
socket=$4
url=$5
mountpoint=$6
watch_mount
/bin/launchctl remove "$7"
'
/usr/bin/open "$mountpoint"
if /bin/launchctl submit -l "$label" -- /bin/bash -c "$watcher" -- \
        "$adb_bin" "$serial" "$port" "$socket" "$url" "$mountpoint" "$label"; then
    trap 'rm -f "$mountlock"' EXIT
else
    echo "Keep this window open until you eject the volume."
    watch_mount
fi
