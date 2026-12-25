#!/usr/bin/env python3
"""Puts the install page together for the website: make_site.py <new folder> <address of the source code> <board>...
The boards are lcd154 and amoled216. Boards that aren't named are shown as coming soon."""
import pathlib, re, shutil, sys

out, source, boards = pathlib.Path(sys.argv[1]), sys.argv[2], sys.argv[3:]
root = pathlib.Path(__file__).resolve().parent.parent
if not boards or not set(boards) <= {"lcd154", "amoled216"}:
    sys.exit(__doc__)

shutil.copytree(root / "web", out)
shutil.copy(root / "NOTICE.md", out)
for board in boards:
    shutil.copytree(root / "firmware" / board, out / "firmware" / board)

def change(old, new):
    global page
    assert page.count(old) == 1, old
    page = page.replace(old, new)

page = (out / "index.html").read_text()
page = re.sub(r'<label><input type="radio" name="board" value="(\w+)">(<span>.*?)</span></label>', lambda m: m[0] if m[1] in boards
              else f'<div class="soon" aria-disabled="true">{m[2]}<em>Coming soon</em></span></div>', page)
if len(boards) == 1:
    change(f'value="{boards[0]}"', f'value="{boards[0]}" checked')
    change("check that you chose the right board above", "check that you have the 1.54\" board" if boards == ["lcd154"] else "check that you have the 2.16\" board")
change('<a href="https://github.com/Salvichito/tomomix">GPLv3</a>.', f'<a href="https://github.com/Salvichito/tomomix/blob/main/LICENSE">GPLv3</a>, with its <a href="{source}">source code</a> on GitHub.')
change('<div class="bar"><img src="img/icon.png" alt=""><img class="logo" src="img/logo.svg" alt="Tomomix"></div>',
       '<a class="bar" href="../"><img src="img/icon.png" alt=""><img class="logo" src="img/logo.svg" alt="Tomomix"></a>')
(out / "index.html").write_text(page)
