#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=${1:?provide a fresh absolute result path}
rig=${C2ME_RIG:?set C2ME_RIG to the C2ME test rig directory}
mod=${JAR:-$root/build/libs/chunkgen-overclocked-1.2.5.jar}
c2me="$root/.deps/c2me.jar"
lux="$root/.deps/scalablelux.jar"
mkdir -p "$out"
export MC=26.4.1
run() {
    local profile=$1
    shift
    if [[ -n ${LANE:-} ]]; then
        "$LANE" "$profile" "$@"
    else
        "$@"
    fi
}
terrain() {
    local dim=$1
    run quick env GEN_DIMENSION="${dim#the_}" python3 -B "$rig/repro/lab/race.py" --mc "$MC" \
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
    run quick env GEN_RELOAD=1 python3 -B "$root/tools/check.py" --mod-jar "$mod" --ordered --keep-world \
        --out "$out/$name" --edge 5 --count 2 --warmup 1 "$@" > "$out/$name.log" 2>&1
}
compare() {
    local left="$out/$1/world-1" right="$out/$2/world-1"
    for f in features checksums complete reloaded-complete reloaded-checksums; do
        test -s "$left/$f.tsv"
        cmp "$left/$f.tsv" "$right/$f.tsv" || return 1
    done
    if [[ $1 = lux-base ]] && grep -q 'lux.sky-reload: on' "$right/status.txt"; then
        run small python3 -B "$root/tools/compare-light.py" "$rig" "$out/vanilla/vanilla-1/world" \
            "$left/world" "$right/world" || return 1
    else
        run small python3 -B "$rig/light/lightcheck.py" cmp "$left/world" "$right/world" || return 1
    fi
    echo "Identical ordered generation and reload: $1 / $2"
}

run quick env GEN_RELOAD=1 python3 -B "$rig/light/lightcheck.py" run "$out/vanilla" \
    --mc "$MC" --classpath "$(<"$rig/cp-26.4.1")" --eula "$rig/eula.txt" \
    --workers 2 --cpus 3 --heap 3072 --width 3 --edge 5 --warmup 1 --count 2 \
    --seed 20261212 --x 2560 --z -2240 --ordered --probes "$rig/repro/build/probes/clean" vanilla:1

check_pair() {
    local pair=$1
    local -a extra=()
    if [[ $pair = lux ]]; then extra=(--lux --density); fi
    ordered "$pair-base" --baseline "${extra[@]}"
    ordered "$pair-mod" "${extra[@]}"
    compare "$pair-base" "$pair-mod"
}
pids=()
code=0
schedule() {
    "$@" &
    local pid=$!
    if [[ -n ${LANE:-} ]]; then
        pids+=("$pid")
    else
        wait "$pid" || code=1
    fi
}
for dim in overworld the_nether the_end; do schedule terrain "$dim"; done
for pair in c2me lux; do schedule check_pair "$pair"; done
for seed in all 26 41; do schedule ordered "off-$seed" --lux --fallback "$seed"; done
for pid in "${pids[@]}"; do wait "$pid" || code=1; done
test -s "$out/lux-base/world-1/density.bin" && cmp "$out/lux-base/world-1/density.bin" "$out/lux-mod/world-1/density.bin" || code=1
for seed in all 26 41; do compare lux-base "off-$seed" || code=1; done
exit "$code"
