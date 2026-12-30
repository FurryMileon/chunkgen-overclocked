from array import array
from pathlib import Path
from subprocess import run
import re
import sys

src = Path(__file__).resolve().parent
out = Path(sys.argv[1]).resolve()
out.mkdir(exist_ok=True, parents=True)

spline = (src / 'spline.glsl').read_text()
knots = []
for n in range(1, 5):
    body = spline.replace('LEVEL', str(n)).replace('CHILD', str(n - 1))
    if n == 1:
        body = re.sub(r'eval0\([^;]+?\)', '0.0', body)
    knots.append(body)

# Link signatures. All implementations come from the world's decoded rule graphs.
functions = {
    'columns': 'iiiO', 'corners': 'iiiiiAO', 'blockDensity': 'iiiAfR', 'oreFields': 'iiiAO',
    'climateColumns': 'iiiC', 'climate': 'iiiBC', 'climatePoint': 'iiiC',
    'volumeUpper': 'iiiP', 'pointUpper': 'iiiP', 'probeDensity': 'iiiSR',
}
types = {'i': 'int p', 'f': 'float p', 'A': 'float p[16]', 'O': 'out float p[16]', 'B': 'float p[6]',
         'C': 'out float p[6]', 'P': 'out float p[4]', 'R': 'out float p[1]', 'S': 'float p[3]'}
for name, args in functions.items():
    params = ','.join(types[t].replace(' p', f' p{idx}') for idx, t in enumerate(args))
    knots.append(f'void {name}({params}){{}}')
for name in ['volumeExclusion', *(f'query{i}' for i in range(13))]:
    knots.append(f'float {name}(int x,int y,int z){{return 0.0;}}')

work = out.parent / 'link'
work.mkdir(exist_ok=True)
(work / 'signatures.glsl').write_text('\n'.join(knots))
for stage in 'biome_columns search search_regions chain zoom axes columns corners grid skip cells fill heights material material_table pack'.split():
    path = out / (stage + '.spv')
    defines = ['-D' + part.upper() for part in stage.split('_')] if stage in ('material_table', 'search_regions') else ['-D' + stage.upper()]
    run(['glslangValidator', '--keep-uncalled', '--target-env', 'vulkan1.2', '-I' + str(work), '-DLIVE',
         *defines, src / 'terrain.comp', '-o', path], check=True)
    words = array('I', path.read_bytes())
    i = 5
    caps = modes = annotations = None
    precise = []
    while i < len(words):
        n, op = words[i] >> 16, words[i] & 65535
        if op == 17: caps = i + n
        if op == 16: modes, entry = i + n, words[i+1]
        if op == 71 and annotations is None: annotations = i
        if op in (129, 131, 133, 136, 142): precise.extend([3 << 16 | 71, words[i+2], 42])
        i += n
    words[annotations:annotations] = array('I', precise)
    for bits in (32, 64):
        for mode in (4461, 4462): words[modes:modes] = array('I', [4 << 16 | 16, entry, mode, bits])
    words[caps:caps] = array('I', [2 << 16 | 17, 4466, 2 << 16 | 17, 4467])
    path.write_bytes(words.tobytes())
    run(['spirv-val', '--target-env', 'vulkan1.2', '--scalar-block-layout', path], check=True)
