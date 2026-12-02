#!/usr/bin/env python3
"""Open NOUT's file transfer page over the connected Android USB device."""

import argparse
import shutil
import subprocess
import sys
import webbrowser

DEVICE_PORT = 37353


def command(*args):
    result = subprocess.run(args, text=True, capture_output=True, check=False)
    if result.returncode:
        raise RuntimeError(result.stderr.strip() or result.stdout.strip() or "ADB command failed")
    return result.stdout.strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8765, help="computer loopback port (default 8765)")
    parser.add_argument("--serial", help="ADB serial when more than one tablet is attached")
    parser.add_argument("--no-open", action="store_true", help="print the browser address")
    parser.add_argument("--close", action="store_true", help="remove this computer's forwarding rule")
    args = parser.parse_args()
    adb = shutil.which("adb")
    if adb is None:
        parser.exit(1, "Install Android SDK Platform Tools and put adb on PATH.\n")
    if not 1024 <= args.port <= 65535:
        parser.error("--port must be between 1024 and 65535")
    try:
        select = [adb, "-s", args.serial] if args.serial else [adb, "-d"]
        serial = command(*select, "get-serialno")
        device = [adb, "-s", serial]
        local = "tcp:" + str(args.port)
        remote = "tcp:" + str(DEVICE_PORT)
        existing = [line.split() for line in command(adb, "forward", "--list").splitlines()]
        correct = [serial, local, remote]
        if args.close:
            if correct in existing:
                command(*device, "forward", "--remove", local)
            return
        if correct not in existing:
            command(*device, "forward", "--no-rebind", local, remote)
        address = "http://127.0.0.1:" + str(args.port) + "/"
        print(address)
        if not args.no_open:
            webbrowser.open(address)
    except RuntimeError as error:
        parser.exit(1, str(error) + "\n")


if __name__ == "__main__":
    main()
