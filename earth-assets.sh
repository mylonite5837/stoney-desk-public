#!/usr/bin/env bash
# From the repository root: bash earth-assets.sh [android/src/main/assets]
# No downloads at application runtime. Prepopulated assets work offline.
set -euo pipefail
dst=${1:-android/src/main/assets}
mkdir -p "$dst"
rev=fe672d0d5cd1c501966e64eeb8014c3e1374ed76
base="https://raw.githubusercontent.com/vasturiano/three-globe/$rev/example/img"
check() {
  if command -v sha256sum >/dev/null; then
    printf '%s  %s\n' "$1" "$2" | sha256sum -c -
  else
    printf '%s  %s\n' "$1" "$2" | shasum -a 256 -c -
  fi
}
fetch() {
  local path="$dst/$1.jpg"
  if [[ ! -e "$path" ]]; then
    curl --proto '=https' --proto-redir '=https' -fLsS --retry 3 --max-time 45 "$base/$1.jpg" -o "$path.part"
    check "$2" "$path.part"
    mv "$path.part" "$path"
  else
    check "$2" "$path"
  fi
}
fetch earth-blue-marble 228deba2e4b600146bdcb6cfa359b8ead6aacc2b1c13550a29cd82824cfa1c01
fetch earth-night 355ab23dd1323315b393d7b91dd2d7ee223a1cbaaba2b48dc72ba90d371ced24
cat > "$dst/earth-credits.txt" <<'TXT'
Earth textures: earth-blue-marble.jpg and earth-night.jpg
https://github.com/vasturiano/three-globe/tree/fe672d0d5cd1c501966e64eeb8014c3e1374ed76/example/img
Earth imagery acknowledgments: NASA Earth Observatory, Blue Marble and Black Marble; NOAA.
The clocks apply dynamic solar illumination to static day and night images.
No live imagery, affiliation or endorsement is implied.

MIT License

Copyright (c) 2019 Vasco Asturiano

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
TXT
