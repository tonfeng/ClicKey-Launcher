"""Pixel launcher simulation - composited in Pillow, not in the browser.

Renders the adaptive layer, then applies the launcher's real mask:
the 108dp layer is cropped to the centre 72dp visible area and the mask
shape is applied to that region.
"""
import math
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import pixel as P  # noqa: E402
from PIL import Image, ImageDraw  # noqa: E402

OUT = "/tmp/icongen/qa/pixel"
SS = 4          # supersample factor


def render_layer(paths, size=1024, bg=P.M.LIME, mono=False, tag="layer"):
    """Render the adaptive layer to RGBA at `size` px."""
    sp = f"{OUT}/_{tag}.svg"
    _paths, k, cx, cy = P.all_paths()
    svg = P.svg_markup(paths, size, k, cx, cy, bg=bg)
    if mono:
        svg = svg.replace(f'fill="{P.M.INK}"', 'fill="#FFFFFF"')
        svg = svg.replace(f'stroke="{P.M.INK}"', 'stroke="#FFFFFF"')
    open(sp, "w").write(svg)
    out = f"{OUT}/_{tag}.png"
    subprocess.run([P.CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars",
                    f"--window-size={size},{size}", "--default-background-color=00000000",
                    f"--screenshot={out}", "file://" + sp], capture_output=True, timeout=180)
    return Image.open(out).convert("RGBA")


def apply_mask(layer, shape, out_size):
    """Crop the 108dp layer to the 72dp visible area, then mask it."""
    keep = 72.0 / 108.0
    side = int(layer.width * keep)
    off = (layer.width - side) // 2
    cropped = layer.crop((off, off, off + side, off + side))

    # supersampled mask
    m = Image.new("L", (side * SS, side * SS), 0)
    d = ImageDraw.Draw(m)
    if shape == "circle":
        d.ellipse((0, 0, side * SS - 1, side * SS - 1), fill=255)
    else:
        d.rounded_rectangle((0, 0, side * SS - 1, side * SS - 1),
                            radius=int(side * SS * 0.23), fill=255)
    m = m.resize((side, side), Image.LANCZOS)

    plate = Image.new("RGBA", (side, side), (0, 0, 0, 0))
    plate.paste(cropped, (0, 0), m)
    return plate.resize((out_size, out_size), Image.LANCZOS)


def main():
    os.makedirs(OUT, exist_ok=True)
    paths, k, cx, cy = P.all_paths()

    layer = render_layer(paths, 1024, bg=P.M.LIME, tag="layer")
    mono_layer = render_layer(paths, 1024, bg=None, mono=True, tag="mono")

    circle = apply_mask(layer, "circle", 512)
    squircle = apply_mask(layer, "squircle", 512)
    themed = apply_mask(mono_layer, "circle", 512)

    sheet = Image.new("RGB", (512 * 3 + 40, 700), (32, 32, 36))
    for i, (im, plate_col) in enumerate([
            (circle, (216, 242, 77, 255)),
            (squircle, (216, 242, 77, 255)),
            (themed, (32, 32, 36, 255))]):
        plate = Image.new("RGBA", im.size, plate_col)
        plate.alpha_composite(im)
        rgb = plate.convert("RGB")
        sheet.paste(rgb, (10 + i * 522, 10))
        for j, s in enumerate([96, 64, 48, 40, 32]):
            sheet.paste(rgb.resize((s, s), Image.LANCZOS),
                        (10 + i * 522 + j * 100, 540 + (96 - s)))
    sheet.save(f"{OUT}/sheet.png")
    print("ok", OUT)


if __name__ == "__main__":
    main()
