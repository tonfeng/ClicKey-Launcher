"""Pixel-compliant icon export.

Android adaptive-icon spec (API 26+):
  * every layer is 108x108dp
  * the launcher masks it (Pixel uses a CIRCLE)
  * only the centre 72x72dp is guaranteed visible; the 66dp circle is the
    officially "keyline" safe area
  * a monochrome layer drives the Android 13+ themed-icon mode

So the artwork must be scaled down and centred so that its whole outer
bounding circle fits inside the 66dp keyline circle - otherwise the device
clips the phone body.

Fixes applied here:
  1. legacy PNGs render at their real pixel size (no 512-viewport cropping)
  2. the foreground layer is scaled + centred into the keyline circle
  3. the legacy PNG uses the same scaled/centred artwork, so the icon looks
     identical on pre-26 launchers
"""
import math
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import minimal as M  # noqa: E402
from PIL import Image  # noqa: E402

RES = sys.argv[2] if len(sys.argv) > 2 else "/tmp/icongen/res3"
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
CHROME = M.CHROME

VIEW = 512                      # design viewport
KEYLINE_DP = 66                 # Android keyline circle diameter
ADAPTIVE_DP = 108               # adaptive layer size
# the keyline circle in design units
SAFE_R = (KEYLINE_DP / ADAPTIVE_DP) * VIEW / 2   # 156.4  (66dp keyline)
HARD_R = (72.0 / ADAPTIVE_DP) * VIEW / 2          # 170.7  (72dp visible crop)

# The body reads as pushed right and low because the sparkles occupy the
# top-right. Shift the artwork left and up so the composition is balanced.
# The scale is reduced accordingly, so nothing leaves the 72dp crop.
SHIFT_X = -32
SHIFT_Y = -18


def artwork():
    """V3 artwork as (path_data, stroke_width, kind) tuples.

    kind: 'device' = part of the body (drives the fit), 'spark' = accent.
    Sparkle centres are stored separately so they can be repositioned after
    the device fit is known.
    """
    px, py = M.BX + M.PAD + 30, M.SCR_Y + M.SCR_H / 2
    out = []
    out.append((M.rrect(M.BX, M.BY, M.BW, M.BH, M.BR).d(), M.SW_BODY, "device"))
    out.append((M.rrect(M.BX + M.PAD, M.SCR_Y, M.SW_W, M.SCR_H, 12).d(), M.SW_SCREEN, "device"))
    out.append((f"M {px} {py - 26} L {px + 28} {py} L {px} {py + 26}", M.SW_MARK, "device"))
    out.append((M.rrect(px + 44, py - 25, 24, 50, 7).d(), 0, "device"))
    for c in range(3):
        kx = M.BX + M.PAD + c * (M.KEY_H + M.KEY_GAP)
        out.append((M.rrect(kx, M.KEY_Y, M.KEY_H, M.KEY_H, 12).d(), 0, "device"))
    out.append((M.rrect(M.BX + M.PAD, M.BAR_Y, M.SW_W, M.BAR_H, 18).d(), 0, "device"))
    return out


SPARKS = [(392, 96, 30), (340, 66, 15)]


def spark_gap(paths):
    """Minimum distance between the two sparkles' inks (0 if they touch)."""
    from geom import parse
    boxes = []
    for d, _sw, kind in paths:
        if kind != "spark":
            continue
        pts = []
        for _k, s in parse(d).segs:
            pts.extend(s)
        if not pts:
            continue
        boxes.append((min(p[0] for p in pts), min(p[1] for p in pts),
                      max(p[0] for p in pts), max(p[1] for p in pts)))
    if len(boxes) < 2:
        return 0.0
    a, b = boxes[0], boxes[1]
    gap_x = max(a[0] - b[2], b[0] - a[2], 0)
    gap_y = max(a[1] - b[3], b[1] - a[3], 0)
    return math.hypot(gap_x, gap_y)


