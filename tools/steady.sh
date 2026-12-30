#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=${1:?usage: tools/steady.sh OUTPUT [LABEL ...]}
shift
rig=${C2ME_RIG:?set C2ME_RIG to the C2ME test rig directory}
stock=${OWNER_MODS:?set OWNER_MODS to the server mods directory}
pack=${PACKS:?set PACKS to the directory containing worldgen and big}
overclocked=${JAR:-$root/build/libs/chunkgen-overclocked-1.0.5.jar}
base="$root/.deps/c2me.jar,$root/.deps/scalablelux.jar,$overclocked"
support=$(printf '%s' "$stock"/fabric-api-*.jar)
fabrolia=${FABROLIA_JAR:-$(printf '%s' "$stock"/fabrolia-*.jar)}
declare -A builds=(
    [integrated]="$rig/jars/c2d.jar,$rig/jars/luxC2.jar"
    [standalone]="$base"
    [api]="$base,$support"
    [fabrolia]="$base,$support,$fabrolia"
    [hooks]="$base,$support,$fabrolia,"$(printf '%s' "$stock"/lithium-*.jar)
    [lithium]="$base,$support,"$(printf '%s' "$stock"/lithium-*.jar)
    [vmp]="$base,$support,"$(printf '%s' "$stock"/vmp-*.jar)
    [carpet]="$base,$support,"$(printf '%s' "$stock"/fabric-carpet-*.jar)
    [servercore]="$base,$support,"$(printf '%s' "$stock"/servercore-*.jar)
    [modernfix]="$base,$support,"$(printf '%s' "$pack"/big/mods/modernfix-*.jar)
    [ferritecore]="$base,$support,"$(printf '%s' "$stock"/ferritecore-*.jar)
    [worldedit]="$base,$support,"$(printf '%s' "$stock"/worldedit-mod-*.jar)
    [chunky]="$base,$support,"$(printf '%s' "$stock"/Chunky-*.jar)
    [phantom]="$base,$support,"$(printf '%s' "$stock"/phantom-spawning-*.jar)
    [ledger]="$base,$support,"$(printf '%s' "$stock"/fabric-language-kotlin-*.jar),$(printf '%s' "$stock"/ledger-*.jar)
    [pack]="$base"
    [worldgen]="$base"
)
for jar in "$stock"/*.jar; do
    case ${jar##*/} in
        c2me-*|scalablelux-*|chunkgen-overclocked-*) continue ;;
        fabrolia-*) jar=$fabrolia ;;
    esac
    builds[pack]+=",$jar"
done
for jar in "$pack"/worldgen/mods/*.jar; do
    case ${jar##*/} in
        c2me-*|ScalableLux-*|chunkgen-overclocked-*) continue ;;
    esac
    builds[worldgen]+=",$jar"
done
mkdir -p "$out"
export MC=26.4.1 GEN_FINAL2_CASE=chunkgen GEN_WINDOW=2048 GEN_RELEASE=1 GEN_TIMING_ONLY=1
run() {
    local profile=$1
    shift
    if [[ -n ${LANE:-} ]]; then
        "$LANE" "$profile" "$@"
    else
        "$@"
    fi
}
labels=(integrated standalone pack api vmp fabrolia lithium carpet servercore modernfix ferritecore worldedit chunky phantom ledger)
if (($#)); then labels=("$@"); fi
for ((r=1; r<=${ROUNDS:-2}; r++)); do
    for ((i=0; i<${#labels[@]}; i++)); do
        if ((r % 2)); then label=${labels[i]}; else label=${labels[-i-1]}; fi
        item="$label-$r"
        count=200
        if [[ $label = worldgen ]]; then count=120; fi
        echo "Starting $item"
        run whole python3 -B "$rig/repro/lab/race.py" --out "$out" --eula "$rig/eula.txt" \
            --mc "$MC" --classpath "$(<"$rig/cp-26.4.1")" --workers 31 --cpus 32 --heap 10240 \
            --edge 25 --width 4 --warmup 40 --count "$count" --seed 20261212 --x 2560 --z -2240 \
            --build "$label=${builds[$label]}" "$label:$r" > "$out/$item.log" 2>&1 || {
                tail -n 6 "$out/$item.log"; exit 1;
            }
        run small env PYTHONPATH="$rig/repro/lab" python3 -B - "$out" "$item" <<'PY'
import csv, sys
from pathlib import Path
from final2 import metrics
out, item = Path(sys.argv[1]), sys.argv[2]
row = metrics(out / item)
print(item, round(row['saved_cps']), 'saved/s', round(row['steady_write_cps']), 'steady writes/s', flush=True)
with (out / 'rates.tsv').open('a') as stream:
    writer = csv.DictWriter(stream, fieldnames=['trial', *row], delimiter='\t')
    if not stream.tell():
        writer.writeheader()
    writer.writerow({'trial': item, **row})
PY
    done
done
