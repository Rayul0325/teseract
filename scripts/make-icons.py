#!/usr/bin/env python3
"""Makes the font with the signs of the editor out of Adobe's Spectrum 2 workflow icons (Apache-2.0).

    python3 scripts/make-icons.py <folder with the S2_Icon_*.svg files>

The files are in the npm package @adobe/spectrum-css-workflow-icons, version 5.0.0, under dist/assets/svg. Needs fontTools.
The names below are those in teseract.editor.ui.Ui.Sign, in the same order; the first one is the letter U+E000.
"""
import sys
from pathlib import Path

from fontTools.fontBuilder import FontBuilder
from fontTools.pens.areaPen import AreaPen
from fontTools.pens.boundsPen import BoundsPen
from fontTools.pens.cu2quPen import Cu2QuPen
from fontTools.pens.recordingPen import RecordingPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.ttGlyphPen import TTGlyphPen
from fontTools.svgLib.path import SVGPath

SIGNS = ["Play", "Pause", "StepBackward", "StepForward", "Undo", "Redo", "More", "ChevronLeft", "ChevronRight", "ChevronDown", "Close", "Delete", "Edit", "FolderOpen",
         "Filmstrip", "Image", "Add", "Visibility", "Location", "Settings", "AlertTriangle", "CheckmarkCircle", "PauseCircle", "Clock", "Camera", "First", "Last",
         "VisibilityOff", "Lock", "LockOpen", "GridTypeLines"]
FIRST, EM = 0xE000, 1000
# The files are drawn in a square of 20.
SCALE = EM / 20
TARGET = Path(__file__).resolve().parent.parent / "mod/fabric-26.4/src/main/resources/assets/teseract-editor/font/signs.ttf"


def contours(file):
    """What is drawn, as lists of the calls that draw it."""
    pen = RecordingPen()
    SVGPath(str(file)).draw(pen)
    all_of_them, now = [], []
    for call in pen.value:
        # A circle ends without a word about closing it.
        ends = call[0] in ("closePath", "endPath")
        now.append(("closePath", ()) if ends else call)
        if ends:
            all_of_them.append(now)
            now = []
    return all_of_them


def box(contour):
    pen = BoundsPen(None)
    for name, args in contour:
        getattr(pen, name)(*args)
    return pen.bounds


def inside(a, b):
    return a != b and a[0] >= b[0] and a[1] >= b[1] and a[2] <= b[2] and a[3] <= b[3]


def area(contour):
    pen = AreaPen()
    for name, args in contour:
        getattr(pen, name)(*args)
    return pen.value


def outer(all_of_them):
    """Only the outer edges: the sign is filled."""
    boxes = [box(one) for one in all_of_them]
    return [one for one, b in zip(all_of_them, boxes) if not any(inside(b, other) for other in boxes)]


def draw(all_of_them, pen, change=(1, 0, 0, 1, 0, 0)):
    """Every edge goes round in the direction that its depth asks for, whatever the file says."""
    boxes = [box(one) for one in all_of_them]
    for one, b in zip(all_of_them, boxes):
        depth = sum(inside(b, other) for other in boxes)
        flips = change[0] * change[3] < 0
        way = (area(one) > 0) ^ (depth % 2 == 1) ^ flips
        to = TransformPen(Cu2QuPen(pen, 0.6, reverse_direction=not way), (SCALE * change[0], 0, 0, -SCALE * change[3], SCALE * change[4], EM - SCALE * change[5]))
        for name, args in one:
            getattr(to, name)(*args)


def jump(folder, pen, mirrored):
    """To the first or the last moment: the filled triangle of Play against a bar. The set has no such sign."""
    play = outer(contours(folder / "S2_Icon_Play_20_N.svg"))
    x0, y0, x1, y1 = box(play[0])
    size = 0.78
    half, middle = (x1 - x0) * size, 10
    a, b = 3.6, 5.6
    if mirrored:
        draw(play, pen, (-size, 0, 0, size, b + 1.0 + half + x0 * size, middle - (y0 + y1) / 2 * size))
    else:
        draw(play, pen, (size, 0, 0, size, 20 - b - 1.0 - half - x0 * size, middle - (y0 + y1) / 2 * size))
        a, b = 20 - b, 20 - a
    bar = [("moveTo", ((a, 4.5),)), ("lineTo", ((b, 4.5),)), ("lineTo", ((b, 15.5),)), ("lineTo", ((a, 15.5),)), ("closePath", ())]
    draw([bar], pen)


def main(folder):
    glyphs, widths, letters = {".notdef": TTGlyphPen(None).glyph()}, {".notdef": (EM, 0)}, {}
    for i, name in enumerate(SIGNS):
        pen = TTGlyphPen(None)
        if name in ("First", "Last"):
            jump(folder, pen, name == "First")
        else:
            lines = contours(folder / f"S2_Icon_{name}_20_N.svg")
            draw(outer(lines) if name in ("Play", "Pause", "More") else lines, pen)
        glyphs[name], widths[name], letters[FIRST + i] = pen.glyph(), (EM, 0), name
    font = FontBuilder(EM, isTTF=True)
    font.setupGlyphOrder(list(glyphs))
    font.setupCharacterMap(letters)
    font.setupGlyf(glyphs)
    font.setupHorizontalMetrics(widths)
    font.setupHorizontalHeader(ascent=EM, descent=0)
    font.setupNameTable({"familyName": "Teseract signs", "styleName": "Regular", "copyright": "Adobe. Apache-2.0"})
    font.setupOS2(sTypoAscender=EM, sTypoDescender=0, usWinAscent=EM, usWinDescent=0)
    font.setupPost()
    font.font["head"].created = font.font["head"].modified = 0
    font.font.recalcTimestamp = False
    font.save(TARGET)
    print(f"{len(SIGNS)} signs, {TARGET.stat().st_size} bytes")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
