#pragma once
#include <algorithm>
#include <array>
#include <cassert>
#include <cstring>
#include <fstream>
#include <vector>
#include "mccuda/terrain.h"

struct Seed {
    double offsets[1024][4];
    uint8_t perm[1024][256];
    mcc::StackLayer layers[1024];
    int stacks[64][2], sites[64][3];
    struct Site { double xs,ys,ox,oy,oz,smear; } setup[512];
    mcc::AxisRec yaxis[49*512];
    struct Knot { int child,count,coord; float value,loc,der; } knots[1024];
    uint64_t randoms[8][2];
    int clay[192];
    int64_t zoom;
    double squares[8192];
    float nearSquares[8192], temperature[128];
    int frozen[128];
    float amplitudes[3];
    uint8_t simplex[5][256];
    int siteCount,nodeCount;
    struct Node { int lo[7],hi[7],end,biome; } tree[16384];
};

static_assert(offsetof(Seed, tree)==764316 && sizeof(Seed::Node)==64);
static_assert(sizeof(mcc::StackLayer)==16 && sizeof(mcc::AxisRec)==12);

inline void initialize(Seed& s,const mcc::TerrainSeed& seed){
    using namespace mcc;
    const auto& tables=seed.tables;
    assert(tables.octaves.size()<=1024 && tables.layers.size()<=1024);
    std::copy(tables.layers.begin(),tables.layers.end(),s.layers);
    for(size_t i=0;i<tables.octaves.size();++i){
        const auto& o=tables.octaves[i];
        s.offsets[i][0]=o.ox; s.offsets[i][1]=o.oy; s.offsets[i][2]=o.oz;
        memcpy(s.perm[i],o.perm,256);
    }
    auto addStack=[&](int i,StackRef r){s.stacks[i][0]=r.first_layer;s.stacks[i][1]=r.count;};
    s.siteCount=0;
    auto addSite=[&](int i,StackRef r,double xs,double ys,bool smear){
        s.sites[i][0]=r.first_layer;s.sites[i][1]=r.count;s.sites[i][2]=s.siteCount;
        for(int j=0;j<r.count;j++){
            const auto& l=tables.layers[r.first_layer+j];
            const auto& o=tables.octaves[l.octave];
            assert(s.siteCount<512);
            s.setup[s.siteCount++]={xs*l.frequency,ys*l.frequency,o.ox,o.oy,o.oz,smear?o.smear:0};
        }
    };
    auto rng=[&](int i,const XoroshiroPositional& r){s.randoms[i][0]=r.lo();s.randoms[i][1]=r.hi();};
    rng(0,seed.random);rng(1,seed.aquifer_random);rng(2,seed.ore_random);
#include "model.inc"
    for(int row=0;row<49;row++)for(int j=0;j<s.siteCount;j++){
        auto l=s.setup[j];int y=row*8-64;
        s.yaxis[row*s.siteCount+j]=l.smear ? axis_smeared_y(y,l.ys,l.oy,l.smear) : axis_plain(y,l.ys,l.oy);
    }
    s.zoom=seed.zoom_seed;
    memcpy(s.clay,seed.clay_bands,sizeof s.clay);
    for(int i=0;i<8192;i++){
        double a=double((i>>10)&3)/4.0-(i>=4096?1.0:0.0);
        double v=a+(double(i&1023)/1024.0-0.5)*0.9;
        s.squares[i]=v*v;s.nearSquares[i]=float(s.squares[i]);
    }
    assert(seed.tm.biomes.size()<=128 && seed.tm.palette.size()<=64);
    for(size_t i=0;i<seed.tm.biomes.size();i++){
        s.temperature[i]=seed.tm.biomes[i].temperature;
        s.frozen[i]=seed.tm.biomes[i].frozen_modifier;
    }
    for(int i=0;i<3;i++){
        s.amplitudes[i]=seed.temp.frozen_amp[i];
        memcpy(s.simplex[i],seed.temp.frozen[i].perm,256);
    }
    memcpy(s.simplex[3],seed.temp.biome_info.perm,256);
    std::ifstream tree("tree.bin",std::ios::binary|std::ios::ate);
    auto bytes=tree.tellg();
    if(bytes<=0 || size_t(bytes)>sizeof(s.tree) || size_t(bytes)%sizeof(Seed::Node))
        throw std::runtime_error("missing or invalid biome search tree");
    tree.seekg(0);
    if(!tree.read(reinterpret_cast<char*>(s.tree),bytes))throw std::runtime_error("cannot read biome search tree");
    s.nodeCount=bytes/sizeof(Seed::Node);
}
