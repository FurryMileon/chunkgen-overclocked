#!/usr/bin/env python3
"""Saved-light parity with the reload regression checked against vanilla."""
from pathlib import Path
import sys

rig, vanilla_dir, original_dir, candidate_dir = sys.argv[1:]
sys.path.insert(0, str(Path(rig) / 'light'))
import lightcheck as light

vanilla, original, candidate = map(light.chunks, (vanilla_dir, original_dir, candidate_dir))
keys = original.keys() & candidate.keys()
matched = {key for key in keys if light.blocks(original[key]) == light.blocks(candidate[key])}
checked = repaired = 0
# Three columns under and touching the saved chest marker, not a general tolerance.
columns = {('overworld', 2560, -2240), ('overworld', 2561, -2240), ('overworld', 2560, -2239)}
assert columns <= matched
for key in keys:
    dim, x, z = key
    if not (original[key].get('isLightOn') or candidate[key].get('isLightOn')):
        continue
    adjacent = {(dim, x + dx, z + dz) for dx in (-1, 0, 1) for dz in (-1, 0, 1)}
    if not (adjacent & (original.keys() | candidate.keys())) <= matched:
        continue
    checked += 1
    assert original[key].get('isLightOn') == candidate[key].get('isLightOn'), key
    a, b = [{s['Y']: s for s in world[key]['sections']} for world in (original, candidate)]
    for y in a.keys() | b.keys():
        assert (a.get(y, {}).get('BlockLight') or bytes(2048)) == (b.get(y, {}).get('BlockLight') or bytes(2048)), (key, y, 'block')
        if key in columns and 6 <= y <= 17:
            truth = {s['Y']: s for s in vanilla[key]['sections']}
            assert light.states(b[y]) == light.states(truth[y]), (key, y, 'vanilla input')
            assert light.sky(b, y) == light.sky(truth, y) == bytes([255]) * 2048, (key, y, 'sky reload')
            repaired += 1
        else:
            assert light.sky(a, y) == light.sky(b, y), (key, y, 'sky')
assert repaired == 36, repaired
print(f'Light matched in {checked} equal-input neighborhoods, including {repaired * 4096} vanilla reload samples')