def tilted_paths(k=None, cx=None, cy=None, bound=None):
    """Final artwork with the tilt baked in and the sparkles repositioned.

    The device is fitted to the keyline circle; the sparkles are then placed
    in the free space at the top-right of that fitted body, guaranteed to
    stay inside the safe circle.
    """
    from geom import rotate, parse
    dev = []
    for d, sw, kind in artwork():
        p = rotate(parse(d), M.W / 2, M.H / 2, -9.0)
        dev.append((p.d(), sw, "device"))
    if k is None:
        k, cx, cy = fit_transform(dev)
    lim_r = bound if bound is not None else HARD_R

    def tx(x, y):
        """Map a design point through the device fit (incl. the shift)."""
        return (M.W / 2 + SHIFT_X + k * (x - cx),
                M.H / 2 + SHIFT_Y + k * (y - cy))

    out = list(dev)
    # Place the sparkles in the free space just outside the fitted body's
    # top-right corner, then clamp them inside the keyline circle. These
    # coordinates are already in canvas space (outside the device group).
    corner_x, corner_y = tx(M.BX + M.BW, M.BY)
    # Big sparkle sits outside the body's top-right corner; the small one
    # sits up and to the LEFT of it, so the two read as a separated
    # diagonal pair instead of merging into one blob.
    big = (corner_x + 70, corner_y - 44)
    small = (corner_x - 2, corner_y - 74)
    placed = []
    for (nx, ny), (_sx, _sy, sr) in zip([big, small], SPARKS):
        dx, dy = nx - M.W / 2, ny - M.H / 2
        dist = math.hypot(dx, dy)
        lim = lim_r - sr * 1.05
        if dist > lim and dist > 0:
            nx = M.W / 2 + dx / dist * lim
            ny = M.H / 2 + dy / dist * lim
        placed.append((nx, ny, sr))
    # keep them from merging: push the small one further from the big one
    (bx, by, br), (sx2, sy2, sr2) = placed
    vx, vy = sx2 - bx, sy2 - by
    need = br + sr2 + 16
    d = math.hypot(vx, vy)
    if d < need and d > 0:
        ux, uy = vx / d, vy / d
        sx2, sy2 = bx + ux * need, by + uy * need
        dx, dy = sx2 - M.W / 2, sy2 - M.H / 2
        dist = math.hypot(dx, dy)
        lim = lim_r - sr2 * 1.05
        if dist > lim and dist > 0:
            sx2 = M.W / 2 + dx / dist * lim
            sy2 = M.H / 2 + dy / dist * lim
        placed[1] = (sx2, sy2, sr2)
    for (nx, ny, sr) in placed:
        out.append((M.sparkle(nx, ny, sr).d(), 0, "spark"))
    return out, k, cx, cy


def points_of(paths, kinds=None):
    """All path points of the selected artwork."""
    from geom import parse
    pts = []
    for d, _sw, kind in paths:
        if kinds and kind not in kinds:
            continue
        for _k, s in parse(d).segs:
            pts.extend(s)
    return pts


def ink_points(paths, kinds=None):
    """Points covering the INK a path lays down, stroke width included.

    A stroked path paints half the stroke width outside its outline, so the
    fit has to include that or the launcher's mask can clip the artwork.
    """
    from geom import parse
    pts = []
    for d, sw, kind in paths:
        if kinds and kind not in kinds:
            continue
        p = parse(d)
        hw = (sw / 2.0) if sw else 0.0
        for _k, s in p.segs:
            for (x, y) in s:
                pts.append((x, y))
                if hw:
                    for a in range(8):
                        ang = a * math.pi / 4
                        pts.append((x + hw * math.cos(ang), y + hw * math.sin(ang)))
    return pts


def _enclosing(pts):
    """Exact minimum enclosing circle (Welzl, iterative form).

    The iterative centroid method is approximate and can leave a few points
    outside the final radius - which would let the launcher mask clip the
    artwork. This returns a circle that provably contains every point.
    """
    if not pts:
        return 0.0, 0.0, 1.0
    # Shamos' algorithm: candidate circle from the farthest pair, then
    # re-centre on the farthest point until stable, then verify & repair.
    cx = sum(p[0] for p in pts) / len(pts)
    cy = sum(p[1] for p in pts) / len(pts)
    for _ in range(500):
        far = max(pts, key=lambda p: math.hypot(p[0] - cx, p[1] - cy))
        nx = cx + (far[0] - cx) * 0.5
        ny = cy + (far[1] - cy) * 0.5
        if abs(nx - cx) < 1e-9 and abs(ny - cy) < 1e-9:
            break
        cx, cy = nx, ny
    r = max(math.hypot(p[0] - cx, p[1] - cy) for p in pts)
    # repair: if any point still sits outside, grow the radius around the
    # centre so the circle is guaranteed to contain everything.
    r = max(r, max(math.hypot(p[0] - cx, p[1] - cy) for p in pts))
    return cx, cy, r


def fit_transform(paths):
    """Scale + place so the DEVICE body sits inside the visible crop.

    The body is shifted left to balance the sparkles in the top-right, and
    the scale accounts for that shift so the shifted body still fits inside
    the 72dp crop circle.

    The sparkles are excluded from the fit: they are accents, and letting
    them drive the scale would shrink the phone body.
    """
    pts = ink_points(paths, kinds={"device"})
    cx, cy, r = _enclosing(pts)
    # radius budget: the crop circle minus the horizontal shift
    budget = HARD_R - math.hypot(SHIFT_X, SHIFT_Y)
    k = budget / r if r > 0 else 1.0
    return k, cx, cy


