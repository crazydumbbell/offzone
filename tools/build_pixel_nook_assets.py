#!/usr/bin/env python3
"""Build byte-identical 16-bit Pixel Nook Room & Sprite assets for iOS and Android."""
from collections import deque
import hashlib
import json
from pathlib import Path
import sys
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ARCHIVE_DIR = ROOT / ".growth-design/mascots/2026-01-02-nook-pixel"
IOS_ASSETS = ROOT / "RoomDNS/Assets.xcassets"
ANDROID_DRAWABLES = ROOT / "android/app/src/main/res/drawable-nodpi"


def flood_remove_bg(img: Image.Image, tol: int = 24, soft: int = 12) -> Image.Image:
    """Remove uniform light sheet background via edge BFS while preserving interior pixels."""
    rgba = img.convert("RGBA")
    w, h = rgba.size
    px = rgba.load()

    # Sample corners & edge midpoints for robust uniform backdrop estimation.
    samples = [
        px[2, 2][:3], px[w - 3, 2][:3], px[2, h - 3][:3], px[w - 3, h - 3][:3],
        px[w // 2, 2][:3], px[w // 2, h - 3][:3],
    ]
    bg = tuple(sorted(c[i] for c in samples)[len(samples) // 2] for i in range(3))

    def dist(rgb):
        return max(abs(rgb[0] - bg[0]), abs(rgb[1] - bg[1]), abs(rgb[2] - bg[2]))

    visited = bytearray(w * h)
    q = deque()
    for x in range(w):
        for y in (0, h - 1):
            if dist(px[x, y][:3]) <= tol + soft:
                visited[y * w + x] = 1
                q.append((x, y))
    for y in range(h):
        for x in (0, w - 1):
            if not visited[y * w + x] and dist(px[x, y][:3]) <= tol + soft:
                visited[y * w + x] = 1
                q.append((x, y))

    mask = bytearray(w * h)
    while q:
        x, y = q.popleft()
        d = dist(px[x, y][:3])
        mask[y * w + x] = 2 if d <= tol else 1
        for nx, ny in ((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)):
            if 0 <= nx < w and 0 <= ny < h:
                idx = ny * w + nx
                if not visited[idx] and dist(px[nx, ny][:3]) <= tol + soft:
                    visited[idx] = 1
                    q.append((nx, ny))

    for y in range(h):
        for x in range(w):
            m = mask[y * w + x]
            if m == 2:
                px[x, y] = (0, 0, 0, 0)
            elif m == 1:
                # For crisp pixel art, snap fringe cleanly so there's zero hazy halo on dark backgrounds.
                r, g, b, _ = px[x, y]
                d = dist((r, g, b))
                if d < tol + soft * 0.6:
                    px[x, y] = (0, 0, 0, 0)
    return rgba


def find_sprite_boxes(rgba: Image.Image, min_area: int = 900, merge_gap: int = 18) -> list[tuple[int, int, int, int]]:
    """Find opaque connected sprite clusters (merging nearby floating icons like Zzz, !, heart)."""
    w, h = rgba.size
    px = rgba.load()
    # Downscale 2x for super-fast component discovery.
    sw, sh = w // 2, h // 2
    grid = bytearray(sw * sh)
    for y in range(sh):
        for x in range(sw):
            if px[x * 2, y * 2][3] > 20:
                grid[y * sw + x] = 1

    visited = bytearray(sw * sh)
    raw_boxes = []
    for y in range(sh):
        for x in range(sw):
            idx = y * sw + x
            if grid[idx] and not visited[idx]:
                q = deque([(x, y)])
                visited[idx] = 1
                x0 = x1 = x
                y0 = y1 = y
                count = 0
                while q:
                    cx, cy = q.popleft()
                    count += 1
                    if cx < x0: x0 = cx
                    if cx > x1: x1 = cx
                    if cy < y0: y0 = cy
                    if cy > y1: y1 = cy
                    for nx, ny in ((cx - 1, cy), (cx + 1, cy), (cx, cy - 1), (cx, cy + 1)):
                        if 0 <= nx < sw and 0 <= ny < sh:
                            nidx = ny * sw + nx
                            if grid[nidx] and not visited[nidx]:
                                visited[nidx] = 1
                                q.append((nx, ny))
                if count >= 12:  # keep tiny floating Zzz / ! / hearts for merging
                    raw_boxes.append([x0 * 2, y0 * 2, min(w, (x1 + 1) * 2), min(h, (y1 + 1) * 2), count * 4])

    # Merge tiny floating accents (Zzz, !, heart, sweat drop) into their nearest main sprite within merge_gap.
    merged = True
    while merged:
        merged = False
        for i in range(len(raw_boxes)):
            for j in range(i + 1, len(raw_boxes)):
                a, b = raw_boxes[i], raw_boxes[j]
                gap = merge_gap * (2 if min(a[4], b[4]) < min_area else 1)
                if not (a[2] + gap < b[0] or b[2] + gap < a[0] or a[3] + gap < b[1] or b[3] + gap < a[1]):
                    raw_boxes[i] = [min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3]), a[4] + b[4]]
                    raw_boxes.pop(j)
                    merged = True
                    break
            if merged:
                break

    boxes = [(b[0], b[1], b[2], b[3]) for b in raw_boxes if b[4] >= min_area]
    return boxes


def crop_normalize_pixel(rgba: Image.Image, box: tuple[int, int, int, int], pixel_grid: int = 48, out_size: int = 192) -> Image.Image:
    """Tightly crop sprite, quantize to crisp pixel grid, center bottom-aligned, and nearest-neighbor upscale."""
    pad = 2
    x0 = max(0, box[0] - pad)
    y0 = max(0, box[1] - pad)
    x1 = min(rgba.width, box[2] + pad)
    y1 = min(rgba.height, box[3] + pad)
    sub = rgba.crop((x0, y0, x1, y1))
    bbox = sub.getbbox()
    if bbox:
        sub = sub.crop(bbox)
    # Snap onto an authentic crisp pixel grid using NEAREST after centering.
    side = int(max(sub.width, sub.height) * 1.08)
    sq = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    ox = (side - sub.width) // 2
    oy = side - sub.height - max(1, side // 24)  # bottom-anchored so feet/furniture rest cleanly on floor!
    sq.paste(sub, (ox, oy), sub)
    # First downsample to authentic pixel grid with BOX/NEAREST feel (keeping crisp edges), then upscale NEAREST.
    small = sq.resize((pixel_grid, pixel_grid), Image.Resampling.NEAREST)
    # Clean semi-transparent pixels from small grid for 100% crisp pixel-art edges.
    spx = small.load()
    for y in range(pixel_grid):
        for x in range(pixel_grid):
            r, g, b, a = spx[x, y]
            spx[x, y] = (r, g, b, 255) if a >= 128 else (0, 0, 0, 0)
    return small.resize((out_size, out_size), Image.Resampling.NEAREST)


def normalize_room_bg(src: Path, pixel_w: int = 160, pixel_h: int = 90, scale: int = 4) -> Image.Image:
    """Normalize full-bleed 16:9 room background to authentic crisp nearest-neighbor pixel art."""
    img = Image.open(src).convert("RGB")
    # Center-crop to exact 16:9 if needed.
    tw = img.width
    th = int(round(tw * 9 / 16))
    if th <= img.height:
        top = (img.height - th) // 2
        img = img.crop((0, top, tw, top + th))
    else:
        nw = int(round(img.height * 16 / 9))
        left = (img.width - nw) // 2
        img = img.crop((left, 0, left + nw, img.height))
    small = img.resize((pixel_w, pixel_h), Image.Resampling.NEAREST)
    return small.resize((pixel_w * scale, pixel_h * scale), Image.Resampling.NEAREST)


def write_asset(key: str, img: Image.Image) -> dict:
    """Write byte-identical PNG to archive, iOS xcassets, and Android drawable-nodpi."""
    archive_png = ARCHIVE_DIR / "sprites" / f"nook_px_{key}.png"
    archive_png.parent.mkdir(parents=True, exist_ok=True)
    img.save(archive_png, "PNG", optimize=True)
    raw = archive_png.read_bytes()
    sha = hashlib.sha256(raw).hexdigest()

    ios_name = f"NookPixel-{key.replace('_', '-')}"
    ios_set = IOS_ASSETS / f"{ios_name}.imageset"
    ios_set.mkdir(parents=True, exist_ok=True)
    ios_png = ios_set / f"{ios_name}.png"
    ios_png.write_bytes(raw)
    (ios_set / "Contents.json").write_text(json.dumps({
        "images": [{"filename": ios_png.name, "idiom": "universal"}],
        "info": {"author": "xcode", "version": 1},
    }, indent=2) + "\n")

    ANDROID_DRAWABLES.mkdir(parents=True, exist_ok=True)
    and_png = ANDROID_DRAWABLES / f"nook_px_{key}.png"
    and_png.write_bytes(raw)

    return {
        "key": key,
        "source": str(archive_png.relative_to(ROOT)),
        "ios": str(ios_png.relative_to(ROOT)),
        "iosAssetName": ios_name,
        "android": str(and_png.relative_to(ROOT)),
        "size": list(img.size),
        "mode": img.mode,
        "sha256": sha,
    }


def main():
    if len(sys.argv) != 5:
        print("Usage: build_pixel_nook_assets.py <sheet1.jpg> <sheet2.jpg> <room_day.jpg> <room_night.jpg>")
        sys.exit(2)

    sheet1_path, sheet2_path, day_path, night_path = [Path(p) for p in sys.argv[1:]]
    records = {}

    # 1. Room backgrounds (Day & Night)
    records["room_day"] = write_asset("room_day", normalize_room_bg(day_path))
    records["room_night"] = write_asset("room_night", normalize_room_bg(night_path))

    # 2. Sheet 1: Bottom 44% holds Row 2 (5 cat poses) and Row 3 (4 furniture icons)
    s1 = Image.open(sheet1_path).convert("RGBA")
    # Slice Row 2 (y: 54%..80%) and Row 3 (y: 80%..100%) cleanly so diorama at top isn't included.
    r2_img = flood_remove_bg(s1.crop((0, int(s1.height * 0.54), s1.width, int(s1.height * 0.795))))
    r2_boxes = sorted(find_sprite_boxes(r2_img, min_area=1200, merge_gap=20), key=lambda b: b[0])
    print(f"Sheet 1 Row 2 boxes ({len(r2_boxes)}): {r2_boxes}")
    assert len(r2_boxes) == 5, f"Expected 5 cat sprites in Sheet 1 Row 2, got {len(r2_boxes)}"
    for key, box in zip(["cat_idle", "cat_walk", "cat_nap", "cat_play", "cat_guard"], r2_boxes):
        records[key] = write_asset(key, crop_normalize_pixel(r2_img, box, pixel_grid=48, out_size=192))

    r3_img = flood_remove_bg(s1.crop((0, int(s1.height * 0.795), s1.width, s1.height)))
    r3_boxes = sorted(find_sprite_boxes(r3_img, min_area=1000, merge_gap=20), key=lambda b: b[0])
    print(f"Sheet 1 Row 3 boxes ({len(r3_boxes)}): {r3_boxes}")
    assert len(r3_boxes) == 4, f"Expected 4 item sprites in Sheet 1 Row 3, got {len(r3_boxes)}"
    for key, box in zip(["item_tower", "item_cushion", "item_yarn", "item_fishbowl"], r3_boxes):
        records[key] = write_asset(key, crop_normalize_pixel(r3_img, box, pixel_grid=44, out_size=176))

    # 3. Sheet 2: Top row (4 extra cat poses) + Bottom row (4 extra furniture items)
    s2 = flood_remove_bg(Image.open(sheet2_path))
    s2_boxes = find_sprite_boxes(s2, min_area=1200, merge_gap=22)
    mid_y = s2.height * 0.50
    top_boxes = sorted([b for b in s2_boxes if (b[1] + b[3]) / 2 < mid_y], key=lambda b: b[0])
    bot_boxes = sorted([b for b in s2_boxes if (b[1] + b[3]) / 2 >= mid_y], key=lambda b: b[0])
    print(f"Sheet 2 Top boxes ({len(top_boxes)}): {top_boxes}")
    print(f"Sheet 2 Bot boxes ({len(bot_boxes)}): {bot_boxes}")
    assert len(top_boxes) == 4, f"Expected 4 extra cat sprites in Sheet 2 top row, got {len(top_boxes)}"
    assert len(bot_boxes) == 4, f"Expected 4 extra item sprites in Sheet 2 bottom row, got {len(bot_boxes)}"
    for key, box in zip(["cat_alert", "cat_temptation", "cat_celebrate", "cat_sleepy"], top_boxes):
        records[key] = write_asset(key, crop_normalize_pixel(s2, box, pixel_grid=48, out_size=192))
    for key, box in zip(["item_lamp", "item_plant", "item_rug", "item_clock"], bot_boxes):
        records[key] = write_asset(key, crop_normalize_pixel(s2, box, pixel_grid=44, out_size=176))

    # Write manifest
    manifest = {
        "version": "4.0-pixel",
        "count": len(records),
        "assets": records,
    }
    ARCHIVE_DIR.mkdir(parents=True, exist_ok=True)
    (ARCHIVE_DIR / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")

    # Build QA contact sheet on light + dark checkerboard strips
    qa = Image.new("RGB", (1280, 960), (244, 245, 247))
    day_im = Image.open(ROOT / records["room_day"]["source"]).resize((600, 338), Image.Resampling.NEAREST)
    night_im = Image.open(ROOT / records["room_night"]["source"]).resize((600, 338), Image.Resampling.NEAREST)
    qa.paste(day_im, (24, 20))
    qa.paste(night_im, (656, 20))

    cat_keys = ["cat_idle", "cat_walk", "cat_nap", "cat_play", "cat_guard", "cat_alert", "cat_temptation", "cat_celebrate", "cat_sleepy"]
    for i, k in enumerate(cat_keys):
        x = 24 + i * 136
        y = 390
        qa.paste(Image.new("RGB", (128, 128), (246, 247, 248)), (x, y))
        qa.paste(Image.new("RGB", (64, 128), (20, 23, 28)), (x + 64, y))
        sp = Image.open(ROOT / records[k]["source"]).resize((128, 128), Image.Resampling.NEAREST)
        qa.paste(sp, (x, y), sp)

    item_keys = ["item_cushion", "item_yarn", "item_tower", "item_fishbowl", "item_lamp", "item_plant", "item_rug", "item_clock"]
    for i, k in enumerate(item_keys):
        x = 24 + i * 152
        y = 560
        qa.paste(Image.new("RGB", (136, 136), (246, 247, 248)), (x, y))
        qa.paste(Image.new("RGB", (68, 136), (20, 23, 28)), (x + 68, y))
        sp = Image.open(ROOT / records[k]["source"]).resize((136, 136), Image.Resampling.NEAREST)
        qa.paste(sp, (x, y), sp)

    qa_path = Path("/Users/exchip/.gemini/antigravity-cli/brain/07b578af-10a3-4e79-b6cf-f97a3c08a8a9/scratch/pixel_pack_qa.png")
    qa.save(qa_path)
    print(f"SUCCESS: built {len(records)} byte-identical pixel assets for iOS & Android. QA -> {qa_path}")


if __name__ == "__main__":
    main()
