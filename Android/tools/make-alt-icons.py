#!/usr/bin/env python3
"""Makes the Android versions of the iOS alternate app icons.

Every TamaEmu-<id>.icon in TamaEmu/Resources uses the same five shapes as the
main icon; only the background, the frame and the three dots change colour.
So each Android icon is the main foreground (res/drawable/ic_launcher_foreground.xml)
with the frame + dots recoloured, plus its own background, plus an adaptive
icon in mipmap-anydpi that reuses the main foreground as its monochrome
layer (themed icons look the same whichever colour is picked).

Re-run after editing an .icon on the iOS side:
    python3 Android/tools/make-alt-icons.py
Then add the id to AppIcons.all and an <activity-alias> in the manifest.
"""
import json
import os

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
IOS = os.path.join(ROOT, "TamaEmu", "Resources")
RES = os.path.join(ROOT, "Android", "app", "src", "main", "res")
IDS = ["yellow", "pastelorange", "fuchsia", "pastelpurple", "blueyellow", "clearblue", "white"]

# The frame and dots in the main foreground, both this colour.
MAIN_ACCENT = "#FFFFCC00"


def rgb(spec):
    """'display-p3:1,0.8,0,1' / 'gray:1,1' → (r, g, b) floats. P3 values are
    used as sRGB as-is, as the main icon's conversion did."""
    space, vals = spec.split(":")
    v = [float(x) for x in vals.split(",")]
    if "gray" in space:
        return (v[0], v[0], v[0])
    return tuple(max(0.0, min(1.0, c)) for c in v[:3])


def hexc(c):
    return "#FF%02X%02X%02X" % tuple(round(x * 255) for x in c)


def shade(c, k):
    """k > 0 lightens toward white, k < 0 darkens toward black."""
    if k >= 0:
        return tuple(x + (1 - x) * k for x in c)
    return tuple(x * (1 + k) for x in c)


def background(fill):
    """Returns (top, bottom) colours."""
    if "solid" in fill:
        c = rgb(fill["solid"])
        return c, c
    if "automatic-gradient" in fill:
        c = rgb(fill["automatic-gradient"])
        return shade(c, 0.14), shade(c, -0.06)
    a, b = (rgb(x) for x in fill["linear-gradient"])
    o = fill.get("orientation")
    # Default orientation runs top → bottom; the main icon's runs bottom → top.
    if o and o["start"]["y"] > o["stop"]["y"]:
        return b, a
    return a, b


def bg_xml(top, bottom):
    return (
        '<vector xmlns:android="http://schemas.android.com/apk/res/android" xmlns:aapt="http://schemas.android.com/aapt"\n'
        '    android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
        '  <path android:pathData="M0,0h108v108h-108z"><aapt:attr name="android:fillColor"><gradient android:type="linear" '
        'android:startX="54" android:startY="0" android:endX="54" android:endY="108">'
        f'<item android:offset="0" android:color="{hexc(top)}"/><item android:offset="1" android:color="{hexc(bottom)}"/>'
        "</gradient></aapt:attr></path>\n</vector>\n"
    )


def main():
    with open(os.path.join(RES, "drawable", "ic_launcher_foreground.xml")) as f:
        fg = f.read()
    assert fg.count(MAIN_ACCENT) == 2, "main foreground changed shape; update this script"
    frame_at = fg.index(MAIN_ACCENT)
    for icon_id in IDS:
        with open(os.path.join(IOS, f"TamaEmu-{icon_id}.icon", "icon.json")) as f:
            j = json.load(f)
        layers = {l["image-name"]: l for g in j["groups"] for l in g["layers"]}
        frame = hexc(rgb(layers["Frame.svg"]["fill"]["solid"]))
        dots = hexc(rgb(layers["4 – Layer 2.svg"]["fill"]["solid"]))
        # The frame comes first in the file, the dots second.
        out = fg[:frame_at] + frame + fg[frame_at + len(MAIN_ACCENT):]
        out = out.replace(MAIN_ACCENT, dots)
        with open(os.path.join(RES, "drawable", f"ic_launcher_{icon_id}_foreground.xml"), "w") as f:
            f.write(out)
        with open(os.path.join(RES, "drawable", f"ic_launcher_{icon_id}_background.xml"), "w") as f:
            f.write(bg_xml(*background(j["fill"])))
        with open(os.path.join(RES, "mipmap-anydpi", f"ic_launcher_{icon_id}.xml"), "w") as f:
            f.write(
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
                f'    <background android:drawable="@drawable/ic_launcher_{icon_id}_background" />\n'
                f'    <foreground android:drawable="@drawable/ic_launcher_{icon_id}_foreground" />\n'
                '    <monochrome android:drawable="@drawable/ic_launcher_foreground" />\n'
                "</adaptive-icon>\n"
            )
        print(icon_id, "frame", frame, "dots", dots)


if __name__ == "__main__":
    main()
