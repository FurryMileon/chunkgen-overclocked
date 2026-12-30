#!/usr/bin/env python3
import contextlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
rig_path = os.getenv('C2ME_RIG')
if not rig_path:
    sys.exit('Set C2ME_RIG to the C2ME test rig directory.')
rig = Path(rig_path).resolve()
src = rig / 'w/series2/tests/world-diff/rig'
os.environ['LABROOT'] = 'repro'
sys.path[:0] = [str(rig / 'light32/judge'), str(src)]
from judge import CP, Server, mod
from lithium_sections import Check

if 'eula=true' not in (rig / 'eula.txt').read_text().splitlines():
    raise ValueError('Accepted server EULA required')
out, candidate = map(Path, sys.argv[1:3])
classes = out / 'classes'
classes.mkdir(parents=True)
source = (src / 'PaletteChecks.java').read_text()
for helper in ('PackedTicks', 'WorldgenMixins', 'ContainerNbt', 'SectionWrites'):
    source = re.sub(r'\b' + helper + r'\b', 'Overclocked' + helper, source)
(out / 'PaletteChecks.java').write_text(source)
libraries = [CP, str(candidate), str(rig / 'cache/lithium.jar')]
loader, = (p for p in CP.split(os.pathsep) if Path(p).name.startswith('fabric-loader-'))
with ZipFile(loader) as archive:
    for entry in archive.namelist():
        if entry.startswith('META-INF/jars/mixinextras-fabric-'):
            libraries.append(archive.extract(entry, out))
subprocess.run(['javac', '-proc:none', '--release', '25', '-cp', os.pathsep.join(libraries),
                '-d', classes, src / '../probe/Snapshot.java', src / 'LithiumSections.java',
                src / 'CheckSections.java', out / 'PaletteChecks.java', src / 'ForeignPalette.java'], check=True)
common = [root / '.deps/c2me.jar', root / '.deps/scalablelux.jar', *sorted((rig / 'light32/compat/mods').glob('*.jar'))]
for side in ['base', 'mod', 'foreign']:
    (out / side).mkdir()
    hooks = ['CheckSections']
    if side == 'foreign':
        hooks.extend(['ForeignPalette', 'ForeignSection'])
    driver = mod(classes, 'check_sections', 'worlddiff.hooks', hooks, ['worlddiff/**/*.class'])
    inputs = [*common, driver] if side == 'base' else [*common, driver, candidate]
    settings = dict(classpath=CP, mods=inputs, cpus=4, workers=3, heap=4096, seed=20261212, native=True)
    with tempfile.TemporaryDirectory() as home, contextlib.chdir(home):
        results = Path(home, 'reports', side)
        results.mkdir(parents=True)
        try:
            Server('normal', settings, results).run(Check())
        finally:
            shutil.copytree(results, out / side, dirs_exist_ok=True)
for phase in ['fresh', 'reload']:
    if (out / 'base' / phase).read_bytes() != (out / 'mod' / phase).read_bytes():
        raise AssertionError(f'Modded snapshot mismatch: {phase}')
print('LITHIUM-SECTIONS-OK')
