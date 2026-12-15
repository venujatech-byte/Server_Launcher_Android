"""Read the 3x reference images with Pillow. Coordinates and output are in dp."""
from pathlib import Path
from itertools import groupby
from PIL import Image

refs = sorted((Path(__file__).resolve().parents[1] / "docs/ui-reference").glob("*.png"))
assert len(refs) == 15
for path in refs:
    im = Image.open(path)
    assert im.size == (1236, 2676)
    def content(y):
        return any(im.getpixel((x,y)) != im.getpixel((0,0)) for x in (114,315,600,936))
    blocks = []
    for occupied, rows in groupby(range(300,2397), content):
        lines = list(rows)
        if occupied and len(lines) > 110:
            blocks.append((lines[0]/3, len(lines)/3))
    print(path.stem, "top/height", blocks)
    if path.name.startswith("001"):
        for label,x,y in [("blue",41,432),("folder",169,432),("purple",295,432),("green",50,592)]:
            pixels = im.crop(((x-12)*3,(y-12)*3,(x+12)*3,(y+12)*3)).getcolors(5184)
            print(label, "#"+bytes(max((n,c) for n,c in pixels if max(c)>180)[1]).hex())
        for label,x,y in [("card",16,116),("tile",16,408),("list",16,556)]:
            fill = im.getpixel((x*3+90,y*3))
            print(label,"radius",next(i for i in range(100) if im.getpixel((x*3+i,y*3))==fill)/3)
