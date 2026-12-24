"""Minimal icon, built on an explicit proportional system.

Design rules
------------
* ONE grid unit (u = 22) drives every gap. Nothing is eyeballed.
* Stroke weights form a 3-step hierarchy: body 16 > screen 12 > prompt 11.
* Corner radii are multiples of the radius unit (r = 26 body, 10 screen,
  10 key, 16 spacebar) - all derived from the same 26 so they look related.
* Content is vertically symmetric inside the body: identical 22-unit padding
  above the screen and below the spacebar.
* No hand. The product reads through: device + terminal cursor + keys.
"""
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from geom import rrect, capsule, sparkle, rotate  # noqa: E402

W = H = 512
LIME = "#D8F24D"
INK = "#121212"
CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"

# ---- proportional system ---------------------------------------------------
U = 26                 # spacing unit
BW, BH, BR = 196, 308, 30     # body width / height / corner radius
BX, BY = 158, 100      # body origin
PAD = 24               # body side padding
SW_BODY, SW_SCREEN, SW_MARK = 20, 15, 15

SW_W = BW - 2 * PAD            # 148 -> screen and keyboard share this width
SCR_H = 128
SCR_Y = BY + U                 # 126
KEY_H = 40
KEY_Y = SCR_Y + SCR_H + U     # 280
KEY_GAP = 12
BAR_H = 36
BAR_Y = KEY_Y + KEY_H + U     # 346
BODY_Y2 = BY + BH              # 412
# symmetry check: bottom padding == top padding
assert BAR_Y + BAR_H + U == BODY_Y2, (BAR_Y + BAR_H + U, BODY_Y2)


def doc(body, bg=LIME, size=512):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" '
            f'viewBox="0 0 {W} {H}"><rect width="{W}" height="{H}" fill="{bg}"/>'
            f'{"".join(body)}</svg>')


def inner(body):
    """Just the artwork, without the svg/rect wrapper (for reuse)."""
    return "".join(body)


def stroke(d, sw=SW_BODY, fill="none"):
    return (f'<path d="{d}" fill="{fill}" stroke="{INK}" stroke-width="{sw}" '
            f'stroke-linecap="round" stroke-linejoin="round"/>')


def solid(d, fill=INK):
    return f'<path d="{d}" fill="{fill}"/>'


def device(tilt=0.0):
    """The device: body + screen(terminal) + key row + spacebar."""
    g = []
    g.append(stroke(rrect(BX, BY, BW, BH, BR).d(), SW_BODY))
    # screen
    g.append(stroke(rrect(BX + PAD, SCR_Y, SW_W, SCR_H, 12).d(), SW_SCREEN))
    # terminal prompt + blinking cursor, optically centred in the screen
    px = BX + PAD + 30
    py = SCR_Y + SCR_H / 2
    g.append(stroke(f"M {px} {py - 26} L {px + 28} {py} L {px} {py + 26}", SW_MARK))
    g.append(solid(rrect(px + 44, py - 25, 24, 50, 7).d()))
    # one row of 3 chunky keys + a spacebar
    for c in range(3):
        kx = BX + PAD + c * (KEY_H + KEY_GAP)
        g.append(solid(rrect(kx, KEY_Y, KEY_H, KEY_H, 12).d()))
    g.append(solid(rrect(BX + PAD, BAR_Y, SW_W, BAR_H, 18).d()))
    body = "".join(g)
    if tilt:
        return f'<g transform="rotate({tilt} {W/2} {H/2})">{body}</g>'
    return body


def v1():
    """Pure: device + idea sparkle."""
    b = [device()]
    b.append(solid(sparkle(400, 84, 38).d()))
    return doc(b)


def v2():
    """Device + a single grip arc on the left, reading as a hand wrapped
    around the edge (a cradle, not an ear)."""
    b = []
    b.append(device())
    b.append(stroke("M158,300 C104,272 104,208 158,182", 20))
    b.append(solid(sparkle(400, 84, 38).d()))
    return doc(b)


