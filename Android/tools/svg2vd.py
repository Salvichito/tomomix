#!/usr/bin/env python3
"""Converts the iOS asset catalog's SVGs into Android VectorDrawables.

Covers what the app's art actually uses: path/circle/ellipse/rect, groups
with translate transforms, opacity, clip paths and linear gradients.

usage: svg2vd.py <in.svg> <out.xml>
"""
import re
import sys
import xml.etree.ElementTree as ET

NS = "{http://www.w3.org/2000/svg}"
A = "android:"


def strip(tag):
    return tag.replace(NS, "")


def num(v, default=0.0):
    if v is None:
        return default
    m = re.match(r"\s*(-?[\d.]+(?:e-?\d+)?)", v)
    return float(m.group(1)) if m else default


def color(c, opacity=1.0):
    if c is None or c == "none":
        return None
    c = c.strip()
    named = {"white": "#FFFFFF", "black": "#000000"}
    c = named.get(c.lower(), c)
    if c.startswith("#"):
        h = c[1:]
        if len(h) == 3:
            h = "".join(ch * 2 for ch in h)
        a = max(0, min(255, round(opacity * 255)))
        return "#%02X%s" % (a, h.upper())
    if c.startswith("url("):
        return c
    return None


def fmt(x):
    s = ("%.4f" % x).rstrip("0").rstrip(".")
    return s if s not in ("-0", "") else "0"


def ellipse_path(cx, cy, rx, ry):
    return (f"M{fmt(cx - rx)},{fmt(cy)}a{fmt(rx)},{fmt(ry)} 0 1,0 {fmt(2 * rx)},0"
            f"a{fmt(rx)},{fmt(ry)} 0 1,0 {fmt(-2 * rx)},0z")


def rect_path(x, y, w, h, rx, ry):
    if rx <= 0 and ry <= 0:
        return f"M{fmt(x)},{fmt(y)}h{fmt(w)}v{fmt(h)}h{fmt(-w)}z"
    rx = rx or ry
    ry = ry or rx
    rx = min(rx, w / 2)
    ry = min(ry, h / 2)
    return (f"M{fmt(x + rx)},{fmt(y)}h{fmt(w - 2 * rx)}a{fmt(rx)},{fmt(ry)} 0 0 1 {fmt(rx)},{fmt(ry)}"
            f"v{fmt(h - 2 * ry)}a{fmt(rx)},{fmt(ry)} 0 0 1 {fmt(-rx)},{fmt(ry)}h{fmt(-(w - 2 * rx))}"
            f"a{fmt(rx)},{fmt(ry)} 0 0 1 {fmt(-rx)},{fmt(-ry)}v{fmt(-(h - 2 * ry))}"
            f"a{fmt(rx)},{fmt(ry)} 0 0 1 {fmt(rx)},{fmt(-ry)}z")


def shape_d(el):
    t = strip(el.tag)
    if t == "path":
        return el.get("d")
    if t == "circle":
        r = num(el.get("r"))
        return ellipse_path(num(el.get("cx")), num(el.get("cy")), r, r)
    if t == "ellipse":
        return ellipse_path(num(el.get("cx")), num(el.get("cy")), num(el.get("rx")), num(el.get("ry")))
    if t == "rect":
        return rect_path(num(el.get("x")), num(el.get("y")), num(el.get("width")), num(el.get("height")),
                         num(el.get("rx")), num(el.get("ry")))
    return None


