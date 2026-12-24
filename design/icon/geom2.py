"""Catmull-Rom -> cubic bezier helper for organic closed silhouettes."""
import math


def catmull(points, closed=True, tension=1.0):
    """Convert a list of (x, y) knots into a smooth cubic path string."""
    p = list(points)
    n = len(p)
    if n < 3:
        return ""
    segs = []
    rng = range(n) if closed else range(n - 1)
    for i in rng:
        p0 = p[(i - 1) % n] if closed else p[max(i - 1, 0)]
        p1 = p[i]
        p2 = p[(i + 1) % n]
        p3 = p[(i + 2) % n] if closed else p[min(i + 2, n - 1)]
        c1 = (p1[0] + (p2[0] - p0[0]) / 6.0 * tension,
              p1[1] + (p2[1] - p0[1]) / 6.0 * tension)
        c2 = (p2[0] - (p3[0] - p1[0]) / 6.0 * tension,
              p2[1] - (p3[1] - p1[1]) / 6.0 * tension)
        segs.append((c1, c2, p2))
    out = [f"M {p[0][0]:.1f} {p[0][1]:.1f}"]
    for c1, c2, e in segs:
        out.append(f"C {c1[0]:.1f} {c1[1]:.1f} {c2[0]:.1f} {c2[1]:.1f} {e[0]:.1f} {e[1]:.1f}")
    if closed:
        out.append("Z")
    return " ".join(out)
