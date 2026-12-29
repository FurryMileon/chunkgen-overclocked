"""Under a check lane: python3 -B tests/lux/check.py RIG OUT official|patched|compare [mod.jar ...].

Use fresh OUT and the same seed for both boots. The official game has a known
reload defect for air gaps; the patched game must match pre-unload values.
"""
import contextlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent


def compare(out):
    blocks = (out / 'official/blocks').read_bytes()
    if len(blocks) != 25 * 24 * 4096 * 8 or blocks != (out / 'patched/blocks').read_bytes():
        raise AssertionError('Different block or biome inputs in the 5x5 area')
    for source, target in [('official/generated', 'patched/generated'), ('official/edited', 'patched/edited'),
                           ('patched/edited', 'patched/reloaded')]:
        left, right = (out / source).read_bytes(), (out / target).read_bytes()
        if len(left) != 2 * 9 * 26 * 4096 or len(left) != len(right):
            raise AssertionError(f'Incomplete light layers: {len(left)} vs {len(right)}')
        if left != right:
            first = next(i for i, pair in enumerate(zip(left, right)) if pair[0] != pair[1])
            layer, index = divmod(first, len(left) // 2)
            y, index = divmod(index, 48 * 48)
            z, x = divmod(index, 48)
            raise AssertionError(f'{source} != {target} at layer {layer}, ({x-16},{y-80},{z-16}): '
                                 f'{left[first]} vs {right[first]}')
        print(f'LIGHT-OK {source} == {target}: {len(left)} values')


def run(rig, out, mode, jars):
    if 'eula=true' not in (rig / 'eula.txt').read_text().splitlines():
        raise ValueError('Existing accepted Minecraft EULA required')
    os.environ['LABROOT'] = 'repro'
    sys.path.insert(0, str(rig / 'light32/judge'))
    from judge import CP, Server, mod
    classes = out / 'classes'
    classes.mkdir(parents=True)
    subprocess.run(['javac', '-proc:none', '--release', '25', '-cp', CP + ':' + str(rig / 'cache/lux.jar'),
                    '-d', classes, HERE / 'LightProbe.java', HERE / 'LightHook.java'], check=True)
    probe = mod(classes, 'lighttest', 'lighttest.mixin', ['LightHook', 'UnloadHook'], ['lighttest/*.class', 'lighttest/mixin/*.class'])
    config = dict(classpath=CP, mods=[probe, *jars], cpus=3, workers=2, heap=3072, native=True, seed=20261212)
    with tempfile.TemporaryDirectory(prefix='lux-check-', dir='/tmp') as temp, contextlib.chdir(temp):
        server = Server('normal', config, out)
        with server.timeline:
            try:
                server._launch()
                if mode == 'patched':
                    status = server.cmd('chunkgen status')
                    (out / 'status.txt').write_text(status)
                    if 'lux.' not in status or 'optimizations suspended:' in server.log.read_text():
                        raise AssertionError(status)
                Path('request').write_text(mode)
                Path('request').rename('start')
                server._until_io(lambda: Path('done').exists(), 'light cycle did not finish', 110)
                server._stop()
            finally:
                if server.proc:
                    server._stop(checked=False)
                for name in ('blocks', 'generated', 'edited', 'reloaded'):
                    if Path(name).exists():
                        shutil.copyfile(name, out / name)
    print(f'LIGHT-OK {mode}: generation, edit, unload, reload and stop')


if __name__ == '__main__':
    rig, out = map(Path, sys.argv[1:3])
    mode = sys.argv[3]
    if mode == 'compare':
        compare(out)
    elif mode in ('official', 'patched'):
        run(rig.resolve(), (out / mode).resolve(), mode, [Path(jar).resolve() for jar in sys.argv[4:]])
    else:
        raise ValueError(__doc__)
