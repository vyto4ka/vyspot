#!/usr/bin/env python3
"""Generate vyspot PNG launcher and store icons using 4x supersampled Pillow rendering.

Geometry matches assets/icon/vyspot.svg and Android adaptive VectorDrawables
in the 108x108 adaptive coordinate space (safe zone circle radius 33 around 54,54).
"""

from __future__ import annotations

import math
from pathlib import Path
from typing import Iterable, Tuple

from PIL import Image, ImageDraw

REPO_ROOT = Path(__file__).resolve().parent.parent
RES_DIR = REPO_ROOT / "android" / "app" / "src" / "main" / "res"

# Brand palette (vyto4ka/vysh & vyto4ka/vyttery family)
COLOR_BG = (0xFC, 0xE6, 0x75, 0xFF)      # #FCE675 warm duck yellow
COLOR_HEAD = (0x22, 0xA4, 0x5A, 0xFF)    # #22A45A flat emerald green
COLOR_DEEP = (0x14, 0x52, 0x3B, 0xFF)    # #14523B deep forest green
COLOR_BEAK = (0xFC, 0x71, 0x09, 0xFF)    # #FC7109 vivid orange
COLOR_EYE = (0x05, 0x05, 0x05, 0xFF)     # #050505 charcoal black

SUPERSAMPLE = 4

MIPMAP_SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}


def _cubic_bezier(
    p0: Tuple[float, float],
    p1: Tuple[float, float],
    p2: Tuple[float, float],
    p3: Tuple[float, float],
    steps: int = 32,
) -> list[Tuple[float, float]]:
    pts: list[Tuple[float, float]] = []
    for i in range(1, steps + 1):
        t = i / steps
        mt = 1.0 - t
        x = (
            (mt**3) * p0[0]
            + 3 * (mt**2) * t * p1[0]
            + 3 * mt * (t**2) * p2[0]
            + (t**3) * p3[0]
        )
        y = (
            (mt**3) * p0[1]
            + 3 * (mt**2) * t * p1[1]
            + 3 * mt * (t**2) * p2[1]
            + (t**3) * p3[1]
        )
        pts.append((x, y))
    return pts


def _arc_points(
    cx: float,
    cy: float,
    r: float,
    start_deg: float,
    end_deg: float,
    steps: int = 48,
) -> list[Tuple[float, float]]:
    pts: list[Tuple[float, float]] = []
    for i in range(steps + 1):
        deg = start_deg + (end_deg - start_deg) * (i / steps)
        rad = math.radians(deg)
        pts.append((cx + r * math.cos(rad), cy + r * math.sin(rad)))
    return pts


def _draw_thick_round_arc(
    draw: ImageDraw.ImageDraw,
    map_pt,
    scale: float,
    cx: float,
    cy: float,
    radius: float,
    half_angle_deg: float,
    stroke_width: float,
    color: Tuple[int, int, int, int],
) -> None:
    """Draw a circular arc centered upwards (-90 deg) with exact round end caps."""
    half_w = stroke_width / 2.0
    r_outer = radius + half_w
    r_inner = radius - half_w
    start_deg = -90.0 - half_angle_deg
    end_deg = -90.0 + half_angle_deg

    outer_pts = _arc_points(cx, cy, r_outer, start_deg, end_deg, steps=64)
    inner_pts = list(reversed(_arc_points(cx, cy, r_inner, start_deg, end_deg, steps=64)))
    poly = [map_pt(x, y) for x, y in (outer_pts + inner_pts)]
    draw.polygon(poly, fill=color)

    # Round end caps at both endpoints of the arc centerline
    cap_r = half_w * scale
    for deg in (start_deg, end_deg):
        rad = math.radians(deg)
        ex, ey = map_pt(cx + radius * math.cos(rad), cy + radius * math.sin(rad))
        draw.ellipse((ex - cap_r, ey - cap_r, ex + cap_r, ey + cap_r), fill=color)


def _draw_circle(
    draw: ImageDraw.ImageDraw,
    map_pt,
    scale: float,
    cx: float,
    cy: float,
    r: float,
    color: Tuple[int, int, int, int],
) -> None:
    px, py = map_pt(cx, cy)
    pr = r * scale
    draw.ellipse((px - pr, py - pr, px + pr, py + pr), fill=color)


