#!/usr/bin/env bash
# Downloads the two public datasets into data/, pinned to a commit and checked against a hash.
# They belong to their authors and are not redistributed in this repository.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p data

fetch() { # file, sha256, url
  curl -fL --retry 3 -o "data/$1.part" "$3"
  echo "$2  data/$1.part" | sha256sum -c -
  mv "data/$1.part" "data/$1"
}

fetch steam.csv 7d0ad5e048b51e4962c1b289a4b34504e26e1cac25482df64bed07285292e49f \
  https://raw.githubusercontent.com/Victor-Veldin/Steam-Store-Database/8043c086856fa680d838dd123ef88be5c81dead9/data/archive/steam.csv
fetch steam-200k.csv 2464a568e9b6b007d13d34e2e3a6c8de00e5e7443f4913155f365aaa328c2874 \
  https://media.githubusercontent.com/media/michalis0/Business-Intelligence-and-Analytics/master/data/steam-200k.csv
