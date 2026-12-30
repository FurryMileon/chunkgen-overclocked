"""Lower the oracle IR to GLSL and emit the matching host index tables."""
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import sys

here = Path(__file__).resolve().parent
os.chdir(here.parents[1] / 'build/terrain')
ref = Path(os.getenv('TERRAIN_CUDA', 'terrain-cuda'))
sys.path.insert(0, str(ref / 'cuda/codegen'))
from gen_router import Gen, IR, f32, f64, spline_coords

model = json.loads(Path('terrain.json').read_text())
g = Gen(IR('ir.json'), model)
N = g.ir.nodes

def f(bits):
    return 'uintBitsToFloat(0x%08xu)' % (bits & 0xffffffff)

def fl(v):
    return f(struct.unpack('<I', struct.pack('<f', float(v)))[0])

def d(v):
    return 'uint64BitsToDouble(0x%016xul)' % struct.unpack('<Q', struct.pack('<d', v))[0]

# Each child spline is encoded by an offset into a compact array of knots.
knots = []
maxdepth = 0

def spline(s, coords, depth=0):
    global maxdepth
    if 'k' in s:
        return (-1, 0, 0, s['k'])
    maxdepth = max(maxdepth, depth + 1)
    children = [spline(v, coords, depth + 1) for v in s['val']]
    start = len(knots)
    for (p, n, c, v), loc, der in zip(children, s['loc'], s['der']):
        knots.append((p, n, c, v, loc, der))
    return (start, len(children), coords.index(s['coord']), 0)

roots = {}
for i, node in N.items():
    if node['t'] == 'spline':
        coords = list(dict.fromkeys(spline_coords(node['spline'])))
        assert len(coords) <= 4
        roots[i] = spline(node['spline'], coords), coords


