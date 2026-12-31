#!/usr/bin/env python3
import argparse
import os
import re
import shutil
import socket
import subprocess
import time
import tomllib
from pathlib import Path
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
CASES = ('c2me', 'lux', 'worldgen', 'big', 'owner')
LOCAL_MODS = ('c2me-', 'scalablelux-', 'chunkgen-overclocked-')
FIRST_CHUNK = 4096
EDGE = 17
CHUNKS = {(x, z) for x in range(FIRST_CHUNK, FIRST_CHUNK + EDGE)
          for z in range(FIRST_CHUNK, FIRST_CHUNK + EDGE)}
LOADED = re.compile(r'\[Server\] chunkgen-smoke (\d+) (\d+)')
SUSPENDED = re.compile(r'^[\w.-]+ / ([\w.-]+): suspended(?: — (.*))?$')
STORAGE = 'chunkgen_overclocked:smoke'


def prepare(args, label, directory):
    directory.mkdir()
    for item in ('fabric-server-launch.jar', 'fabric-server-launcher.properties',
                 'minecraft_server.26.4.1.jar', 'libraries', 'versions'):
        path = args.server / item
        if path.is_dir():
            shutil.copytree(path, directory / item)
        else:
            shutil.copy2(path, directory / item)
    shutil.copy2(args.server / 'eula.txt', directory / 'eula.txt')
    if label == 'owner' and args.existing_world:
        shutil.copytree(args.existing_world, directory / 'world')
    mods = directory / 'mods'
    mods.mkdir()
    jars = [args.jar, ROOT / '.deps/c2me.jar']
    if label != 'c2me':
        jars.append(ROOT / '.deps/scalablelux.jar')
    if label in ('worldgen', 'big', 'owner'):
        pack = args.owner_mods if label == 'owner' else args.packs / label / 'mods'
        if not pack.is_dir():
            raise FileNotFoundError(pack)
        jars.extend(path for path in pack.glob('*.jar') if not path.name.lower().startswith(LOCAL_MODS))
    for jar in jars:
        shutil.copy2(jar, mods / jar.name)
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        port = sock.getsockname()[1]
    (directory / 'server.properties').write_text(
        f'server-ip=127.0.0.1\nserver-port={port}\nlevel-seed=20261212\n'
        'pause-when-empty-seconds=-1\nview-distance=4\nsimulation-distance=4\nmax-tick-time=120000\n')