class Conv:
    def __init__(self, root):
        self.root = root
        self.clips = {}
        self.grads = {}
        for cp in root.iter(NS + "clipPath"):
            ds = [shape_d(c) for c in cp if shape_d(c)]
            self.clips[cp.get("id")] = " ".join(ds)
        for g in root.iter(NS + "linearGradient"):
            stops = []
            for s in g.iter(NS + "stop"):
                stops.append((num(s.get("offset"), 0), color(s.get("stop-color", "#000000"),
                                                             num(s.get("stop-opacity"), 1.0))))
            self.grads[g.get("id")] = (g.get("x1"), g.get("y1"), g.get("x2"), g.get("y2"), stops)

    def paint(self, attr, value, opacity, out, indent):
        if value is None or value == "none":
            return
        if value.startswith("url(#"):
            gid = value[5:-1]
            if gid not in self.grads:
                return
            x1, y1, x2, y2, stops = self.grads[gid]
            out.append(f'{indent}<aapt:attr name="{A}{attr}">')
            out.append(f'{indent}  <gradient {A}type="linear" {A}startX="{fmt(num(x1))}" {A}startY="{fmt(num(y1))}" '
                       f'{A}endX="{fmt(num(x2))}" {A}endY="{fmt(num(y2))}">')
            for off, c in stops:
                c2 = c
                if opacity < 1 and c:
                    a = int(c[1:3], 16) * opacity
                    c2 = "#%02X%s" % (round(a), c[3:])
                out.append(f'{indent}    <item {A}offset="{fmt(off)}" {A}color="{c2}"/>')
            out.append(f"{indent}  </gradient>")
            out.append(f"{indent}</aapt:attr>")

    def emit(self, el, out, indent, inherited, opacity):
        t = strip(el.tag)
        if t in ("defs", "clipPath", "linearGradient", "title", "desc"):
            return
        attrs = dict(inherited)
        for k in ("fill", "stroke", "stroke-width", "fill-rule", "stroke-linecap", "stroke-linejoin",
                  "fill-opacity", "stroke-opacity"):
            if el.get(k) is not None:
                attrs[k] = el.get(k)
        op = opacity * num(el.get("opacity"), 1.0)
        if t in ("g", "svg"):
            group_attrs = []
            tr = el.get("transform")
            if tr:
                m = re.match(r"translate\(\s*(-?[\d.]+)[\s,]*(-?[\d.]+)?\s*\)", tr)
                if m:
                    group_attrs.append(f'{A}translateX="{m.group(1)}" {A}translateY="{m.group(2) or 0}"')
            clip = el.get("clip-path")
            inner = indent
            opened = False
            if group_attrs or clip:
                out.append(f"{indent}<group {' '.join(group_attrs)}>")
                opened = True
                inner = indent + "  "
                if clip:
                    cid = clip[5:-1]
                    if self.clips.get(cid):
                        out.append(f'{inner}<clip-path {A}pathData="{self.clips[cid]}"/>')
            for c in el:
                self.emit(c, out, inner, attrs, op)
            if opened:
                out.append(f"{indent}</group>")
            return
        d = shape_d(el)
        if not d:
            return
        fill = attrs.get("fill", "#000000")
        stroke = attrs.get("stroke")
        fo = op * num(attrs.get("fill-opacity"), 1.0)
        so = op * num(attrs.get("stroke-opacity"), 1.0)
        line = [f'{indent}<path {A}pathData="{d}"']
        children = []
        fc = color(fill, fo) if fill and not fill.startswith("url(") else None
        if fc:
            line.append(f'{A}fillColor="{fc}"')
        elif fill and fill.startswith("url("):
            self.paint("fillColor", fill, fo, children, indent + "  ")
        if attrs.get("fill-rule") == "evenodd":
            line.append(f'{A}fillType="evenOdd"')
        if stroke and stroke != "none":
            sc = color(stroke, so) if not stroke.startswith("url(") else None
            if sc:
                line.append(f'{A}strokeColor="{sc}"')
            else:
                self.paint("strokeColor", stroke, so, children, indent + "  ")
            line.append(f'{A}strokeWidth="{fmt(num(attrs.get("stroke-width"), 1))}"')
            cap = attrs.get("stroke-linecap")
            if cap in ("round", "square", "butt"):
                line.append(f'{A}strokeLineCap="{cap}"')
            join = attrs.get("stroke-linejoin")
            if join in ("round", "bevel", "miter"):
                line.append(f'{A}strokeLineJoin="{join}"')
        if children:
            out.append(" ".join(line) + ">")
            out.extend(children)
            out.append(f"{indent}</path>")
        else:
            out.append(" ".join(line) + "/>")


def convert(src, dst):
    root = ET.parse(src).getroot()
    vb = [float(x) for x in re.split(r"[\s,]+", root.get("viewBox").strip())]
    w = num(root.get("width"), vb[2])
    h = num(root.get("height"), vb[3])
    conv = Conv(root)
    out = []
    body = []
    inherited = {}
    if root.get("fill"):
        inherited["fill"] = root.get("fill")
    ind = "  "
    if vb[0] or vb[1]:
        body.append(f'  <group {A}translateX="{fmt(-vb[0])}" {A}translateY="{fmt(-vb[1])}">')
        ind = "    "
    for c in root:
        conv.emit(c, body, ind, inherited, 1.0)
    if vb[0] or vb[1]:
        body.append("  </group>")
    out.append('<vector xmlns:android="http://schemas.android.com/apk/res/android"')
    out.append('    xmlns:aapt="http://schemas.android.com/aapt"')
    out.append(f'    android:width="{fmt(w)}dp" android:height="{fmt(h)}dp"')
    out.append(f'    android:viewportWidth="{fmt(vb[2])}" android:viewportHeight="{fmt(vb[3])}">')
    out.extend(body)
    out.append("</vector>")
    with open(dst, "w") as f:
        f.write("\n".join(out) + "\n")


if __name__ == "__main__":
    convert(sys.argv[1], sys.argv[2])
