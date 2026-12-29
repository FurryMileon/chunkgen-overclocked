#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=${1:?provide a fresh absolute result path}
lane=${LANE:-$HOME/.local/state/fabrolia/r341/run.sh}
rig=${C2ME_RIG:-$HOME/.local/state/c2me-rig}
mod=${JAR:-$root/build/libs/chunkgen-overclocked-1.0.0.jar}
c2me="$root/.deps/c2me.jar"
lux="$root/.deps/scalablelux.jar"
mkdir -p "$out"
export TMPDIR=/tmp MC=26.4.1
terrain() {
    local dim=$1
    "$lane" quick env GEN_DIMENSION="${dim#the_}" python3 -B "$rig/repro/lab/race.py" --mc "$MC" \
        --classpath "$(<"$rig/cp-26.4.1")" --eula "$rig/eula.txt" --cpus 3 --workers 2 --heap 3072 \
        --out "$out/$dim" --seed 20261212 --x 2560 --z -2240 --edge 7 --width 3 --count 3 --warmup 1 --verify \
        --build "base=$c2me,$lux" --build "mod=$c2me,$lux,$mod" base:1 mod:1 > "$out/$dim.log" 2>&1
    for side in base mod; do
        grep -q "GEN_ROUTE minecraft:$dim 2560 -2240" "$out/$dim/$side-1/server-1.log"
    done
    cmp "$out/$dim/base-1/terrain.tsv" "$out/$dim/mod-1/terrain.tsv"
    echo "Identical terrain: $dim"
}
ordered() {
    local name=$1
    shift
    "$lane" quick env GEN_RELOAD=1 python3 -B "$root/tools/check.py" --mod-jar "$mod" --ordered --keep-world \
        --out "$out/$name" --edge 5 --count 2 --warmup 1 "$@" > "$out/$name.log" 2>&1
}
compare() {
    local left="$out/$1/world-1" right="$out/$2/world-1"
    for f in features checksums complete reloaded-complete reloaded-checksums; do
        test -s "$left/$f.tsv"
        cmp "$left/$f.tsv" "$right/$f.tsv" || return 1
    done
    if [[ $1 = lux-base ]] && grep -q 'lux.sky-reload: on' "$right/status.txt"; then
        "$lane" small python3 -B "$root/tools/compare-light.py" "$rig" "$out/vanilla/vanilla-1/world" \
            "$left/world" "$right/world" || return 1
    else
        "$lane" small python3 -B "$rig/light/lightcheck.py" cmp "$left/world" "$right/world" || return 1
    fi
    echo "Identical ordered generation and reload: $1 / $2"
}

"$lane" quick env GEN_RELOAD=1 python3 -B "$rig/light/lightcheck.py" run "$out/vanilla" \
    --mc "$MC" --classpath "$(<"$rig/cp-26.4.1")" --eula "$rig/eula.txt" \
    --workers 2 --cpus 3 --heap 3072 --width 3 --edge 5 --warmup 1 --count 2 \
    --seed 20261212 --x 2560 --z -2240 --ordered --probes "$rig/repro/build/probes/clean" vanilla:1

pids=()
for dim in overworld the_nether the_end; do terrain "$dim" & pids+=("$!"); done
for pair in c2me lux; do
    (
        extra=()
        if [[ $pair = lux ]]; then extra=(--lux --density); fi
        ordered "$pair-base" --baseline "${extra[@]}"
        ordered "$pair-mod" "${extra[@]}"
        compare "$pair-base" "$pair-mod"
    ) & pids+=("$!")
done
for seed in all 26 41; do
    (ordered "off-$seed" --lux --fallback "$seed") & pids+=("$!")
done
code=0
for pid in "${pids[@]}"; do wait "$pid" || code=1; done
test -s "$out/lux-base/world-1/density.bin" && cmp "$out/lux-base/world-1/density.bin" "$out/lux-mod/world-1/density.bin" || code=1
for seed in all 26 41; do compare lux-base "off-$seed" || code=1; done
exit "$code"
