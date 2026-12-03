#!/usr/bin/env python3
"""
Repeatable 10,000-image benchmark library seeder for AnimeShelf Macrobenchmarks.

Usage:
  python scripts/seed_benchmark_library.py --count 10000
  python scripts/seed_benchmark_library.py --clean

Generates deterministic lightweight PNG images across multiple date buckets/folders
with unique filenames (bench_00001.png .. bench_10000.png) and sequential mtimes,
streams them to /sdcard/Pictures/AnimeShelfBenchmark via adb, and triggers MediaStore scan.
"""

from __future__ import annotations

import argparse
import os
import struct
import subprocess
import sys
import tarfile
import tempfile
import zlib
from pathlib import Path

REMOTE_DIR = "/sdcard/Pictures/AnimeShelfBenchmark"


def make_tiny_png(width: int, height: int, r: int, g: int, b: int) -> bytes:
    """Create a valid minimal RGB PNG using Python stdlib only."""
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    row = b"\x00" + bytes([r, g, b]) * width
    raw = row * height
    idat = zlib.compress(raw, level=1)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b"")


def adb_cmd(serial: str | None, *args: str) -> list[str]:
    cmd = ["adb"]
    if serial:
        cmd.extend(["-s", serial])
    cmd.extend(args)
    return cmd


def run(cmd: list[str]) -> None:
    print("+", " ".join(cmd))
    subprocess.run(cmd, check=True)


def trigger_media_scan(serial: str | None) -> None:
    run(adb_cmd(
        serial,
        "shell",
        f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://{REMOTE_DIR}",
    ))
    # Android 10+ MediaStore scan via content call (best-effort fallback)
    subprocess.run(
        adb_cmd(
            serial,
            "shell",
            f"content call --uri content://media/external/file --method scan_volume --arg external_primary",
        ),
        check=False,
    )


def seed(count: int, folders: int, serial: str | None) -> None:
    base_mtime = 1710000000  # deterministic timestamp across runs
    with tempfile.TemporaryDirectory(prefix="animeshelf_bench_") as tmp:
        tar_path = Path(tmp) / "bench_library.tar"
        print(f"Generating {count} deterministic PNGs across {folders} folders into {tar_path}...")
        with tarfile.open(tar_path, "w") as tar:
            # Reuse 64 distinct color variants for ultra-fast generation while keeping thumbnails visually distinct
            palette = [
                make_tiny_png(64, 64, (i * 37) % 256, (i * 73 + 60) % 256, (i * 113 + 120) % 256)
                for i in range(64)
            ]
            for idx in range(1, count + 1):
                folder_idx = ((idx - 1) % folders) + 1
                rel_name = f"set_{folder_idx:02d}/bench_{idx:05d}.png"
                payload = palette[idx % len(palette)]
                info = tarfile.TarInfo(name=rel_name)
                info.size = len(payload)
                # Spread across ~250 days so date grouping headers are exercised during fast scroll
                info.mtime = base_mtime - ((idx - 1) // 40) * 86400 - (idx % 3600)
                info.mode = 0o644
                from io import BytesIO
                tar.addfile(info, BytesIO(payload))

        remote_tar = "/data/local/tmp/animeshelf_bench_library.tar"
        run(adb_cmd(serial, "shell", f"rm -rf {REMOTE_DIR} && mkdir -p {REMOTE_DIR}"))
        run(adb_cmd(serial, "push", str(tar_path), remote_tar))
        run(adb_cmd(serial, "shell", f"tar -xf {remote_tar} -C {REMOTE_DIR} && rm -f {remote_tar}"))
        trigger_media_scan(serial)
        print(f"Done: seeded {count} images to {REMOTE_DIR}.")


def clean(serial: str | None) -> None:
    run(adb_cmd(serial, "shell", f"rm -rf {REMOTE_DIR}"))
    trigger_media_scan(serial)
    print(f"Cleaned {REMOTE_DIR}.")


def main() -> int:
    parser = argparse.ArgumentParser(description="Seed or clean a repeatable AnimeShelf benchmark library.")
    parser.add_argument("--count", type=int, default=10000, help="Number of images to generate (default: 10000)")
    parser.add_argument("--folders", type=int, default=20, help="Number of subfolders (default: 20)")
    parser.add_argument("--serial", type=str, default=None, help="Optional adb device serial")
    parser.add_argument("--clean", action="store_true", help="Remove the benchmark library from device")
    args = parser.parse_args()

    if args.clean:
        clean(args.serial)
        return 0
    if args.count < 100:
        print("Warning: use at least 10000 images for full pagination scroll baselines.", file=sys.stderr)
    seed(args.count, max(1, args.folders), args.serial)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
