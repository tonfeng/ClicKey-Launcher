"""Minimal path geometry helpers: cubic-bezier rounded shapes, no arc commands."""
import math

KAPPA = 0.5522847498307936


class P:
    def __init__(self):
        self.segs = []

    def M(self, x, y):
        self.segs.append(("M", [(x, y)]))

    def L(self, x, y):
        self.segs.append(("L", [(x, y)]))

    def C(self, c1, c2, p):
        self.segs.append(("C", [c1, c2, p]))

    def Z(self):
        self.segs.append(("Z", []))

    def d(self, prec=1):
        out = []
        for k, pts in self.segs:
            if k == "Z":
                out.append("Z")
            elif k == "C":
                out.append("C " + " ".join(f"{v:.{prec}f}" for v in pts[0] + pts[1] + pts[2]))
            else:
                out.append(f"{k} " + " ".join(f"{v:.{prec}f}" for v in pts[0]))
        return " ".join(out)


def transform(pts, cx, cy, deg):
    a = math.radians(deg)
    ca, sa = math.cos(a), math.sin(a)
    res = []
    for x, y in pts:
        dx, dy = x - cx, y - cy
        res.append((cx + dx * ca - dy * sa, cy + dx * sa + dy * ca))
    return res


def rotate(path, cx, cy, deg):
    out = P()
    for k, pts in path.segs:
        if k == "Z":
            out.segs.append(("Z", []))
        elif k == "C":
            t = transform(pts, cx, cy, deg)
            out.segs.append(("C", [t[0], t[1], t[2]]))
        else:
            t = transform(pts, cx, cy, deg)
            out.segs.append((k, [t[0]]))
    return out


def parse(d):
    """Parse a path string back into a Path (M/L/C/Z only).

    Tolerates both "M 12 34" and "M12,34" spellings.
    """
    p = P()
    toks = []
    for raw in d.replace(",", " ").split():
        # split a leading command letter off the token ("M12" -> "M", "12")
        while raw and raw[0].isalpha():
            cmd, raw = raw[0], raw[1:]
            if cmd in "MLCZ":
                toks.append(cmd)
            else:
                cmd = None
                break
        if raw:
            toks.append(raw)
    i = 0
    while i < len(toks):
        t = toks[i]
        if t == "M":
            p.segs.append(("M", [(float(toks[i + 1]), float(toks[i + 2]))]))
            i += 3
        elif t == "L":
            p.segs.append(("L", [(float(toks[i + 1]), float(toks[i + 2]))]))
            i += 3
        elif t == "C":
            p.segs.append(("C", [(float(toks[i + 1]), float(toks[i + 2])),
                                 (float(toks[i + 3]), float(toks[i + 4])),
                                 (float(toks[i + 5]), float(toks[i + 6]))]))
            i += 7
        elif t == "Z":
            p.segs.append(("Z", []))
            i += 1
        else:
            i += 1
    return p


def rrect(x, y, w, h, r):
    """Rounded rectangle via cubic beziers."""
    r = max(0.0, min(r, w / 2.0, h / 2.0))
    k = KAPPA * r
    p = P()
    p.M(x + r, y)
    p.L(x + w - r, y)
    p.C((x + w - r + k, y), (x + w, y + r - k), (x + w, y + r))
    p.L(x + w, y + h - r)
    p.C((x + w, y + h - r + k), (x + w - r + k, y + h), (x + w - r, y + h))
    p.L(x + r, y + h)
    p.C((x + r - k, y + h), (x, y + h - r + k), (x, y + h - r))
    p.L(x, y + r)
    p.C((x, y + r - k), (x + r - k, y), (x + r, y))
    p.Z()
    return p


def _arc(p, cx, cy, r, a0, a1):
    """Append a circular arc (cubic bezier approx) from angle a0 to a1."""
    sweep = a1 - a0
    steps = max(1, int(math.ceil(abs(sweep) / (math.pi / 2))))
    d = sweep / steps
    k = 4.0 / 3.0 * math.tan(d / 4.0)
    for i in range(steps):
        a = a0 + i * d
        b = a + d
        s = (cx + r * math.cos(a), cy + r * math.sin(a))
        e = (cx + r * math.cos(b), cy + r * math.sin(b))
        c1 = (s[0] - k * r * math.sin(a), s[1] + k * r * math.cos(a))
        c2 = (e[0] + k * r * math.sin(b), e[1] - k * r * math.cos(b))
        p.C(c1, c2, e)
    return p


def capsule(x1, y1, x2, y2, r1, r2=None):
    """Tapered capsule (stadium with different end radii): straight sides,
    round caps at both ends. Correctly constructed via circular arcs."""
    r2 = r1 if r2 is None else r2
    dx, dy = x2 - x1, y2 - y1
    L = math.hypot(dx, dy) or 1.0
    ux, uy = dx / L, dy / L
    px, py = -uy, ux
    au = math.atan2(uy, ux)
    p = P()
    p.M(x1 + px * r1, y1 + py * r1)
    p.L(x2 + px * r2, y2 + py * r2)
    _arc(p, x2, y2, r2, au + math.pi / 2, au - math.pi / 2)   # far cap, via +u
    p.L(x1 - px * r1, y1 - py * r1)
    _arc(p, x1, y1, r1, au - math.pi / 2, au - 3 * math.pi / 2)  # near cap, via -u
    p.Z()
    return p


def circle(cx, cy, r):
    k = KAPPA * r
    p = P()
    p.M(cx, cy - r)
    p.C((cx + k, cy - r), (cx + r, cy - k), (cx + r, cy))
    p.C((cx + r, cy + k), (cx + k, cy + r), (cx, cy + r))
    p.C((cx - k, cy + r), (cx - r, cy + k), (cx - r, cy))
    p.C((cx - r, cy - k), (cx - k, cy - r), (cx, cy - r))
    p.Z()
    return p


def sparkle(cx, cy, r):
    """Four-point concave star - the 'idea blink'."""
    p = P()
    p.M(cx, cy - r)
    p.C((cx + .10 * r, cy - .44 * r), (cx + .44 * r, cy - .10 * r), (cx + r, cy))
    p.C((cx + .44 * r, cy + .10 * r), (cx + .10 * r, cy + .44 * r), (cx, cy + r))
    p.C((cx - .10 * r, cy + .44 * r), (cx - .44 * r, cy + .10 * r), (cx - r, cy))
    p.C((cx - .44 * r, cy - .10 * r), (cx - .10 * r, cy - .44 * r), (cx, cy - r))
    p.Z()
    return p