def emit(name, outputs, sem='volume', inputs=None):
    args = 'int x, int y, int z'
    if sem == 'axis': args += ',int u, int row'
    if inputs: args += f', float arg[{len(inputs)}]'
    out = [f'void {name}({args}, out float result[{len(outputs)}]) {{']
    done = {}
    if inputs:
        done.update((i, f'arg[{a}]') for a,i in enumerate(inputs))
    def walk(i):
        if i in done: return done[i]
        n = N[i]
        t = n['t']
        def sub(k): return walk(n[k])
        if t == 'constant': val = f(n['v'])
        elif t in ('blend_density', 'cache'): val = sub('in')
        elif t == 'simple': val = {'blend_alpha':'1.0', 'blend_offset':'0.0', 'beardifier':'0.0'}[n['kind']]
        elif t == 'slice':
            assert n['coord'] == 0 and (n['axis'] != 'y' or not N[n['in']]['axes'] & 2)
            val = sub('in')
        elif t == 'gradient':
            mode, frm, lo, hi, _, start, step = g.gradient_plan(n)
            assert mode == 0
            val = f"{fl(start)}+float(clamp({n['axis']},{lo},{hi})-({frm}))*{fl(step)}"
        elif t == 'binary':
            op,a,b,inv,lc,rc = g.binary_plan(n)
            left = walk(a)
            if op == 'pass': val = left
            elif op == 'divc': val = left+'*'+fl(inv)
            else:
                right = walk(b)
                if op == 'div': val = f'float(double({left}) / double({right}))'
                elif op in ('min','max'):
                    cmp = '<' if op == 'min' else '>'
                    val = f'{right} {cmp} {left} ? {right} : {left}'
                else: val = left + {'add':'+','mul':'*','sub':'-'}[op] + right
                if sem == 'point' and op in ('mul','div') and not lc and not rc:
                    val = f'{left} == 0.0 ? 0.0 : {val}'
        elif t == 'unary':
            a = sub('in')
            val = {'abs':f'abs({a})','cube':f'{a}*{a}*{a}', 'square':f'{a}*{a}', 'negate':f'-{a}',
                   'half_negative':f'{a}>0.0 ? {a} : {a}*0.5', 'quarter_negative':f'{a}>0.0 ? {a} : {a}*0.25',
                   'squeeze':f'squeeze({a})'}[n['op']]
        elif t == 'clamp': val = f"clamp({sub('in')},{f(n['min'])},{f(n['max'])})"
        elif t == 'lerp':
            a,b,c = sub('alpha'),sub('first'),sub('second')
            val = f'{a}==0.0 ? {b} : ({a}==1.0 ? {c} : lp({a},{b},{c}))'
        elif t == 'range_choice':
            a=sub('in')
            val = f"{a}>={f(n['min_inclusive'])} && {a}<{f(n['max_exclusive'])} ? {sub('when_in')} : {sub('when_out')}"
        elif t == 'interval_select':
            a=sub('in')
            val = ''.join(f'{a}<{f(th)} ? {walk(k)} : ' for th,k in zip(n['thresholds'],n['functions'])) + walk(n['functions'][-1])
        elif t == 'spline':
            (p,num,c,_),coords=roots[i]
            params=','.join([walk(k) for k in coords]+['0.0']*(4-len(coords)))
            val=f'eval{maxdepth}({p},{num},{c},vec4({params}))'
        elif t in ('shift_a','shift_b','noise'):
            idx=g.noise_index[n['noise']]
            if t!='noise':
                axis='ivec3(z,x,0)' if t=='shift_b' else 'ivec3(x,0,z)'
                if sem=='point': val=f'pointNoise({idx},dvec3({axis})*0.25lf)*4.0'
                else: val=f'volumeNoise({idx},{axis},0.25lf,0.25lf)*4.0'
            else:
                sx,sy=f64(n['xz_scale']),f64(n['y_scale'])
                if not all(n[f'shift_{a}_zero'] for a in 'xyz'):
                    val = f"pointNoise({idx},dvec3(x,y,z)*dvec3({d(sx)},{d(sy)},{d(sx)})+dvec3({sub('shift_x')},{sub('shift_y')},{sub('shift_z')}))"
                elif sem=='point': val = f'pointNoise({idx},dvec3(x,y,z)*dvec3({d(sx)},{d(sy)},{d(sx)}))'
                elif sem=='axis': val = f'axisNoise({g.axis_site(0,idx,sx,sy,0)},u,row)'
                else: val = f'volumeNoise({idx},ivec3(x,y,z),{d(sx)},{d(sy)})'
        elif t=='blended_noise':
            assert sem=='axis'
            sx=684.412*f64(n['xz_scale']); sy=684.412*f64(n['y_scale'])
            sites=[g.axis_site(1,0,sx/f64(n['xz_factor']),sy/f64(n['y_factor']),1),g.axis_site(2,0,sx,sy,1),g.axis_site(3,0,sx,sy,1)]
            val = f'blendNoise({sites[0]},{sites[1]},{sites[2]},u,row)'
        else: raise ValueError(n)
        done[i] = 'v'+str(i)
        out.append(f'float v{i} = {val};')
        return done[i]
    for j,i in enumerate(outputs): out.append(f'result[{j}] = {walk(i)};')
    return '\n'.join(out+['}'])

channels=g.chans+g.ore_chans
assert len(channels)==8 and len(g.col_a)==4 and len(g.col_b)==6
code=[emit('columns',[N[i]['in'] for i in g.col_a]),emit('corners',[N[i]['in'] for i in channels],'axis',g.col_a),
      emit('blockDensity',[g.root],inputs=channels),emit('oreFields',g.ore_roots,inputs=channels),
      emit('climateColumns',[N[i]['in'] for i in g.col_b]),emit('climate',g.climate_roots,inputs=g.col_b)]
upper=g.fts['upper_bound']
probes=[upper]+[N[i]['in'] for i in g.pt_slices]
code+=[emit('volumeUpper',probes),emit('pointUpper',probes,'point'),
       emit('probeDensity',[g.fts['density']],'point',g.pt_slices)]
for j,root in enumerate(g.point_roots[:-1]):
    code.append(emit(f'point{j}',[root],'point'))
    code.append(f'float query{j}(int x,int y,int z){{float a[1];point{j}(x,y,z,a);return a[0];}}')
assert len(g.pt_slices)==3 and len(g.ore_rules)==2
spline_body=(here/'spline.glsl').read_text()
for level in range(1,maxdepth+1):
    body=spline_body.replace('LEVEL',str(level)).replace('CHILD',str(level-1))
    if level==1: body=re.sub('eval0\\([^;]+?\\)', '0.0', body)
    code.insert(max(0, level-1),body)