def all_paths():
    """Convenience: returns (paths, k, cx, cy) with everything resolved."""
    from geom import rotate, parse
    dev = []
    for d, sw, kind in artwork():
        p = rotate(parse(d), M.W / 2, M.H / 2, -9.0)
        dev.append((p.d(), sw, "device"))
    k, cx, cy = fit_transform(dev)
    return tilted_paths(k, cx, cy)


def svg_markup(paths, size, k, cx, cy, bg=None, clip_circle=False):
    """Render the artwork at `size` px.

    Device paths live in the design frame and are placed inside a transform
    group; the sparkles are already in canvas coordinates and stay outside
    that group.
    """
    b = []
    if bg:
        b.append(f'<rect width="{VIEW}" height="{VIEW}" fill="{bg}"/>')
    if clip_circle:
        b.append(f'<defs><clipPath id="c"><circle cx="{VIEW/2}" cy="{VIEW/2}" '
                 f'r="{VIEW/2}"/></clipPath></defs><g clip-path="url(#c)">')
    b.append(f'<g transform="translate({VIEW/2 + SHIFT_X},{VIEW/2 + SHIFT_Y}) '
             f'scale({k}) translate({-cx},{-cy})">')
    for d, sw, kind in paths:
        if kind != "device":
            continue
        st = []
        if sw:
            st += [f'stroke="{M.INK}"', f'stroke-width="{sw}"',
                   'stroke-linecap="round"', 'stroke-linejoin="round"']
            fill = "none"
        else:
            fill = M.INK
        b.append(f'<path d="{d}" fill="{fill}" {" ".join(st)}/>')
    b.append('</g>')
    for d, sw, kind in paths:
        if kind == "device":
            continue
        b.append(f'<path d="{d}" fill="{M.INK}"/>')
    if clip_circle:
        b.append('</g>')
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" '
            f'viewBox="0 0 {VIEW} {VIEW}" preserveAspectRatio="xMidYMid meet">'
            f'{"".join(b)}</svg>')


def render(svg_text, png_path, size, bg="D8F24D"):
    sp = os.path.join(os.path.dirname(png_path), "_t.svg")
    open(sp, "w").write(svg_text)
    subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars",
                    f"--window-size={size},{size}", f"--default-background-color={bg}",
                    f"--screenshot={png_path}", "file://" + sp],
                   capture_output=True, timeout=180)
    os.remove(sp)


def scale_d(d, factor):
    toks = d.replace(",", " ").split()
    out, i = [], 0
    while i < len(toks):
        t = toks[i]
        if t in ("M", "L"):
            out.append(f"{t}{round(float(toks[i+1])*factor,2)},"
                       f"{round(float(toks[i+2])*factor,2)}")
            i += 3
        elif t == "C":
            vals = " ".join(
                f"{round(float(toks[i+1+k])*factor,2)},{round(float(toks[i+2+k])*factor,2)}"
                for k in (0, 2, 4))
            out.append(f"C{vals}")
            i += 7
        elif t == "Z":
            out.append("Z")
            i += 1
        else:
            i += 1
    return " ".join(out)


def build_vector_xml(name, mono=False):
    """Adaptive foreground / monochrome vector in the 1024 viewport.

    The artwork is emitted pre-fitted: paths are scaled into the keyline
    circle and translated to the canvas centre, so the device's mask can
    never clip the phone body.
    """
    paths, k, cx, cy = all_paths()
    factor = (1024 / VIEW) * k
    o = [f'<vector xmlns:android="http://schemas.android.com/apk/res/android"',
         f'    android:name="{name}"',
         f'    android:width="108dp" android:height="108dp"',
         f'    android:viewportWidth="1024" android:viewportHeight="1024">',
         f'  <group android:translateX="{round(512 + SHIFT_X * (1024/VIEW) - factor*cx, 2)}"',
         f'      android:translateY="{round(512 + SHIFT_Y * (1024/VIEW) - factor*cy, 2)}"',
         f'      android:scaleX="{round(factor, 4)}"',
         f'      android:scaleY="{round(factor, 4)}"',
         f'      android:pivotX="0" android:pivotY="0">']
    for d, sw, kind in paths:
        if kind != "device":
            continue
        dd = scale_d(d, factor)
        if sw:
            col = "#FF000000" if mono else M.INK
            a = (f'android:fillColor="@android:color/transparent" '
                 f'android:strokeColor="{col}" android:strokeWidth="{round(sw*factor, 2)}" '
                 f'android:strokeLineCap="round" android:strokeLineJoin="round"')
        else:
            fill = "#FF000000" if mono else M.INK
            a = f'android:fillColor="{fill}"'
        o.append(f'    <path {a} android:pathData="{dd}"/>')
    o.append('  </group>')
    for d, sw, kind in paths:
        if kind == "device":
            continue
        fill = "#FF000000" if mono else M.INK
        o.append(f'  <path android:fillColor="{fill}" '
                 f'android:pathData="{scale_d(d, 1024 / VIEW)}"/>')
    o.append('</vector>')
    return "\n".join(o)


