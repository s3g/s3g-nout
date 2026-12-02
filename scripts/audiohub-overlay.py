#!/usr/bin/env python3
"""Temporarily use the 48 kHz USB audio profile probe on one SM-T700 ROM build."""

import argparse
import hashlib
from pathlib import Path
import struct
import subprocess
import sys
import tempfile


STOCK_SHA = "5e4d2865d1aceb862ac0e8f529d891ae5ad2c19939bc2581a12f8ffd95bfb8cd"
TRIAL_SHA = "708157a649714855d0d9e6fa499dd28f361be9191d11223d8eeb5bc0b9293845"
LIBRARY = "/system/vendor/lib/libalsautils.so"
STAGED = "/data/local/tmp/s3g-audiohub-passive.so"
RATES_OFFSET = 0x1908
PROBE_OFFSET = 0x1F0E
STOCK_RATES = (96000, 88200, 192000, 176400, 48000, 44100, 32000,
               24000, 22050, 16000, 12000, 11025, 8000)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def build_overlay(stock):
    if digest(stock) != STOCK_SHA:
        raise ValueError("This build does not match the tested SM-T700 stock library")
    if struct.unpack_from("<13I", stock, RATES_OFFSET) != STOCK_RATES:
        raise ValueError("USB sample-rate table differs from the tested build")
    if struct.unpack_from("<H", stock, PROBE_OFFSET) != (0x9802,):
        raise ValueError("USB sample-rate probe instruction differs from the tested build")

    result = bytearray(stock)
    rates = tuple(rate if rate == 48000 else 0 for rate in STOCK_RATES)
    struct.pack_into("<13I", result, RATES_OFFSET, *rates)
    # Thumb B from 0x2f0e to 0x2f70. Keep the rate bounds checks and list write.
    # Skip only the PCM open/close used to test the advertised rate.
    struct.pack_into("<H", result, PROBE_OFFSET, 0xE02F)
    if digest(result) != TRIAL_SHA:
        raise ValueError("Generated overlay differs from the hardware-tested binary")
    return result


REMOTE = r'''
set -eu
sha() { sha256sum "$1" | cut -d' ' -f1; }
test "$(id -u)" = 0
test "$(getenforce)" = Enforcing

old_hal=$(pidof android.hardware.audio.service)
mounted=0
rollback() {
    if [ "$mounted" = 1 ]; then
        umount -l "$target"
        setprop ctl.restart audioserver
    fi
}
trap rollback EXIT

if [ "$action" = apply ]; then
    test "$(sha "$target")" = "$stock_sha"
    test "$(sha "$staged")" = "$trial_sha"
    chown 0:0 "$staged"
    chmod 644 "$staged"
    chcon u:object_r:vendor_file:s0 "$staged"
    mount -o bind "$staged" "$target"
    mounted=1
    test "$(sha "$target")" = "$trial_sha"
else
    test "$(sha "$target")" = "$trial_sha"
    umount -l "$target"
    test "$(sha "$target")" = "$stock_sha"
fi

setprop ctl.restart audioserver
expected_inode=$(stat -c %i "$target")
loaded=0
for attempt in 1 2 3 4 5 6 7 8 9 10 11 12; do
    hal=$(pidof android.hardware.audio.service || true)
    if [ -n "$hal" ] && [ "$hal" != "$old_hal" ]; then
        inode=$(awk '/libalsautils/ {print $5; exit}' /proc/"$hal"/maps 2>/dev/null || true)
        if [ "$inode" = "$expected_inode" ]; then
            loaded=1
            break
        fi
    fi
    sleep 1
done
test "$loaded" = 1
audio=$(timeout 5 dumpsys media.audio_flinger)
printf '%s\n' "$audio" | grep -m 1 'Output devices:'
test "$(getenforce)" = Enforcing
mounted=0
trap - EXIT
if [ "$action" = remove ]; then rm -f "$staged"; fi
'''


def adb(*args, capture=False, stdin=None):
    # Use the one device connected by USB, even if a wireless ADB device is present.
    result = subprocess.run(["adb", "-d", *args], check=True, text=True,
                            capture_output=capture, input=stdin, timeout=45)
    return result.stdout.strip() if capture else None


def current_hash():
    return adb("shell", "sha256sum", LIBRARY, capture=True).split()[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("status", "apply", "remove"))
    action = parser.parse_args().action
    current = current_hash()
    state = {STOCK_SHA: "stock", TRIAL_SHA: "temporary 48 kHz overlay"}.get(current)
    if state is None:
        raise ValueError(f"Unknown USB audio library SHA-256 {current}")
    if action == "status" or (action == "apply" and current == TRIAL_SHA) or (
            action == "remove" and current == STOCK_SHA):
        print(state)
        return

    with tempfile.TemporaryDirectory(prefix="audiohub-overlay-") as directory:
        if action == "apply":
            stock_path = Path(directory) / "stock.so"
            overlay_path = Path(directory) / "overlay.so"
            adb("pull", LIBRARY, str(stock_path))
            overlay_path.write_bytes(build_overlay(stock_path.read_bytes()))

        already_root = adb("shell", "id", "-u", capture=True) == "0"
        try:
            if not already_root:
                adb("root")
                adb("wait-for-device")
            if action == "apply":
                adb("push", str(overlay_path), STAGED)
            parameters = (f"action={action}\nstock_sha={STOCK_SHA}\ntrial_sha={TRIAL_SHA}\n"
                          f"target={LIBRARY}\nstaged={STAGED}\n")
            adb("shell", "sh", "-s", stdin=parameters + REMOTE)
        finally:
            if not already_root:
                adb("unroot")
                adb("wait-for-device")

    expected = TRIAL_SHA if action == "apply" else STOCK_SHA
    if current_hash() != expected:
        raise ValueError("The audio library did not reach the expected state after restarting ADB")
    print("Temporary 48 kHz overlay applied" if action == "apply" else "Stock USB audio restored")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        sys.exit((error.stderr or "").strip() or str(error))
    except (OSError, subprocess.SubprocessError, ValueError) as error:
        sys.exit(str(error))
