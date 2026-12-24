#!/usr/bin/env bash
# Fetch bundled reading fonts into assets. Font binaries are not committed
# (the snapshot push path is text-only); CI runs this before building.
# Literata (serif) + Atkinson Hyperlegible (sans), both SIL OFL 1.1.
set -euo pipefail
cd "$(dirname "$0")/.."
DIR=app/src/main/assets/fonts
mkdir -p "$DIR"
fetch() { # url file
  if [ -s "$DIR/$2" ]; then echo "have $2"; return; fi
  echo "downloading $2"
  curl -fsSL --retry 3 -o "$DIR/$2" "$1"
}
fetch "https://github.com/google/fonts/raw/main/ofl/literata/Literata%5Bopsz%2Cwght%5D.ttf" Literata.ttf
fetch "https://github.com/google/fonts/raw/main/ofl/atkinsonhyperlegible/AtkinsonHyperlegible-Regular.ttf" Atkinson-Regular.ttf
fetch "https://github.com/google/fonts/raw/main/ofl/atkinsonhyperlegible/AtkinsonHyperlegible-Bold.ttf" Atkinson-Bold.ttf
fetch "https://github.com/google/fonts/raw/main/ofl/literata/OFL.txt" OFL-Literata.txt
fetch "https://github.com/google/fonts/raw/main/ofl/atkinsonhyperlegible/OFL.txt" OFL-Atkinson.txt
ls -lh "$DIR"
