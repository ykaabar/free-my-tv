# Desktop simulation of the photo wall (python3 tools/preview_wall.py <folder>, needs Pillow and numpy), from the values
# in WallView (SLOTS, light(), drawWords, drawLamp). Update it with every change to that screen: it renders the pictures
# the design canvas shows. The prints are the app's own landscapes: a family's photos never leave its TV.
import math
import os
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont
A = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "assets") + "/"
W, H, M, BASE, WHITE, PAINT = 1920, 1080, 96, 984, (255, 255, 255), (168, 70, 52)
SLOTS = [(650, 150, 370, 520), (1070, 96, 500, 350), (1070, 494, 300, 330), (1418, 494, 406, 290), (1618, 150, 206, 296)]
PHOTOS = ["day", "sunset", "dawn", "night", "dawn"]
SWATCHES = [("Blanc chaud", (255, 201, 138)), ("Blanc", (243, 241, 234)), ("Bleu nuit", (47, 75, 216)),
            ("Violet", (139, 63, 217)), ("Rouge", (229, 72, 77)), ("Vert", (47, 179, 107))]
WORDS = ["Netflix", "Canal+", "TF1+", "Prime Video", "YouTube", "Tout", "Lumière", "Mise en veille", "Paramètres"]
YY, XX = np.mgrid[0:H, 0:W].astype(np.float32)


def font(size, weight=700):
    f = ImageFont.truetype(A + "fonts/BricolageGrotesque.ttf", round(size))
    f.set_variation_by_axes([{"opsz": 96 if weight == 800 else 40, "wdth": 100, "wght": weight}[n] for n in ("opsz", "wght", "wdth")])
    return f


def text(im, x, y, s, size, weight=700, fill=WHITE, anchor="ls"):
    ImageDraw.Draw(im).text((x, y), s, font=font(size, weight), fill=fill, anchor=anchor)


def crop(p, w, h):
    cw = min(p.width, round(p.height * w / h)); ch = min(p.height, round(cw * h / w))
    x, y = (p.width - cw) // 2, round((p.height - ch) * .35)
    return p.crop((x, y, x + cw, y + ch)).resize((w, h), Image.LANCZOS)


def photo(name): return Image.open(f"{A}scenes/{name}.jpg").convert("RGB")


def blurred(shape, radius): return shape.filter(ImageFilter.GaussianBlur(radius * .577 + .5))   # BlurMaskFilter's radius


def paint(): return Image.new("RGB", (W, H), PAINT)


def wall(clock, light, sun):
    im = paint(); d = ImageDraw.Draw(im); dx, dy = (26, 30) if sun else (0, 34)
    for (x, y, w, h), p in zip(SLOTS, PHOTOS):
        s = Image.new("L", (W, H)); ImageDraw.Draw(s).rectangle((x + dx, y + dy, x + w + dx, y + h + dy), fill=153 if sun else 140)
        im.paste((0, 0, 0), (0, 0), blurred(s, 20 if sun else 34))
        d.rectangle((x, y, x + w, y + h), fill=(250, 250, 248)); im.paste(crop(photo(p), w - 36, h - 36), (x + 18, y + 18))
    im = Image.fromarray(np.clip(np.asarray(im, np.float32) * light, 0, 255).astype("uint8"))
    ink = Image.fromarray((np.clip(light, 0, 1) * 255).astype("uint8")); mask = Image.new("L", (W, H))
    for s, y in zip(clock.split(":"), (440, 790)): text(mask, M - 8, y, s, 380, 800, 255)
    im.paste(ink, (0, 0), mask); return im


def words(im, focus):
    f = font(50); d = ImageDraw.Draw(im); x = M
    for i, s in enumerate(WORDS):
        w = d.textlength(s, font=f)
        if i == focus: d.rounded_rectangle((x - 30, 920, x + w + 30, 1010), radius=45, fill=WHITE)
        d.text((x, BASE), s, font=f, fill=(143, 54, 38) if i == focus else WHITE, anchor="ls"); x += w + 56


def evening(swatch=0, bright=70):
    g = np.exp(-YY / 330) * 1.25 + np.exp(-np.minimum(XX, W - XX) / 230) * .55 + np.exp(-(H - YY) / 120) * .25
    return .5 + g[..., None] * np.array(SWATCHES[swatch][1]) / 255 * (.35 + .65 * bright / 100)


def morning(hour=10.4):
    l = Image.new("L", (W, H)); d = ImageDraw.Draw(l)
    for i in range(3):
        for j in range(3):
            x, y = 640 + i * 400 - j * 150 + (hour - 10.4) * 90, -190 + j * 400 + i * 92
            d.polygon([(x, y), (x + 350, y + 80), (x + 215, y + 440), (x - 135, y + 360)], fill=255)
    return np.array((.70, .71, .76)) + np.asarray(blurred(l, 14), np.float32)[..., None] / 255 * np.array((.50, .44, .30))


def lamp(sel, bright):
    im = np.full((H, W, 3), 10, np.float32); x = M; power = .35 + .65 * bright / 100; at = 0
    for i, (_, c) in enumerate(SWATCHES):
        r = 300 if i == sel else 92; cx = x + r; d = np.hypot(XX - cx, YY - 470) / r
        a = (.82 / (1 + np.exp(np.minimum((d - 1) / .08, 60))) + .18 * np.exp(-(d / 1.3) ** 2))[..., None] * power
        im = im * (1 - a) + np.array(c) * a; at = cx if i == sel else at
        x += 2 * r + 16 + (60 if i == sel or i + 1 == sel else 0)
    im = Image.fromarray(im.astype("uint8")); name, c = SWATCHES[sel]
    ink = (28, 21, 18) if c[0] * .3 + c[1] * .59 + c[2] * .11 > 140 else WHITE
    text(im, at, 490, name, min(120, 120 * 480 / font(120).getlength(name)), 700, ink, "ms"); text(im, at, 575, f"{bright} %", 60, 700, ink, "ms")
    hint = "     ".join(("Haut et bas : luminosité", "Gauche et droite : couleur", "OK : éteindre", "OK maintenu : ambiances"))
    text(im, M, BASE, hint, min(42, 42 * (W - 2 * M) / font(42).getlength(hint))); return im


def opened(back):
    im = back.resize((32, 18), Image.BILINEAR).resize((W, H), Image.BICUBIC).point(lambda v: int(v * .55)); p = photo("day")
    s = min(1340 / p.width, 790 / p.height); w, h = round(p.width * s), round(p.height * s); x, y = 796 - w // 2, 505 - h // 2
    ImageDraw.Draw(im).rectangle((x - 30, y - 30, x + w + 30, y + h + 30), fill=(250, 250, 248)); im.paste(p.resize((w, h), Image.LANCZOS), (x, y))
    text(im, W - M, 170, "19:47", 96, anchor="rs"); text(im, W - M, BASE, "14 août 2026", 40, anchor="rs"); return im


def main(out):
    os.makedirs(out, exist_ok=True)
    night = wall("19:47", evening(), False); shown = night.copy()
    text(night, M, 126, "2°, pluie vers 21:00", 50); words(night, 0); night.save(out + "/soir.jpg", quality=91)
    day = wall("10:24", morning(), True); text(day, M, 126, "3°, ensoleillé", 50); words(day, 4); day.save(out + "/matin.jpg", quality=91)
    lamp(3, 70).save(out + "/lumiere.jpg", quality=91); opened(shown).save(out + "/photo.jpg", quality=91)


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "out/wall")
