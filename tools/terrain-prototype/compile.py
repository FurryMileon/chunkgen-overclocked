from pathlib import Path
from subprocess import run
from array import array
import sys
import os

sys.dont_write_bytecode=True
import lower

src=Path(__file__).resolve().parent
stages='biome_columns search chain zoom axes columns corners grid skip cells fill heights material pack'.split()

def spirv(stage):
    file=Path(stage+'.spv')
    run(['glslc','--target-env=vulkan1.2','-I.', '-I'+str(src), '-D'+stage.upper(),src/'terrain.comp','-o',file],check=True)
    words=array('I',file.read_bytes())
    # Mark each arithmetic result, including the hidden spline intermediates.
    i=5
    caps=modes=annotations=None
    precise=[]
    while i<len(words):
        n=words[i]>>16
        op=words[i]&65535
        if op==17:caps=i+n
        if op==16:
            modes=i+n
            main=words[i+1]
        if op==71 and annotations is None: annotations=i
        if op in (129,131,133,136,142):precise.extend([3<<16|71,words[i+2],42])
        i+=n
    words[annotations:annotations]=array('I',precise)
    for size in (32,64):
        for mode in (4461,4462): words[modes:modes]=array('I',[4<<16|16,main,mode,size])
    words[caps:caps]=array('I',[2<<16|17,4466,2<<16|17,4467])
    file.write_bytes(words.tobytes())
    run(['spirv-val','--target-env','vulkan1.2','--scalar-block-layout',file],check=True)

def host():
    cpu=lower.ref/'cpu'
    cxx=[os.environ.get('CXX','g++'),'-std=c++20','-O2','-ffp-contract=off','-I.','-I'+str(cpu/'include')]
    sources=sorted((cpu/'src').glob('*.cpp'))
    run([*cxx,'-c',*sources],check=True)
    objects=[p.with_suffix('.o').name for p in sources]
    run([*cxx,src/'main.cpp',*objects,'-lvulkan','-o','terrain'],check=True)

for stage in sys.argv[1:] or [*stages,'host']:
    if stage=='host':host()
    elif stage in stages:spirv(stage)
    else:raise SystemExit('unknown stage: '+stage)
