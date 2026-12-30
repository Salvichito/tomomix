#!/usr/bin/env python3
"""Lets two toys of a core that keeps its state in C globals run at once
(two toys connected on one phone): the core is compiled twice, and each
thread says which of the two its calls are for (ios_*_use_copy).

Writes three kinds of files into each core's folder, all checked in:
  two_copies.h   renames everything the core shares between its files
  <file>_2.c     compiles <file>.c again, as the second copy
  copies.c       the functions of ios_*.h, passed on to one of the two

Run it after adding or removing a function that isn't static in one of
these cores (forgetting it ends in a linker error, never in a mix-up):
  python3 Tools/two_copies.py
Needs clang and nm.
"""
import os, re, subprocess, sys, tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
T18 = "T18_RADIO T18_LINK T18_LINK_IRSEQ T18_IDLE_MEMO T18_BL_STRICT T18_HLE_FILL T18_HLE_KEYFAST"
CORES = [  # folder, header, prefix, defines, files that hold no state
    ("T18EmuCore/Sources/CT18Emu", "ios_t18.h", "ios_t18", T18, ()),
    ("T7EmuCore/Sources/CT7Emu", "ios_t7.h", "ios_t7", "T7_VIDEO_CYCLES T7_FASTRUN T7_IDLE T7_LINK", ()),
    ("V3EmuCore/Sources/CV3Emu", "ios_v3.h", "ios_v3", "V3_TMFAST", ()),
    ("MixEmuCore/Sources/CMixEmu", "ios_mix.h", "ios_mix", "", ()),
    ("SmartEmuCore/Sources/CSmartEmu", "ios_smart.h", "ios_smart", "", ()),
    ("PixEmuCore/Sources/CPixEmu", "ios_pix.h", "ios_pix", "", ()),
    ("TamaLibCore/Sources/CTamaLib", "ios_hal.h", "ios_hal", "", ("icon_nav.c", "pixel_grid.c")),
]


# Functions of the core itself that something outside it calls.
EXTRA = {
    "ios_t7": ("t7.h", [("void", "t7_ram_write", "uint16_t addr, uint8_t v", ["addr", "v"])]),
    "ios_v3": ("v3cpu.h", [("uint32_t", "v3_pc", "void", [])]),  # the package's own test
}


def symbols(folder, files, defines):
    out = set()
    with tempfile.TemporaryDirectory() as tmp:
        for f in files:
            o = os.path.join(tmp, f + ".o")
            subprocess.run(["clang", "-std=gnu11", "-w", "-O0", "-DTOY_COPY=0", "-include", "stdint.h",
                            "-I" + os.path.join(ROOT, "Android/app/src/main/cpp/compat"),
                            "-I" + os.path.join(folder, "include"), "-I" + folder,
                            *["-D" + d for d in defines.split()], "-c", os.path.join(folder, f), "-o", o], check=True)
            for line in subprocess.run(["nm", "-g", o], check=True, capture_output=True, text=True).stdout.splitlines():
                kind, name = line.split()[-2:]
                if kind == "U":
                    continue
                out.add(name[1:] if sys.platform == "darwin" else name)
    return sorted(out)


def functions(header, prefix):
    text = re.sub(r"/\*.*?\*/", " ", open(header).read(), flags=re.S)
    text = re.sub(r"//.*", " ", text)
    text = re.sub(r"^\s*#.*$", "", text, flags=re.M)
    text = re.sub(r"(typedef struct|enum)[^{;]*\{[^}]*\}[^;]*;", "", text)
    found = []
    for part in text.split(";"):
        m = re.match(r"(.*?)\b(%s_\w+)\s*\((.*)\)$" % prefix, " ".join(part.split()))
        if not m or m[2].endswith("_use_copy"):
            continue
        params, depth, cur = [], 0, ""
        for c in m[3]:
            depth += (c == "(") - (c == ")")
            if c == "," and depth == 0:
                params.append(cur)
                cur = ""
            else:
                cur += c
        params.append(cur)
        names = []
        for p in params:
            p = p.strip()
            if p == "void":
                continue
            fp = re.search(r"\(\*(\w+)\)", p)
            names.append(fp[1] if fp else re.search(r"(\w+)\s*(\[[^\]]*\])?$", p)[1])
        found.append((m[1].strip(), m[2], m[3].strip(), names))
    return found


for folder, header, prefix, defines, shared in CORES:
    folder = os.path.join(ROOT, "Packages", folder)
    files = sorted(f for f in os.listdir(folder)
                   if f.endswith(".c") and not f.endswith("_2.c") and f != "copies.c" and f not in shared)
    names = symbols(folder, files, defines)
    with open(os.path.join(folder, "two_copies.h"), "w") as h:
        h.write("/* Written by Tools/two_copies.py, which says what it's for. No include\n"
                " * guard needed: every .c file of this core includes it once, first. */\n"
                "#ifndef TOY_COPY\n#define TOY_COPY 1\n#endif\n"
                "#if TOY_COPY\n"
                "#define TOY_JOIN2(name, n) name##_##n\n"
                "#define TOY_JOIN(name, n) TOY_JOIN2(name, n)\n")
        for n in names:
            h.write("#define %s TOY_JOIN(%s, TOY_COPY)\n" % (n, n))
        h.write("#endif\n")
    for f in files:
        with open(os.path.join(folder, f[:-2] + "_2.c"), "w") as c:
            c.write("/* The second toy's copy of %s (Tools/two_copies.py). */\n#define TOY_COPY 2\n#include \"%s\"\n" % (f, f))
    funcs = functions(os.path.join(folder, "include", header), prefix)
    extra_header, extra = EXTRA.get(prefix, (None, []))
    funcs += extra
    missing = [f[1] for f in funcs if f[1] not in names]
    if missing:
        sys.exit("%s: declared but not found: %s" % (header, missing))
    with open(os.path.join(folder, "copies.c"), "w") as c:
        c.write("/* Written by Tools/two_copies.py, which says what it's for. */\n#include \"%s\"\n%s\n"
                "static _Thread_local int s_copy;\n\n"
                "int %s_use_copy(int copy) {\n    int before = s_copy;\n    s_copy = copy;\n    return before;\n}\n" % (header, "#include \"%s\"\n" % extra_header if extra_header else "", prefix))
        for ret, name, params, args in funcs:
            call = "(%s)" % ", ".join(args)
            c.write("\n%s %s_1(%s);\n%s %s_2(%s);\n" % (ret, name, params, ret, name, params))
            c.write("%s %s(%s) {\n" % (ret, name, params))
            if ret == "void":
                c.write("    if (s_copy) %s_2%s; else %s_1%s;\n}\n" % (name, call, name, call))
            else:
                c.write("    return s_copy ? %s_2%s : %s_1%s;\n}\n" % (name, call, name, call))
    print("%s: %d names, %d functions" % (header, len(names), len(funcs)))