def start(args, directory, number, receipt):
    log = directory / f'start-{number}.log'
    java = ['java', '-Xms256m', f'-Xmx{args.heap}m', '--enable-native-access=ALL-UNNAMED',
            '-jar', 'fabric-server-launch.jar', 'nogui']
    if args.cpus:
        java = ['taskset', '-c', args.cpus, *java]
    deadline = time.monotonic() + args.timeout
    environment = os.environ.copy()
    for option in ('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS'):
        environment.pop(option, None)
    with log.open('w') as output, log.open(errors='replace') as reader, subprocess.Popen(
        java, cwd=directory, env=environment, stdin=subprocess.PIPE, text=True, stdout=output, stderr=subprocess.STDOUT
    ) as server:
        def send(commands):
            server.stdin.write('\n'.join(commands) + '\n')
            server.stdin.flush()

        def until(marker):
            while time.monotonic() < deadline:
                for line in reader:
                    if ('MixinTargetAlreadyLoadedException' in line or 'Mixin apply failed' in line
                            or 'FAILED TO BIND TO PORT' in line):
                        raise RuntimeError(line.strip())
                    if marker in line:
                        return
                    yield line
                if server.poll() is not None:
                    raise RuntimeError(f'Server exited with {server.returncode}, waiting for {marker!r}')
                time.sleep(.1)
            raise TimeoutError(f'Timed out waiting for {marker!r}')

        try:
            for _ in until('Done ('):
                pass
            if number == 1:
                start_block = FIRST_CHUNK * 16
                end_block = (FIRST_CHUNK + EDGE - 1) * 16
                split = (FIRST_CHUNK + EDGE // 2) * 16
                send([f'forceload add {start_block} {start_block} {end_block} {split - 16}',
                      f'forceload add {start_block} {split} {end_block} {end_block}',
                      f'data modify storage {STORAGE} receipt set value "{receipt}"'])
            else:
                send([f'data get storage {STORAGE} receipt', 'say chunkgen-smoke reloaded'])
                if not any(f'"{receipt}"' in line and STORAGE in line
                           for line in until('[Server] chunkgen-smoke reloaded')):
                    raise AssertionError('Saved data did not survive the restart')
            pending = CHUNKS.copy()
            while pending:
                send([*(f'execute if loaded {x * 16} 64 {z * 16} run say chunkgen-smoke {x} {z}'
                        for x, z in sorted(pending)), 'say chunkgen-smoke sampled'])
                for line in until('[Server] chunkgen-smoke sampled'):
                    match = LOADED.search(line)
                    if match:
                        pending.discard(tuple(map(int, match.groups())))
                if pending:
                    time.sleep(.4)
            send(['chunkgen status', 'say chunkgen-smoke status'])
            status = list(until('[Server] chunkgen-smoke status'))
            if not any('System chat: Chunkgen Overclocked' in line for line in status):
                raise AssertionError('Missing Chunkgen Overclocked status')
            if not any(line.startswith('c2me / gpu.terrain:') and 'setting: 3 (with players and in singleplayer)' in line
                       and 'GPU accepted chunks: 0,' in line for line in status):
                raise AssertionError('Expected mode 3 and no Vulkan work outside pregeneration')
            suspended = {match[1]: match[2] for line in status if (match := SUSPENDED.fullmatch(line.strip()))}
            send(['save-all flush'])
            for _ in until('Saved the game'):
                pass
            send(['stop'])
            if server.wait(timeout=max(1, deadline - time.monotonic())):
                raise RuntimeError(f'Server exit code {server.returncode}')
        except BaseException:
            server.kill()
            raise
    for line in log.read_text(errors='replace').splitlines():
        if 'Global Executor Parallelism:' in line:
            print(line.split('Global Executor Parallelism:', 1)[1].strip(), flush=True)
    with (directory / 'config/c2me.toml').open('rb') as stream:
        if tomllib.load(stream)['globalExecutorParallelism'] != 'default':
            raise AssertionError('Default C2ME worker setting was persisted as an override')
    return suspended


def main():
    parser = argparse.ArgumentParser(description='Check 289 FULL chunks on fresh installs and after restarting.')
    parser.add_argument('output', type=Path)
    parser.add_argument('--server', type=Path, required=True, help='Fabric 26.4.1 server install with an accepted EULA')
    parser.add_argument('--jar', type=Path, default=Path(os.getenv('JAR', ROOT / 'build/libs/chunkgen-overclocked-1.2.3.jar')))
    parser.add_argument('--packs', type=Path, default=os.getenv('PACKS') or None,
                        help='Root containing worldgen/mods and big/mods (or set PACKS)')
    parser.add_argument('--owner-mods', type=Path, default=os.getenv('OWNER_MODS') or None,
                        help='Mods directory for the owner case (or set OWNER_MODS)')
    parser.add_argument('--existing-world', type=Path, help='Copy this saved world into the owner case before the first start')
    parser.add_argument('--case', choices=CASES, action='append')
    parser.add_argument('--heap', type=int, default=4096, help='Maximum JVM heap in MiB')
    parser.add_argument('--cpus', help='Linux CPU list for taskset')
    parser.add_argument('--timeout', type=int, default=150, help='Seconds per server start')
    args = parser.parse_args()
    cases = args.case or CASES
    if any(case in cases for case in ('worldgen', 'big')) and args.packs is None:
        parser.error('worldgen and big require --packs or PACKS')
    if 'owner' in cases and args.owner_mods is None:
        parser.error('owner requires --owner-mods or OWNER_MODS')
    if 'eula=true' not in (args.server / 'eula.txt').read_text().splitlines():
        parser.error('--server must contain an accepted eula.txt')
    if args.existing_world and (not (args.existing_world / 'level.dat').is_file()
                                or 'owner' not in cases):
        parser.error('--existing-world requires a saved world and the owner case')
    args.output.mkdir(parents=True, exist_ok=True)
    failed = False
    for label in cases:
        directory = args.output / label
        try:
            prepare(args, label, directory)
            receipt = uuid4().hex
            first = start(args, directory, 1, receipt)
            print(f'{label}: start 1, {len(CHUNKS)} chunks, clean stop', flush=True)
            second = start(args, directory, 2, receipt)
            unexpected = second.keys() - first.keys()
            if unexpected:
                raise AssertionError('New suspensions on saved-world restart: '
                                     + '; '.join(f'{group}: {second[group]}' for group in sorted(unexpected)))
            print(f'{label}: saved-world restart, {len(CHUNKS)} chunks, clean stop', flush=True)
        except (OSError, RuntimeError, ValueError, AssertionError, subprocess.TimeoutExpired) as error:
            print(f'{label}: {error}; see {directory}/start-*.log', flush=True)
            failed = True
    raise SystemExit(int(failed))


if __name__ == '__main__':
    main()
