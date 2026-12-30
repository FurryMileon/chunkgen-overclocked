# Adapts bonquifo's MIT exporters (see LICENSE.bonquifo) at build time.
import os
from pathlib import Path
from subprocess import run, check_output
from zipfile import ZipFile
import sys

server_path = os.getenv('MINECRAFT_SERVER_JAR')
if not server_path:
    raise SystemExit('Set MINECRAFT_SERVER_JAR to the Minecraft 26.4.1 server jar.')
server = Path(server_path).resolve(strict=True)
here = Path(__file__).resolve().parent
build = here.parents[1] / 'build/terrain'
build.mkdir(parents=True, exist_ok=True)
os.chdir(build)
ref = Path(os.getenv('TERRAIN_CUDA', build / 'terrain-cuda'))
commit = 'bde7134d2883b4ff482c9a6019ca74408c26dea0'
if not ref.exists():
    run(['git', 'clone', '--filter=blob:none', '--sparse', 'https://github.com/bonquifo/minecraft-terrain-cuda.git', ref], check=True)
    run(['git', '-C', ref, 'sparse-checkout', 'set', 'oracle', 'cuda', 'cpu'], check=True)
    run(['git', '-C', ref, 'switch', '--detach', commit], check=True)
if check_output(['git', '-C', ref, 'rev-parse', 'HEAD'], text=True).strip() != commit:
    raise SystemExit(f'expected {commit} in {ref}')
with ZipFile(server) as z:
    files = [z.extract(n) for n in z.namelist() if n.startswith(('META-INF/libraries/', 'META-INF/versions/')) and n.endswith('.jar')]
cp = os.pathsep.join(files + ['oracle'])
Path('classpath').write_text(cp)
src = ref / 'oracle/src/main/java/mccuda/oracle'
model = (src / 'TerrainModel.java').read_text().replace('import net.minecraft.world.level.levelgen.WorldGenerationContext;', '')
model = model.replace('new WorldGenerationContext(', 'VerticalAnchor.Context.from(').replace('WorldGenerationContext genContext', 'VerticalAnchor.Context genContext')
model = model.replace('getMinGenY()', 'minY()').replace('getGenDepth()', 'height()').replace('v.overworld.defaultBlock()', 'Blocks.STONE.defaultBlockState()')
Path('TerrainModel.java').write_text(model)
ir = (src / 'IrExporter.java').read_text().replace('op.InterpolatedFunction', 'op.upscale.UpscaleFunction').replace('InterpolatedFunction', 'UpscaleFunction')
ir = ir.replace('DensityFunctions.HolderHolder(Holder<DensityFunction> holder)) {', 'DensityFunctions.HolderHolder h) { var holder = h.function();')
ir = ir.replace('i.cellSizeXz()', 'i.x().cellSize()').replace('i.cellSizeY()', 'i.y().cellSize()')
ir = ir.replace('case UpscaleFunction i -> {', '''case UpscaleFunction i -> {
                if (!i.x().equals(i.z()) || i.x().mode() != UpscaleFunction.Mode.INTERPOLATE_LINEAR ||
                    i.y().cellSize() != 1 && i.y().mode() != UpscaleFunction.Mode.INTERPOLATE_LINEAR) throw new IllegalStateException(i.x()+" "+i.y());''')
for end in ('from', 'to'):
    expr = f'g.{end}Coordinate()'
    ir = ir.replace(expr, f'({expr} instanceof GradientFunction.Coordinate.Absolute a ? a.coordinate() : ((GradientFunction.Coordinate.YAnchor){expr}).anchor().resolveY(model.genContext))')
Path('IrExporter.java').write_text(ir)
run(['javac', '-proc:none', '-d', 'oracle', '-cp', cp, 'TerrainModel.java', 'IrExporter.java', here / 'Main.java'], check=True)
run(['java', '-cp', cp, 'mccuda.oracle.Main', *sys.argv[1:]], check=True)