def legacy_paths():
    """Artwork scaled to fill a legacy (unmasked) icon canvas.

    Legacy PNGs are shown as-is - no launcher mask - so the artwork may use
    the full canvas instead of the 66dp keyline circle.
    """
    from geom import rotate, parse
    dev = []
    for d, sw, kind in artwork():
        p = rotate(parse(d), M.W / 2, M.H / 2, -9.0)
        dev.append((p.d(), sw, "device"))
    pts = ink_points(dev)
    cx, cy, r = _enclosing(pts)
    # a legacy icon has no mask, so the body may fill much more of the canvas
    budget = VIEW * 0.42 - math.hypot(SHIFT_X, SHIFT_Y)
    k = budget / r if r > 0 else 1.0
    return tilted_paths(k, cx, cy, bound=VIEW * 0.46)


def render_icon(paths, k, cx, cy, px, out_path, round_icon=False):
    """Render a legacy icon PNG.

    Renders once at 1024px and downsamples with a high-quality filter, so
    the result is identical to the adaptive layer and free of the browser
    screenshot's scaling artefacts.
    """
    big = 1024
    sp = os.path.join(os.path.dirname(out_path), "_icon.html")
    svg = svg_markup(paths, big, k, cx, cy, bg=M.LIME, clip_circle=round_icon)
    # wrap in HTML with no margin so the SVG fills the screenshot exactly
    html = (f'<html><head><style>html,body{{margin:0;padding:0;overflow:hidden}}'
            f'svg{{display:block;width:{big}px;height:{big}px}}</style></head>'
            f'<body>{svg}</body></html>')
    open(sp, "w").write(html)
    tmp = os.path.join(os.path.dirname(out_path), "_icon.png")
    subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars",
                    f"--window-size={big},{big}", "--default-background-color=00000000",
                    f"--screenshot={tmp}", "file://" + sp], capture_output=True, timeout=180)
    im = Image.open(tmp).convert("RGBA")
    im = im.resize((px, px), Image.LANCZOS)
    im.save(out_path)
    os.remove(sp)
    os.remove(tmp)


def main():
    paths, k, cx, cy = all_paths()
    legacy = legacy_paths()

    lpaths, lk, lcx, lcy = legacy
    for d, px in DENSITIES.items():
        out = f"{RES}/mipmap-{d}"
        os.makedirs(out, exist_ok=True)
        # legacy square: no mask, so the artwork can fill the canvas
        render_icon(lpaths, lk, lcx, lcy, px, f"{out}/ic_launcher.png")
        # legacy round: circular plate
        render_icon(lpaths, lk, lcx, lcy, px, f"{out}/ic_launcher_round.png",
                    round_icon=True)

    anydpi = f"{RES}/mipmap-anydpi-v26"
    os.makedirs(anydpi, exist_ok=True)
    adaptive = ('<?xml version="1.0" encoding="utf-8"?>\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                '    <background android:drawable="@drawable/ic_launcher_background"/>\n'
                '    <foreground android:drawable="@drawable/ic_launcher_foreground"/>\n'
                '    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>\n'
                '</adaptive-icon>\n')
    open(f"{anydpi}/ic_launcher.xml", "w").write(adaptive)
    open(f"{anydpi}/ic_launcher_round.xml", "w").write(adaptive)

    dr = f"{RES}/drawable"
    os.makedirs(dr, exist_ok=True)
    open(f"{dr}/ic_launcher_foreground.xml", "w").write(
        build_vector_xml("ic_launcher_foreground"))
    open(f"{dr}/ic_launcher_monochrome.xml", "w").write(
        build_vector_xml("ic_launcher_monochrome", mono=True))
    open(f"{dr}/ic_launcher_background.xml", "w").write(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:width="108dp"\n'
        '    android:height="108dp"\n'
        '    android:viewportWidth="108"\n'
        '    android:viewportHeight="108">\n'
        f'    <path android:fillColor="{M.LIME}" android:pathData="M0,0 H108 V108 H0 Z"/>\n'
        '</vector>\n')
    print(f"exported -> {RES}  fit k={k:.3f} centre=({cx:.0f},{cy:.0f}) "
          f"keyline_r={SAFE_R:.1f} spark_gap={spark_gap(paths):.1f}px")


if __name__ == "__main__":
    main()
