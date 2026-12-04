"""
Renders the Ghost Notes store and platform artwork from the same mark as the Android adaptive icon
(androidApp/src/main/res/drawable/ic_launcher_foreground.xml). Run from the project root:

    python docs/store/make_artwork.py

Needs Pillow. Outputs (committed, so building never needs Python):
  docs/store/icon-512.png                      Google Play hi-res icon (512 x 512, no transparency)
  docs/store/feature-graphic.png               Google Play feature graphic (1024 x 500)
  iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png   App Store / iOS icon (no alpha)
  iosApp/iosApp/Assets.xcassets/LaunchLogo.imageset/LaunchLogo{,@2x,@3x}.png  iOS launch screen mark
"""
import math
import os
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

BG = (0x0D, 0x12, 0x16)
ACCENT = (0x8E, 0xB8, 0x9D)
TEXT = (0xED, 0xF2, 0xF4)
TEXT2 = (0x8C, 0x9F, 0xA8)
GLOW_DEEP = (0x28, 0x46, 0x35)
GLOW_SLATE = (0x34, 0x45, 0x52)

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def ghost_outline():
    """The mark's outline in its 24-unit box: M5,20.5 L5,10 A7,7 0 0 1 19,10 L19,20.5 then the wavy hem."""
    pts = [(5, 20.5), (5, 10)]
    for i in range(1, 49):  # upper half-circle from (5,10) over the top to (19,10)
        a = math.pi - math.pi * i / 48
        pts.append((12 + 7 * math.cos(a), 10 - 7 * math.sin(a)))
    pts += [(19, 20.5), (16.7, 18.8), (14.3, 20.5), (12, 18.8), (9.7, 20.5), (7.3, 18.8), (5, 20.5)]
    return pts


def draw_mark(img, cx, cy, size, ss):
    """Draws the mark centred at (cx, cy) with the 24-unit box scaled to `size` px (already supersampled by ss)."""
    d = ImageDraw.Draw(img)
    k = size / 24.0
    ox, oy = cx - 12 * k, cy - 12 * k - 1.5 * k  # the outline sits slightly low in its box; centre it optically
    pts = [(ox + x * k, oy + y * k) for x, y in ghost_outline()]
    w = max(1, int(round(1.6 * k)))
    d.line(pts, fill=ACCENT, width=w, joint="curve")
    r = w / 2
    for x, y in pts:  # round caps/joins
        d.ellipse((x - r, y - r, x + r, y + r), fill=ACCENT)
    er = 1.0 * k
    for ex in (9.5, 14.5):
        x, y = ox + ex * k, oy + 10.55 * k
        d.ellipse((x - er, y - er, x + er, y + er), fill=TEXT)


def glow(img, cx, cy, radius, color, strength):
    layer = Image.new("RGB", img.size, (0, 0, 0))
    d = ImageDraw.Draw(layer)
    d.ellipse((cx - radius, cy - radius, cx + radius, cy + radius), fill=tuple(int(c * strength) for c in color))
    layer = layer.filter(ImageFilter.GaussianBlur(radius * 0.45))
    return ImageChops.add(img, layer)


def icon(size):
    ss = 4
    s = size * ss
    img = Image.new("RGB", (s, s), BG)
    img = glow(img, s * 0.5, s * 0.5, s * 0.38, GLOW_DEEP, 0.55)
    draw_mark(img, s / 2, s / 2, s * 0.62, ss)
    return img.resize((size, size), Image.LANCZOS)


def launch_logo(size):
    ss = 4
    s = size * ss
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    draw_mark(img, s / 2, s / 2, s * 0.9, ss)
    return img.resize((size, size), Image.LANCZOS)


def feature_graphic():
    w, h, ss = 1024, 500, 2
    img = Image.new("RGB", (w * ss, h * ss), BG)
    img = glow(img, w * ss * 0.18, h * ss * 0.2, h * ss * 0.9, GLOW_DEEP, 0.6)
    img = glow(img, w * ss * 0.92, h * ss * 0.85, h * ss * 0.8, GLOW_SLATE, 0.45)
    draw_mark(img, w * ss * 0.2, h * ss * 0.5, h * ss * 0.5, ss)
    d = ImageDraw.Draw(img)
    fonts = "C:/Windows/Fonts/"
    title = ImageFont.truetype(fonts + "segoeuil.ttf", 92 * ss)
    sub = ImageFont.truetype(fonts + "segoeui.ttf", 30 * ss)
    d.text((w * ss * 0.36, h * ss * 0.30), "Ghost Notes", font=title, fill=TEXT)
    d.text((w * ss * 0.365, h * ss * 0.56), "A personal layer of notes, sounds and", font=sub, fill=TEXT2)
    d.text((w * ss * 0.365, h * ss * 0.56 + 42 * ss), "memories on the real world.", font=sub, fill=TEXT2)
    return img.resize((w, h), Image.LANCZOS)


def main():
    store = os.path.join(ROOT, "docs", "store")
    os.makedirs(store, exist_ok=True)
    icon(512).save(os.path.join(store, "icon-512.png"), optimize=True)
    feature_graphic().save(os.path.join(store, "feature-graphic.png"), optimize=True)
    assets = os.path.join(ROOT, "iosApp", "iosApp", "Assets.xcassets")
    app_icon = os.path.join(assets, "AppIcon.appiconset")
    os.makedirs(app_icon, exist_ok=True)
    icon(1024).save(os.path.join(app_icon, "AppIcon-1024.png"), optimize=True)  # RGB: no alpha, as the App Store requires
    logo = os.path.join(assets, "LaunchLogo.imageset")
    os.makedirs(logo, exist_ok=True)
    for scale, name in ((1, "LaunchLogo.png"), (2, "LaunchLogo@2x.png"), (3, "LaunchLogo@3x.png")):
        launch_logo(96 * scale).save(os.path.join(logo, name), optimize=True)
    print("artwork written")


if __name__ == "__main__":
    main()
