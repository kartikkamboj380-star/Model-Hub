"""Run from the repository root: python3 tools/render_logo.py"""
"""Render Model Hub premium logo preview (mirrors the Android vector drawable)."""
import math
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

S = 2048  # supersampled canvas
C = S / 2.0
R = S * 30 / 108.0          # orbit radius (30 units in 108 viewport)
CORE_R = S * 8.5 / 108.0
SAT_R = S * 5.2 / 108.0
SPOKE_W = S * 2.6 / 108.0

TEAL = (45, 212, 191)       # #2DD4BF
CYAN = (34, 211, 238)       # #22D3EE
SKY = (56, 189, 248)        # #38BDF8

def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))

def grad_color(t):
    if t < 0.55:
        return lerp(TEAL, CYAN, t / 0.55)
    return lerp(CYAN, SKY, (t - 0.55) / 0.45)

# ---- background: diagonal navy gradient + radial teal glow -----------------
yy, xx = np.mgrid[0:S, 0:S]
t = np.clip(((xx - C) + (C - yy)) / (2.0 * R) * 0.5 + 0.5, 0, 1).astype(np.float32)
top = np.array([10, 18, 32], dtype=np.float32)      # #0A1220
bot = np.array([15, 30, 51], dtype=np.float32)      # #0F1E33
bg = top[None, None, :] * (1 - t[..., None]) + bot[None, None, :] * t[..., None]
# radial glow behind emblem
d = np.sqrt((xx - C) ** 2 + (yy - C) ** 2)
glow = np.clip(1 - d / (S * 0.42), 0, 1) ** 2 * 0.20
bg += np.array([45, 212, 191], dtype=np.float32)[None, None, :] * glow[..., None] * 0.55
bg = np.clip(bg, 0, 255).astype(np.uint8)
img = Image.fromarray(bg, "RGB").convert("RGBA")

# ---- orbit ring (overlay layer, alpha-composited) ---------------------------
ring_layer = Image.new("RGBA", (S, S), (0, 0, 0, 0))
rd = ImageDraw.Draw(ring_layer)
ring_w = max(2, int(S * 1.1 / 108))
rd.ellipse([C - R, C - R, C + R, C + R], outline=(45, 212, 191, 70), width=ring_w)
img.alpha_composite(ring_layer)

# ---- gradient source (diagonal teal -> cyan -> sky) -------------------------
grad = np.zeros((S, S, 3), dtype=np.uint8)
tf = t.ravel()
cols = np.array([grad_color(float(v)) for v in tf[::1]], dtype=np.uint8).reshape(S, S, 3) \
    if False else None
# vectorized two-stop lerp
c0 = np.array(TEAL, dtype=np.float32); c1 = np.array(CYAN, dtype=np.float32); c2 = np.array(SKY, dtype=np.float32)
lo = t < 0.55
tt = np.where(lo, t / 0.55, (t - 0.55) / 0.45)[..., None]
grad = np.where(lo[..., None],
                c0[None, None, :] * (1 - tt) + c1[None, None, :] * tt,
                c1[None, None, :] * (1 - tt) + c2[None, None, :] * tt).astype(np.uint8)
grad_img = Image.fromarray(grad, "RGB").convert("RGBA")

# ---- mask: spokes (tapered) + satellites ------------------------------------
mask = Image.new("L", (S, S), 0)
md = ImageDraw.Draw(mask)
angles = [-90, -30, 30, 90, 150, 210]
nodes = []
for ang in angles:
    rad = math.radians(ang)
    nx, ny = C + R * math.cos(rad), C + R * math.sin(rad)
    nodes.append((nx, ny))
    # tapered spoke: polygon from near core to node
    ux, uy = math.cos(rad), math.sin(rad)
    px, py = -uy, ux
    sx, sy = C + ux * CORE_R * 0.55, C + uy * CORE_R * 0.55
    ex, ey = nx - ux * SAT_R * 0.4, ny - uy * SAT_R * 0.4
    w0, w1 = SPOKE_W * 0.62, SPOKE_W * 0.30
    md.polygon([(sx + px * w0, sy + py * w0), (sx - px * w0, sy - py * w0),
                (ex - px * w1, ey - py * w1), (ex + px * w1, ey + py * w1)], fill=255)
for (nx, ny) in nodes:
    md.ellipse([nx - SAT_R, ny - SAT_R, nx + SAT_R, ny + SAT_R], fill=255)

comp = Image.composite(grad_img, Image.new("RGBA", (S, S), (0, 0, 0, 0)), mask)
img.alpha_composite(comp)

# ---- specular highlights on satellites --------------------------------------
hl = Image.new("RGBA", (S, S), (0, 0, 0, 0))
hd = ImageDraw.Draw(hl)
hr = SAT_R * 0.20
for (nx, ny) in nodes:
    hx, hy = nx - SAT_R * 0.34, ny - SAT_R * 0.34
    hd.ellipse([hx - hr, hy - hr, hx + hr, hy + hr], fill=(255, 255, 255, 150))
hl = hl.filter(ImageFilter.GaussianBlur(S * 0.004))
img.alpha_composite(hl)

# ---- core orb: radial white -> teal, plus halo ring -------------------------
core = Image.new("RGBA", (S, S), (0, 0, 0, 0))
cd = ImageDraw.Draw(core)
steps = 72
ox, oy = C - CORE_R * 0.18, C - CORE_R * 0.22
for i in range(steps, 0, -1):
    f = i / steps
    col = lerp((255, 255, 255), (45, 212, 191), f ** 0.85)
    r = CORE_R * 1.3 * f
    cd.ellipse([ox - r, oy - r, ox + r, oy + r], fill=col + (255,))
core_mask = Image.new("L", (S, S), 0)
ImageDraw.Draw(core_mask).ellipse([C - CORE_R, C - CORE_R, C + CORE_R, C + CORE_R], fill=255)
core.putalpha(core_mask)
core = core.filter(ImageFilter.GaussianBlur(S * 0.0012))
img.alpha_composite(core)
# soft inner highlight on a separate layer
hl2 = Image.new("RGBA", (S, S), (0, 0, 0, 0))
hd2 = ImageDraw.Draw(hl2)
hl2_r = CORE_R * 0.26
hd2.ellipse([C - CORE_R * 0.34 - hl2_r, C - CORE_R * 0.38 - hl2_r,
             C - CORE_R * 0.34 + hl2_r, C - CORE_R * 0.38 + hl2_r], fill=(255, 255, 255, 100))
hl2 = hl2.filter(ImageFilter.GaussianBlur(S * 0.009))
img.alpha_composite(hl2)

ring_r = S * 12.5 / 108.0
halo = Image.new("RGBA", (S, S), (0, 0, 0, 0))
ImageDraw.Draw(halo).ellipse([C - ring_r, C - ring_r, C + ring_r, C + ring_r],
                             outline=(45, 212, 191, 150), width=max(2, int(S * 1.4 / 108)))
img.alpha_composite(halo)

img = img.resize((1024, 1024), Image.LANCZOS)
img.save("assets/logo/modelhub-logo-1024.png")

# rounded presentation tile + small-size legibility check
tile = Image.new("RGBA", (1024, 1024), (0, 0, 0, 0))
m = Image.new("L", (1024, 1024), 0)
ImageDraw.Draw(m).rounded_rectangle([0, 0, 1023, 1023], radius=225, fill=255)
tile.paste(img, (0, 0), m)
tile.save("assets/logo/modelhub-logo-preview.png")
img.resize((192, 192), Image.LANCZOS).save("assets/logo/modelhub-logo-small.png")
print("rendered")
