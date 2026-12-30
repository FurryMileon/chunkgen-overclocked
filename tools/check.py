#!/usr/bin/env python3
import io
import json
import os
import random
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
rig_path = os.getenv('C2ME_RIG')
if not rig_path:
    sys.exit('Set C2ME_RIG to the C2ME test rig directory.')
RIG = Path(rig_path).resolve()
sys.path.insert(0, str(RIG / 'repro/lab'))
import race
from endcheck import EndCheck


def copy_with_changed_target(source, target):
    with ZipFile(source) as full, ZipFile(target, 'w') as out:
        for part in full.infolist():
            data = full.read(part)
            if 'c2me-fabric-rewrites-chunkio-' in part.filename:
                patched = io.BytesIO()
                with ZipFile(io.BytesIO(data)) as module, ZipFile(patched, 'w') as dest:
                    for entry in module.infolist():
                        value = module.read(entry)
                        if entry.filename.endswith('/C2MEStorageThread.class'):
                            old = b'Error writing chunk %s'
                            assert old in value
                            value = value.replace(old, b'error writing chunk %s')
                        dest.writestr(entry, value)
                data = patched.getvalue()
            out.writestr(part, data)


def build_probe(tmp, classpath, kind, source):
    classes = Path(tmp) / kind
    classes.mkdir()
    subprocess.run(['javac', '-proc:none', '--release', '25', '-cp', classpath, '-d', classes,
                    ROOT / 'tests' / source], check=True)
    probe = Path(tmp) / f'{kind}-probe.jar'
    with ZipFile(probe, 'w') as jar:
        jar.writestr('fabric.mod.json', json.dumps(dict(schemaVersion=1, id=f'{kind}_probe', version='1.0.0',
                                                       environment='server', mixins=[f'{kind}.mixins.json'])))
        jar.writestr(f'{kind}.mixins.json', json.dumps(dict(required=True, package=f'{kind}check',
                                                           compatibilityLevel='JAVA_25', server=[Path(source).stem],
                                                           injectors={'defaultRequire': 1})))
        for bytecode in classes.rglob('*.class'):
            jar.write(bytecode, bytecode.relative_to(classes))
    return probe


class Checked(EndCheck):
    def run(self, server):
        if 'chunkgen_overclocked' in server.mods:
            status = server.cmd('chunkgen status')
            (server.output / 'status.txt').write_text(status + '\n')
            suspended = [line for line in status.splitlines() if 'suspended' in line]
            if self.args.alter:
                assert status.count('suspended') == 1 and 'c2me.storage: suspended' in suspended[0], status
            elif self.args.integrated:
                assert 'already integrated' in status and not suspended, status
        super().run(server)
        if self.args.density:
            shutil.copyfile('density.bin', server.output / 'density.bin')
        if self.args.placement:
            shutil.copyfile('placement.ok', server.output / 'placement.ok')
        if self.args.draws:
            if not Path('draws.bin').stat().st_size:
                raise AssertionError('No feature draws')
            shutil.copyfile('draws.bin', server.output / 'draws.bin')


def main():
    parser = race.argument_parser(__doc__)
    parser.add_argument('--ordered', action='store_true')
    parser.add_argument('--fallback', help='disable all groups or a reproducible half (seed)')
    parser.add_argument('--keep-world', action='store_true')
    parser.add_argument('--dump-dfc', action='store_true')
    parser.add_argument('--density', action='store_true', help='record raw point and volume samples for comparison')
    parser.add_argument('--placement', action='store_true', help='exercise overlapping Repurposed Structures settings')
    parser.add_argument('--draws', action='store_true', help='capture feature random bits at the first chunk')
    parser.add_argument('--pack-dir', type=Path)
    parser.add_argument('--lux', action='store_true')
    parser.add_argument('--alter', action='store_true')
    parser.add_argument('--integrated', action='store_true')
    parser.add_argument('--baseline', action='store_true')
    parser.add_argument('--mod-jar', type=Path, default=ROOT / 'build/libs/chunkgen-overclocked-1.0.7.jar')
    args = parser.parse_args(['--mc', '26.4.1', '--classpath', (RIG / 'cp-26.4.1').read_text().strip(),
                              '--eula', str(RIG / 'eula.txt'), '--workers', '2', '--cpus', '3', '--heap', '3072',
                              '--width', '3', '--edge', '5', '--warmup', '1', '--count', '3', '--seed', '20261212',
                              *sys.argv[1:], 'world:1'])
    with tempfile.TemporaryDirectory(prefix='chunkgen-check-') as tmp:
        c2me = ROOT / '.deps/c2me.jar'
        lux = ROOT / '.deps/scalablelux.jar'
        if args.alter:
            copy_with_changed_target(c2me, Path(tmp) / 'changed.jar')
            c2me = Path(tmp) / 'changed.jar'
        if args.integrated:
            c2me = RIG / 'jars/c2d.jar'
            lux = RIG / 'jars/luxC2.jar'
        mods = [c2me]
        if args.lux:
            mods.append(lux)
        if not args.baseline:
            mods.append(args.mod_jar)
        if args.pack_dir:
            for jar in sorted(args.pack_dir.glob('*.jar')):
                if not jar.name.lower().startswith(('c2me', 'scalablelux', 'chunkgen-overclocked')):
                    mods.append(jar)
        class Server(race.Server):
            def _launch(self):
                options = []
                if args.dump_dfc:
                    options.append('-Dchunkgen.dumpDensity=true')
                if args.draws:
                    options.extend([f'-Dprobe.x={args.x * 16}', f'-Dprobe.z={args.z * 16}'])
                if options:
                    self.env['JDK_JAVA_OPTIONS'] = ' '.join(options)
                if args.fallback:
                    with ZipFile(args.mod_jar) as jar:
                        names = sorted(g['id'] for g in json.loads(jar.read('overclocked-groups.json')))
                    if args.fallback != 'all':
                        names = random.Random(args.fallback).sample(names, len(names) // 2)
                    config = Path('config/chunkgen_overclocked.properties')
                    config.parent.mkdir(exist_ok=True)
                    config.write_text(''.join(f'{name}=false\n' for name in sorted(names)))
                super()._launch()

            def _stop(self, checked=True):
                super()._stop(checked)
                if checked and args.keep_world:
                    shutil.copytree('world', self.output / 'world', dirs_exist_ok=True)

        race.Server = Server
        args.common.append(RIG / 'repro/build/probes/clean/complete-26.4.jar')
        if args.density:
            args.common.append(build_probe(tmp, args.classpath, 'density', 'dfc/Samples.java'))
        if args.placement:
            args.common.append(build_probe(tmp, args.classpath, 'placement', 'placement/Placement.java'))
        if args.draws:
            args.common.append(build_probe(tmp, args.classpath, 'draw', 'placement/Draws.java'))
        args.build = ['world=' + ','.join(map(str, mods))]
        race.run(args, Checked)


if __name__ == '__main__':
    main()