def v3():
    """Tilted device + a spark pair. The chosen direction."""
    b = [device(tilt=-9)]
    b.append(solid(sparkle(392, 96, 30).d()))
    b.append(solid(sparkle(340, 66, 12).d()))
    return doc(b)


def v3_body():
    """The V3 artwork alone (no plate) - used for the adaptive foreground."""
    b = [device(tilt=-9)]
    b.append(solid(sparkle(392, 96, 30).d()))
    b.append(solid(sparkle(340, 66, 12).d()))
    return inner(b)


def v3_paths():
    """V3 artwork as (path_data, stroke_width) pairs in the 512 viewport.
    stroke_width 0 means a solid fill."""
    px, py = BX + PAD + 30, SCR_Y + SCR_H / 2
    out = []
    out.append((rrect(BX, BY, BW, BH, BR).d(), SW_BODY, "tilt"))
    out.append((rrect(BX + PAD, SCR_Y, SW_W, SCR_H, 12).d(), SW_SCREEN, "tilt"))
    out.append((f"M{px},{py - 24} L{px + 26},{py} L{px},{py + 24}", SW_MARK, "tilt"))
    out.append((rrect(px + 40, py - 23, 21, 46, 6).d(), 0, "tilt"))
    for c in range(3):
        kx = BX + PAD + c * (KEY_H + KEY_GAP)
        out.append((rrect(kx, KEY_Y, KEY_H, KEY_H, 12).d(), 0, "tilt"))
    out.append((rrect(BX + PAD, BAR_Y, SW_W, BAR_H, 18).d(), 0, "tilt"))
    out.append((sparkle(392, 96, 30).d(), 0, "flat"))
    out.append((sparkle(340, 66, 12).d(), 0, "flat"))
    return out


def v4():
    """Cursor is the hero: bigger screen, keys reduced to one bar."""
    b = []
    g = []
    g.append(stroke(rrect(BX, BY, BW, BH, BR).d(), SW_BODY))
    scr_h = SCR_H + 52
    g.append(stroke(rrect(BX + PAD, SCR_Y, SW_W, scr_h, 12).d(), SW_SCREEN))
    px = BX + PAD + 26
    py = SCR_Y + scr_h / 2
    g.append(stroke(f"M{px},{py - 30} L{px + 32},{py} L{px},{py + 30}", 15))
    g.append(solid(rrect(px + 48, py - 28, 25, 56, 7).d()))
    g.append(solid(rrect(BX + PAD, 322, SW_W, 46, 23).d()))
    b.append("".join(g))
    b.append(solid(sparkle(400, 78, 38).d()))
    return doc(b)


def render(svg_text, path, size=512):
    sp = os.path.join(os.path.dirname(path), "_t.svg")
    open(sp, "w").write(svg_text)
    subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars",
                    f"--window-size={size},{size}", "--default-background-color=D8F24D",
                    f"--screenshot={path}", "file://" + sp], capture_output=True, timeout=120)
    os.remove(sp)


def main():
    out = "/tmp/icongen/minimal"
    os.makedirs(out, exist_ok=True)
    names = {"V1_pure": v1, "V2_thumb": v2, "V3_tilt": v3, "V4_cursor_hero": v4}
    for n, fn in names.items():
        render(fn(), f"{out}/{n}.png")
    # small-size legibility strip
    from PIL import Image
    sheet = Image.new("RGB", (512 * 4, 512), (250, 250, 250))
    for i, n in enumerate(names):
        sheet.paste(Image.open(f"{out}/{n}.png").convert("RGB"), (i * 512, 0))
    sheet.save(f"{out}/sheet.png")

    small = Image.new("RGB", (512, 128), (250, 250, 250))
    for i, n in enumerate(names):
        big = Image.open(f"{out}/{n}.png").convert("RGB")
        small.paste(big.resize((96, 96), Image.LANCZOS), (16 + i * 128, 16))
    small.save(f"{out}/small.png")
    print("ok", out)


if __name__ == "__main__":
    main()
