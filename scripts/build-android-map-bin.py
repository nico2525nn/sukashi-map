#!/usr/bin/env python3
"""Convert the map JSON sources in data/maps/ into compact Android assets.

Android used to stream ~16 MB of JSON through android.util.JsonReader on every
cold start (0.6-1.4 s on an emulator, several seconds on low-end phones). The
binary form decodes in a few milliseconds and is a fraction of the size.

Format (all integers are unsigned LEB128 varints unless noted):
  magic  b"SKMP"
  u8     version (1)
  u8     flags   (bit 0: every ring is preceded by a UTF-8 id)
  scale            coordinates are round(value * scale)
  ringCount
  per ring:
    [idLength, idBytes]      when flags & 1
    pointCount
    pointCount * (zigzag(dLon), zigzag(dLat))   deltas from the previous point
                                                 (the first point is relative to 0)

Coordinates are stored at 1e-4 degrees, which is exactly the precision of the
source JSON, so the decoded doubles are bit-identical to what JsonReader produced.
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "data" / "maps"
ASSETS = ROOT / "app" / "src" / "main" / "assets"
SCALE = 10_000

RING_FILES = [
    "japan_coastline_highres",
    "japan_prefectures",
    "japan_waterbodies",
    "us_states",
    "world_map_fine",
    "world_map_coarse",
]
ID_FILES = ["country_polygons"]


def varint(value: int, out: bytearray) -> None:
    if value < 0:
        raise ValueError(value)
    while True:
        byte = value & 0x7F
        value >>= 7
        if value:
            out.append(byte | 0x80)
        else:
            out.append(byte)
            return


def zigzag(value: int) -> int:
    return (value << 1) ^ (value >> 63)


def quantize(value: float) -> int:
    q = round(value * SCALE)
    if q / SCALE != value:
        raise ValueError(f"{value!r} has more than 4 decimals; raise SCALE")
    return q


def encode(rings: list[tuple[str | None, list[list[float]]]], with_ids: bool) -> bytes:
    out = bytearray(b"SKMP")
    out.append(1)
    out.append(1 if with_ids else 0)
    varint(SCALE, out)
    varint(len(rings), out)
    for ring_id, points in rings:
        if with_ids:
            raw = (ring_id or "").encode()
            varint(len(raw), out)
            out += raw
        varint(len(points), out)
        px = py = 0
        for point in points:
            x = quantize(point[0])
            y = quantize(point[1])
            varint(zigzag(x - px), out)
            varint(zigzag(y - py), out)
            px, py = x, y
    return bytes(out)


def main() -> int:
    check = "--check" in sys.argv
    stale = []
    for name in RING_FILES + ID_FILES:
        data = json.loads((SOURCE / f"{name}.json").read_text())
        if name in ID_FILES:
            rings = [(entry["id"], entry["points"]) for entry in data]
        else:
            rings = [(None, ring) for ring in data]
        blob = encode(rings, name in ID_FILES)
        target = ASSETS / f"{name}.bin"
        if check:
            if not target.exists() or target.read_bytes() != blob:
                stale.append(target.name)
            continue
        target.write_bytes(blob)
        print(f"{target.relative_to(ROOT)}: {len(blob):,} B ({sum(len(r[1]) for r in rings):,} points)")
    if stale:
        print("stale Android map assets: " + ", ".join(stale), file=sys.stderr)
        print("run: python3 scripts/build-android-map-bin.py", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
