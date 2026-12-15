"""Compare a fresh set of debug renders with the supplied 3x PNGs."""
from pathlib import Path
import sys
from PIL import Image, ImageChops, ImageStat

refs = Path(__file__).resolve().parents[1] / 'docs/ui-reference'
out = refs / 'diff'
out.mkdir(exist_ok=True)
for i, path in enumerate(sorted(refs.glob('*.png'))):
    reference = Image.open(path).convert('RGB')
    render = Image.open(Path(sys.argv[1]) / f'screen-{i}.png').convert('RGB')
    assert reference.size == render.size == (1236,2676)
    side = Image.new('RGB', (2472,2676))
    side.paste(reference)
    side.paste(render, (1236,0))
    side.save(out / f'{path.stem}-pair.png')
    diff = ImageChops.difference(reference,render)
    diff.save(out / f'{path.stem}-diff.png')
    print(path.stem, 'mean absolute RGB error', round(sum(ImageStat.Stat(diff).mean)/3,2))
