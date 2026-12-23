#!/usr/bin/env python3
"""Render checked-in Desktop SVG artwork into Android launcher assets.

Requires librsvg's rsvg-convert; generated PNGs are tracked, so ordinary Android
builds do not need an SVG renderer or access to the Desktop repository.
"""
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
RESOURCES = ROOT / "android" / "res"


def contents(source: Path) -> str:
    return source.read_text().split("<svg", 1)[1].split(">", 1)[1].rsplit("</svg>", 1)[0]


def render(svg: str, destination: Path, size: int | None = None) -> None:
    command = ["rsvg-convert", "-o", str(destination)]
    if size is not None:
        command.extend(["-w", str(size), "-h", str(size)])
    subprocess.run(command, input=svg.encode(), check=True)


def main() -> None:
    original = (ROOT / "public/icon.svg").read_text()
    artwork = contents(ROOT / "public/icon.svg")
    render(original, ROOT / "public/icon.png", 512)
    foreground = (
        '<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">'
        f'<g transform="translate(18 18) scale(0.5625)">{artwork}</g></svg>'
    )
    for density, scale in [("mdpi", 1), ("hdpi", 1.5), ("xhdpi", 2), ("xxhdpi", 3), ("xxxhdpi", 4)]:
        folder = RESOURCES / f"mipmap-{density}"
        for name in ["ic_launcher_artwork", "ic_launcher_round_artwork"]:
            render(original, folder / f"{name}.png", round(48 * scale))
        render(foreground, folder / "ic_launcher_foreground.png", round(108 * scale))
    banner = (
        '<svg xmlns="http://www.w3.org/2000/svg" width="640" height="360" viewBox="0 0 640 360">'
        '<rect width="640" height="360" rx="24" fill="#f6f5f4"/>'
        f'<g transform="translate(200 60) scale(1.875)">{artwork}</g></svg>'
    )
    render(banner, RESOURCES / "drawable-xhdpi/glasshaven_banner.png")
    symbolic = contents(ROOT / "public/icon-symbolic.svg")
    monochrome = (
        '<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">'
        f'<g transform="translate(18 18) scale(4.5)">{symbolic}</g></svg>'
    )
    render(monochrome, RESOURCES / "mipmap-xxxhdpi/ic_launcher_monochrome.png", 432)


if __name__ == "__main__":
    main()
