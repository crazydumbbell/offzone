"""Verify 16-bit Pixel Nook room & sprite artwork and native iOS/Android resource parity."""

import hashlib
import json
from pathlib import Path

from PIL import Image


root = Path(__file__).resolve().parents[1]

# 1. Verify Offzone 4.0 16-bit Pixel Nook Room & Sprite pack (19 byte-identical assets).
pixel_manifest = json.loads((root / ".growth-design/mascots/2026-01-02-nook-pixel/manifest.json").read_text())
assert pixel_manifest["count"] == 19, f"Expected 19 pixel assets, got {pixel_manifest['count']}"
pixel_assets = pixel_manifest["assets"]
expected_keys = {
    "room_day", "room_night",
    "cat_idle", "cat_walk", "cat_nap", "cat_play", "cat_guard",
    "cat_alert", "cat_temptation", "cat_celebrate", "cat_sleepy",
    "item_cushion", "item_yarn", "item_tower", "item_fishbowl",
    "item_lamp", "item_plant", "item_rug", "item_clock",
}
assert set(pixel_assets.keys()) == expected_keys, f"Pixel asset key mismatch: {set(pixel_assets.keys()) ^ expected_keys}"

for key, record in pixel_assets.items():
    source, ios, android = (root / record[k] for k in ("source", "ios", "android"))
    original = source.read_bytes()
    assert hashlib.sha256(original).hexdigest() == record["sha256"], f"SHA mismatch for {key}"
    assert original == ios.read_bytes() == android.read_bytes(), f"Byte parity mismatch for {key}"
    with Image.open(source) as image:
        assert list(image.size) == record["size"], f"Size mismatch for {key}"
        if not key.startswith("room_"):
            assert image.mode == "RGBA", f"Expected RGBA sprite for {key}"
            assert all(image.getpixel(pt)[3] == 0 for pt in (
                (0, 0), (image.width - 1, 0), (0, image.height - 1), (image.width - 1, image.height - 1),
            )), f"Non-transparent corner in {key}"
    catalog = json.loads((ios.parent / "Contents.json").read_text())
    assert catalog["images"][0]["filename"] == ios.name, f"Contents.json mismatch for {key}"

# 2. Keep legacy archive absence checks clean (no stale Rue assets).
assert not list((root / "RoomDNS/Assets.xcassets").glob("OffzoneRue-*"))
assert not list((root / "android/app/src/main/res/drawable-nodpi").glob("rue_*.png"))

print("PASS: 19 16-bit Pixel Nook assets (2 rooms + 9 cat sprites + 8 decor items), alpha, hashes and iOS/Android parity")