# Rule predicates and results share one context. Preserve all first-match branches.
g.emit_rules()
noise=lambda k:g.noise_index['minecraft:'+k]
def cond(c):
    t=c['t']
    if t=='ref':return cond(c['cond'])
    if t=='biome':
        mask=sum(1<<b for b in set(c['biomes']))
        return f'inBiome(biome,0x{mask&((1<<64)-1):x}ul,0x{mask>>64:x}ul)'
    if t=='not':return '!('+cond(c['cond'])+')'
    if t=='noise_threshold':return f"threshold({g.noise_index[c['noise']]},x,{('y' if c['is_3d'] else '0')},z,{d(f64(c['min']))},{d(f64(c['max']))})"
    if t=='vertical_gradient':return f"vertical({g.rand_names.index(c['random_name'])},x,y,z,{c['true_at_and_below']},{c['false_at_and_above']})"
    if t in ('y_above','water'):
        pre='water==INT_MIN || ' if t=='water' else ''
        base='water+' if t=='water' else ''
        return pre+'y'+('+above' if c['add_stone_depth'] else '')+f">={base}({c.get('offset', c.get('anchor'))})+depth*{c['surface_depth_multiplier']}"
    if t=='stone_depth':
        return ('below' if c['ceiling'] else 'above')+'<='+str(1+c['offset'])+('+depth' if c['add_surface_depth'] else '')+(f"+int((secondary+1.0lf)*0.5lf*{c['secondary_depth_range']})" if c['secondary_depth_range'] else '')
    return {'steep':'gx<=-4 || gz>=4','hole':'depth<=0','above_preliminary_surface':'y>=preliminary'}[t]

def rule(r):
    t=r['t']
    if t=='ref':return rule(r['rule'])
    if t=='sequence':return '\n'.join(map(rule,r['rules']))
    if t=='condition':return 'if ('+cond(r['if'])+') {\n'+rule(r['then'])+'\n}'
    if t=='block':return f"return {r['state']};"
    if t=='ore_vein':
        i=g.ore_rules.index(r)
        return f"{{int s=ore({i},x,y,z,ci,{r['ore']},{r['raw_ore']},{r['filler']},{f(r['raw_ore_chance'])}); if(s>=0)return s;}}"
    if t=='bandlands':return 'return band(x,y,z);'
    raise ValueError(t)
Path('rules.glsl').write_text(rule(model['material_rule']))
for key in ('surface','surface_secondary','clay_bands_offset','badlands_pillar','badlands_pillar_roof','badlands_surface','iceberg_pillar','iceberg_pillar_roof','iceberg_surface'):
    code.append(f'#define {key.upper()} {noise(key)}')
for key in ('eroded_badlands','frozen_ocean','deep_frozen_ocean'):
    code.append(f"#define {key.upper()} {model['biome_names'].index('minecraft:'+key)}")
code.append('#define MOTION_MASK 0x'+Path('motion.bits').read_text()+'ul')
Path('graph.glsl').write_text('\n'.join(code)+'\n')
with open('model.inc','w') as out:
    for i,k in enumerate(g.noise_keys):print(f'addStack({i},tables.noise.at("{k}"));',file=out)
    for i,(kind,idx,xz,y,smear) in enumerate(g.axis_sites):
        stack=f'tables.noise.at("{g.noise_keys[idx]}")' if kind==0 else f'tables.blended.at({g.blended_ids[idx]}).'+['','main','min_limit','max_limit'][kind]
        print(f'addSite({i},{stack},{xz},{y},{smear});',file=out)
    for i,name in enumerate(g.rand_names):print(f'rng({i+3},seed.gradient_random.at("{name}"));',file=out)
    for i,(p,n,c,v,l,r) in enumerate(knots):print(f's.knots[{i}]={{{p},{n},{c},bits2f({v}u),bits2f({l}u),bits2f({r}u)}};',file=out)
assert len(knots)<=1024 and len(g.axis_sites)<=64 and len(g.noise_keys)<=64
print(len(knots),'spline knots, depth',maxdepth,',',len(g.axis_sites),'axis sites')