def _beak_polygon() -> list[Tuple[float, float]]:
    """Exact polygon sampling of the SVG beak path:
    M 48.3,66.5 L 59.7,66.5 A 2.8,2.8 0 0,1 62.5,69.3
    C 62.5,72.8 58.9,75.0 54.0,75.0 C 49.1,75.0 45.5,72.8 45.5,69.3
    A 2.8,2.8 0 0,1 48.3,66.5 Z
    """
    pts: list[Tuple[float, float]] = [(48.3, 66.5), (59.7, 66.5)]
    pts.extend(_arc_points(59.7, 69.3, 2.8, -90.0, 0.0, steps=20)[1:])
    pts.extend(_cubic_bezier((62.5, 69.3), (62.5, 72.8), (58.9, 75.0), (54.0, 75.0), steps=32))
    pts.extend(_cubic_bezier((54.0, 75.0), (49.1, 75.0), (45.5, 72.8), (45.5, 69.3), steps=32))
    pts.extend(_arc_points(48.3, 69.3, 2.8, 180.0, 270.0, steps=20)[1:])
    return pts


def render_icon(
    size: int,
    *,
    viewport_origin: float = 18.0,
    viewport_span: float = 72.0,
    mask: str = "square",
) -> Image.Image:
    """Render vyspot icon at `size x size` using 4x supersampling.

    `viewport_origin=18, viewport_span=72` frames the adaptive icon's visible 72x72
    window out of the 108x108 master canvas.
    """
    hi = size * SUPERSAMPLE
    scale = hi / viewport_span

    def map_pt(x: float, y: float) -> Tuple[float, float]:
        return ((x - viewport_origin) * scale, (y - viewport_origin) * scale)

    img = Image.new("RGBA", (hi, hi), COLOR_BG)
    draw = ImageDraw.Draw(img, "RGBA")

    # 1. Outer hotspot arc (#14523B)
    _draw_thick_round_arc(
        draw, map_pt, scale,
        cx=54.0, cy=45.5, radius=18.0, half_angle_deg=44.0,
        stroke_width=4.5, color=COLOR_DEEP,
    )

    # 2. Inner hotspot arc (#FC7109)
    _draw_thick_round_arc(
        draw, map_pt, scale,
        cx=54.0, cy=45.5, radius=10.2, half_angle_deg=42.0,
        stroke_width=4.5, color=COLOR_BEAK,
    )

    # 3. Emitter dot / tuft (#14523B)
    _draw_circle(draw, map_pt, scale, cx=54.0, cy=43.8, r=2.6, color=COLOR_DEEP)

    # 4. Duck head / body (#22A45A): rect(32, 50, 44, 31, r=15)
    hx0, hy0 = map_pt(32.0, 50.0)
    hx1, hy1 = map_pt(76.0, 81.0)
    draw.rounded_rectangle(
        (hx0, hy0, hx1, hy1),
        radius=15.0 * scale,
        fill=COLOR_HEAD,
    )

    # 5. Eyes (#050505)
    _draw_circle(draw, map_pt, scale, cx=43.5, cy=62.5, r=3.5, color=COLOR_EYE)
    _draw_circle(draw, map_pt, scale, cx=64.5, cy=62.5, r=3.5, color=COLOR_EYE)

    # 6. Geometric beak (#FC7109)
    beak_pts = [map_pt(x, y) for x, y in _beak_polygon()]
    draw.polygon(beak_pts, fill=COLOR_BEAK)

    # Apply shape mask for legacy launcher icons if requested
    if mask == "circle":
        alpha = Image.new("L", (hi, hi), 0)
        adraw = ImageDraw.Draw(alpha)
        adraw.ellipse((0, 0, hi - 1, hi - 1), fill=255)
        img.putalpha(alpha)
    elif mask == "rounded":
        alpha = Image.new("L", (hi, hi), 0)
        adraw = ImageDraw.Draw(alpha)
        adraw.rounded_rectangle((0, 0, hi - 1, hi - 1), radius=hi * 0.22, fill=255)
        img.putalpha(alpha)
    elif mask != "square":
        raise ValueError(f"Unknown mask: {mask}")

    return img.resize((size, size), Image.Resampling.LANCZOS)


def _save_png(image: Image.Image, path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    image.save(path, format="PNG", optimize=True)
    print(f"[generate_icons] Wrote {path.relative_to(REPO_ROOT)} ({image.size[0]}x{image.size[1]}, {path.stat().st_size} bytes)")


def main() -> None:
    # 512x512 full-bleed square store / docs icons
    store_icon = render_icon(512, mask="square")
    store_targets: Iterable[Path] = (
        REPO_ROOT / "docs" / "images" / "icon.png",
        REPO_ROOT / "fastlane" / "metadata" / "android" / "ru-RU" / "images" / "icon.png",
        REPO_ROOT / "fastlane" / "metadata" / "android" / "en-US" / "images" / "icon.png",
    )
    for target in store_targets:
        _save_png(store_icon, target)

    # Android mipmap fallback icons (rounded-square & circle)
    for folder, px in MIPMAP_SIZES.items():
        _save_png(render_icon(px, mask="rounded"), RES_DIR / folder / "ic_launcher.png")
        _save_png(render_icon(px, mask="circle"), RES_DIR / folder / "ic_launcher_round.png")


if __name__ == "__main__":
    main()
