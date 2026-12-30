// Terrain math adapted from minecraft-terrain-cuda, Copyright (c) 2026 bonquifo, MIT (LICENSE.bonquifo).
bool threshold(int id,int x,int y,int z,double low,double high){
    double n=double(pointNoise(id,dvec3(x,y,z)));
    return n>=low && n<=high;
}
#ifdef LIVE
bool inBiome(int b,uint64_t m0,uint64_t m1,uint64_t m2,uint64_t m3){
    uint64_t mask=b<128?(b<64?m0:m1):(b<192?m2:m3);
    return ((mask>>(b&63))&1ul)!=0ul;
}
#else
bool inBiome(int b,uint64_t lo,uint64_t hi){return (((b<64?lo:hi)>>(b&63))&1ul)!=0ul;}
#endif
bool vertical(int id,int x,int y,int z,int a,int b){
    if(y<=a)return true;
    if(y>=b)return false;
    u64vec2 r=atPos(id+3,x,y,z);
#ifdef LIVE
    if(pc.legacy!=0)return double(legacyFloat(id+3,x,y,z))<1.0lf-double(y-a)/double(b-a);
#endif
    return double(randf(r))<1.0lf-double(y-a)/double(b-a);
}
int band(int x,int y,int z){
    int k=int(floor(double(pointNoise(CLAY_BANDS_OFFSET,dvec3(x,0,z))*4.0)+0.5lf));
    return clay[(y+k+192)%192];
}
float oreGap(int kind,int x,int y,int z){
#ifdef LIVE
    switch(kind){
    case 2:return query7(x,y,z);
    case 3:return query8(x,y,z);
    case 4:return query9(x,y,z);
    case 5:return query10(x,y,z);
    case 6:return query11(x,y,z);
    case 7:return query12(x,y,z);
    }
#endif
    return kind==0?query5(x,y,z):query6(x,y,z);
}
int ore(int kind,int x,int y,int z,int ci,int normal,int raw,int filler,float chance){
#ifdef LIVE
    float c[16],o[16];int u=column(ci,x,z);
    for(int j=0;j<pc.channels;j++)c[j]=interp(u,j,y-pc.minY,x,z);
#else
    float c[8],o[4];int u=column(ci,x,z);
    for(int j=5;j<8;j++)c[j]=interp(u,j,y+64,x,z);
#endif
    oreFields(x,y,z,c,o);
    float density=o[kind*2];if(density<=0.0)return -1;
    u64vec2 r=atPos(2,x,y,z);if(randf(r)>density)return -1;
    if(randf(r)<o[kind*2+1] && oreGap(kind,x,y,z)<0.0)return randf(r)<chance?raw:normal;
    return filler;
}
#ifdef TABLE
#include "material-table.glsl"
#else
int material(int ci,int x,int y,int z,int biome,int gx,int gz,int above,int below,int water,int depth,double secondary,int preliminary){
#ifdef LIVE
    return -2;
#else
#include "rules.glsl"
    return 1;
#endif
}
#endif
#define MIN_BLOCK_Y MIN_Y
#define MAX_BLOCK_Y MAX_Y
const int AIR=0,STONE=1,WATER=2,LAVA=3,PACKED_ICE=11,SNOW_BLOCK=12,FLUID_UPDATE=128;
int blockIndex(int base,int y){return base+(y-MIN_BLOCK_Y)*256;}
int oldBlock(int base,int y){
    return y<MIN_BLOCK_Y || y>MAX_BLOCK_Y ? AIR : int(blocks[blockIndex(base,y)])&(FLUID_UPDATE-1);
}
int badlands(int base,int x,int z,int top){
    double a=abs(double(pointNoise(BADLANDS_SURFACE,dvec3(x,0,z)))*8.25lf);
    double b=double(pointNoise(BADLANDS_PILLAR,dvec3(x,0,z)*0.2lf)*15.0);
    double pillar=min(a,b);
    if(pillar<=0.0lf)return top;
    double v=abs(double(pointNoise(BADLANDS_PILLAR_ROOF,dvec3(x,0,z)*0.75lf))*1.5lf);
    int start=min(MAX_BLOCK_Y,int(floor(64.0lf+min(pillar*pillar*2.5lf,ceil(v*50.0lf)+24.0lf))));
    if(top>=start)return top;
    for(int y=start;y>=MIN_BLOCK_Y;y--){
        int s=oldBlock(base,y);
        if(s==STONE)break;
        if(s==WATER)return top;
    }
    for(int y=start;y>=MIN_BLOCK_Y && oldBlock(base,y)==AIR;y--)blocks[blockIndex(base,y)]=uint8_t(STONE);
    return start;
}
int perm2(int i,int j){return int(simplex[i*256+(j&255)]);}
double simplexCorner(int i,dvec2 v){
    double t=0.5lf-v.x*v.x-v.y*v.y;if(t<0.0lf)return 0.0lf;
    t*=t;dvec2 g=dvec2(grad(i%12).xy);return t*t*(g.x*v.x+g.y*v.y);
}
float simplexNoise(int k,dvec2 p){
    const double root=1.7320508075688772lf, f=(root-1.0lf)*0.5lf,g=(3.0lf-root)/6.0lf;
    ivec2 i=ivec2(floor(p+(p.x+p.y)*f));
    dvec2 q=p-(dvec2(i)-double(i.x+i.y)*g);
    ivec2 j=q.x>q.y ? ivec2(1,0) : ivec2(0,1);
    double a=simplexCorner(perm2(k,i.x+perm2(k,i.y)),q);
    double b=simplexCorner(perm2(k,i.x+j.x+perm2(k,i.y+j.y)),q-dvec2(j)+g);
    double c=simplexCorner(perm2(k,i.x+1+perm2(k,i.y+1)),q-1.0lf+2.0lf*g);
    return float(70.0lf*(a+b+c));
}
bool melts(int biome,int x,int z){
    if(frozen[biome]!=0){
        dvec2 p=dvec2(x,z),q=p*0.05lf;float v=0.0;
        for(int i=0;i<3;i++){
            v+=amplitudes[i]*simplexNoise(i,q);
            q*=0.5lf;
        }
        if(double(v*7.0)+double(simplexNoise(3,p*0.2lf))<0.3lf && double(simplexNoise(3,p*0.09lf))<0.8lf)return true;
    }
    return temperature[biome]>0.1;
}
void iceberg(int base,int x,int z,int firstFree,int preliminary,int biome){
    double a=abs(double(pointNoise(ICEBERG_SURFACE,dvec3(x,0,z)))*8.25lf);
    double b=double(pointNoise(ICEBERG_PILLAR,dvec3(x,0,z)*1.28lf)*15.0);
    double ice=min(a,b);if(ice<=1.8lf)return;
    double v=abs(double(pointNoise(ICEBERG_PILLAR_ROOF,dvec3(x,0,z)*1.17lf))*1.5lf);
    double top=min(ice*ice*1.2lf,ceil(v*40.0lf)+14.0lf);
    if(melts(biome,x,z))top-=2.0lf;
    if(top<=2.0lf)return;
    int bottom=int(63.0lf-top-7.0lf),end=int(top+63.0lf);
    u64vec2 r=atPos(0,x,0,z);int maxSnow=2+bounded(r,4u);int snowHeight=81+bounded(r,10u);int snow=0;
    for(int y=max(firstFree,end+1);y>=max(preliminary,MIN_BLOCK_Y);y--){
        int s=oldBlock(base,y);
        if((s==AIR && y<end && randd(r)>0.01lf) || (s==WATER && y>bottom && y<63 && randd(r)>0.15lf)){
            int state=(snow<=maxSnow && y>snowHeight)?SNOW_BLOCK:PACKED_ICE;
            if(state==SNOW_BLOCK)snow++;
            if(y<=MAX_BLOCK_Y){
                int k=blockIndex(base,y);
#ifdef LIVE
                // BlockColumn.setBlock vetoes carved positions *after* the draw and
                // does not undo the surface extension's attempted snow placement.
                if(int(carved[k])!=0)continue;
#endif
                blocks[k]=uint8_t(state|(int(blocks[k])&FLUID_UPDATE));
            }
        }
    }
}
void main(){
#ifdef LIVE
    if(!validBatch())return;
#endif
    int i=index();if(i>=COUNT*256)return;
    int ci=i/256,lx=i&15,lz=(i>>4)&15,base=ci*B+(i&255);
    ivec2 p=origin(ci);int x=p.x+lx,z=p.y+lz;
    int gx=heights[i+int(lx<15)]-heights[i-int(lx>0)];
    int gz=heights[i+16*int(lz<15)]-heights[i-16*int(lz>0)];
    int top=heights[i],firstFree=top+1;
    int biome=int(zoomed[blockIndex(base,min(firstFree,MAX_BLOCK_Y))]);
    if(biome==ERODED_BADLANDS)top=badlands(base,x,z,top);
    int w=gridWidth(ci),g=gridIndex(ci,ivec2(16,8),w);
    float h0=weighted(lx/16.0,float(levels[g].x),float(levels[g+4].x));
    float h1=weighted(lx/16.0,float(levels[g+4*w].x),float(levels[g+4*w+4].x));
    u64vec2 r=atPos(0,x,0,z);
    double randomDepth=randd(r);
#ifdef LIVE
    if(pc.legacy!=0)randomDepth=legacyDouble(0,x,0,z);
    bool uncovered=false;
#endif
    int depth=int(double(pointNoise(SURFACE,dvec3(x,0,z)))*2.75lf+3.0lf+randomDepth*0.25lf);
    double secondary=double(pointNoise(SURFACE_SECONDARY,dvec3(x,0,z)));
    int preliminary=int(floor(lp(lz/16.0,h0,h1)))+depth-8;
    int above=0,water=INT_MIN,ceiling=INT_MAX;
    for(int y=top;y>=MIN_BLOCK_Y;y--){
        int s=oldBlock(base,y);
#ifdef LIVE
        int opening=int(carved[blockIndex(base,y)]);
        if(s!=STONE)uncovered=uncovered && opening!=0;
#endif
        if(s==AIR){above=0;water=INT_MIN;continue;}
        if(s!=STONE){if(water==INT_MIN)water=y+1;continue;}
        if(y<=ceiling){
            int j=y-1;while(j>=MIN_BLOCK_Y && oldBlock(base,j)==STONE)j--;
            ceiling=j<MIN_BLOCK_Y ? MIN_BLOCK_Y-32512 : j+1;
        }
        int k=blockIndex(base,y);
        above++;
        int state=material(ci,x,y,z,int(zoomed[k]),gx,gz,above,y-ceiling+1,water,depth,secondary,preliminary);
#ifdef LIVE
        if(state==-2){atomicOr(debugValues[ci],1u);return;}
        if(opening!=0 && (state<0 || !stateFlag(pc.uncarvable,uncarvableHigh,state))){
            int cut=opening&~64;
            if(cut!=STONE){uncovered=uncovered || above==1;blocks[k]=uint8_t(cut);continue;}
        }
        if(uncovered && state>=0 && state==pc.dirt)
            state=material(ci,x,y,z,int(zoomed[k]),gx,gz,1,y-ceiling+1,water,depth,secondary,preliminary);
        uncovered=false;
        if(state==-2){atomicOr(debugValues[ci],1u);return;}
        if(state<0)state=AIR;
        bool fluid=stateFlag(pc.liquid,liquidHigh,state);
        blocks[k]=uint8_t(fluid ? state|FLUID_UPDATE : state);
#else
        blocks[k]=uint8_t(state==WATER || state==LAVA ? state|FLUID_UPDATE : state);
#endif
    }
    if(biome==FROZEN_OCEAN || biome==DEEP_FROZEN_OCEAN)iceberg(base,x,z,firstFree,preliminary,biome);
}
