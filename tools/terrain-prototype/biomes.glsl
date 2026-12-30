// Climate search and zoom adapted from minecraft-terrain-cuda.
// Copyright (c) 2026 bonquifo, MIT (LICENSE.bonquifo).
#ifdef LIVE
#define SEARCH_CHUNKS (NOISE_BATCH ? COUNT : BORDER)
#else
#define SEARCH_CHUNKS BORDER
#endif
int64_t cost(int i,Target t){
    int64_t sum=0;
    for(int j=0;j<7;j++){
        int v=j==6?0:t.climate[j];
        int delta=max(0,max(tree[i].lo[j]-v,v-tree[i].hi[j]+1));
        sum+=int64_t(delta)*delta;
    }
    return sum;
}
uint64_t nextSeed(uint64_t r,int64_t s){return r*(r*6364136223846793005ul+1442695040888963407ul)+uint64_t(s);}
ivec3 jitter(ivec3 p){
    uint64_t r=uint64_t(zoom);
    for(int k=0;k<2;k++)r=nextSeed(nextSeed(nextSeed(r,p.x),p.y),p.z);
    int x=int(r>>24)&1023;r=nextSeed(r,zoom);
    int y=int(r>>24)&1023;r=nextSeed(r,zoom);
    return ivec3(x,y,int(r>>24)&1023);
}
ivec3 corner(int k){return (ivec3(k)>>ivec3(2,1,0))&ivec3(1);}
int zoomQuart(ivec3 block,int ci){
    ivec3 a=block-2,q=a>>2,offset=(a&ivec3(3))<<10;
    ivec3 ix[8];float d[8];float m=100.0;
    for(int k=0;k<8;k++){
        ivec3 e=corner(k),j=offset+(e<<12)+jitter(q+e);ix[k]=j;
        d[k]=(nearSquares[j.x]+nearSquares[j.y])+nearSquares[j.z];m=min(m,d[k]);
    }
    // Each rounded distance differs by <1.14e-6 (three terms, S<=6.31,
    // three unit roundoffs); 8e-6 also covers rounding the cutoff.
    int n=0,best=0;
    for(int k=0;k<8;k++)if(d[k]<=m+8e-6){n++;best=k;}
    if(n>1){
        double exact=100.0lf;
        for(int k=0;k<8;k++)if(d[k]<=m+8e-6){
            ivec3 j=ix[k];double s=(squares[j.x]+squares[j.y])+squares[j.z];
            if(s<exact){exact=s;best=k;}
        }
    }
    q+=corner(best);
#ifdef LIVE
    if(ZOOM_BATCH){
        ivec2 local=q.xz-(origin(ci)>>2)+1;
        int h=pc.height/4+2;
        return ((ci*6+local.x)*6+local.y)*h+q.y-(MIN_Y>>2)+1;
    }
#endif
    int b=((q.z>>2)-pc.cz+1)*(pc.w+2)+((q.x>>2)-pc.cx+1);
#ifdef LIVE
    return b*Q+clamp(q.y-(pc.minY>>2),0,pc.height/4-1)*16+(q.z&3)*4+(q.x&3);
#else
    return b*Q+clamp(q.y+16,0,95)*16+(q.z&3)*4+(q.x&3);
#endif
}
void main(){
#ifdef LIVE
    if(!validBatch())return;
#endif
    int i=index();
#ifdef BIOME_COLUMNS
    ivec2 p;
#ifdef LIVE
    if(SCATTERED){
        int side=NOISE_BATCH ? 4 : 5,n=side*side;
        if(i>=COUNT*n)return;
        int k=i%n;
        p=origin(i/n)+4*ivec2(k%side,k/side);
    }else
#endif
    {
        if(i>=BORDER*16)return;
        int b=i/16;
        p=16*(ivec2(pc.cx,pc.cz)-1+ivec2(b%(pc.w+2),b/(pc.w+2)))+4*ivec2(i&3,(i>>2)&3);
    }
    float c[6];climateColumns(p.x,0,p.y,c);
    for(int j=0;j<6;j++)bcols[i*6+j]=c[j];
#elif defined(SEARCH)
    int runs=Q/128;
    if(i>=SEARCH_CHUNKS*16*runs)return;
    int b=i/(16*runs),col=i&15,run=(i/16)%runs;
    float c[6];for(int j=0;j<6;j++)c[j]=bcols[(b*16+col)*6+j];
    int x=16*(pc.cx-1+b%(pc.w+2))+4*(col&3),z=16*(pc.cz-1+b/(pc.w+2))+4*(col>>2);
#ifdef LIVE
    if(NOISE_BATCH){ivec2 p=origin(b);x=p.x+4*(col&3);z=p.y+4*(col>>2);}
#endif
    int root=0,limit=nodeCount;
#ifdef REGIONS
    root=int(debugValues[5*COUNT+b*16+col]);
    limit=tree[root].end;
#endif
    int prev=-1;
    for(int y=run*8;y<run*8+8;y++){
        float a[6];climate(x,y*4+MIN_Y,z,c,a);
        Target t;
        for(int j=0;j<6;j++){
            float q=a[j]*10000.0;
#ifdef LIVE
            if(!(abs(q)<=268435456.0)){atomicOr(debugValues[SEARCH_CHUNKS+b],1u);q=0.0;}
#endif
            t.climate[j]=int(q);
        }
        t.distance=prev<0 ? 0x7fffffffffffffffl : cost(prev,t)+1;
        for(int node=root;node<limit;){
            int64_t d=cost(node,t);
            if(d>=t.distance){node=tree[node].end;continue;}
            if(tree[node].biome>=0){t.winner=node;t.distance=d;}
            node++;
        }
#ifdef REGIONS
        // Lithostitched samples individual points; MultiNoise resolves a volume.
        // Quantization can differ, so mark those rare points for the scalar sampler.
        float point[6];climatePoint(x,y*4+MIN_Y,z,point);
        int dst=(b*Q+y*16+col)*9;
        uint flags=0u;
        for(int j=0;j<6;j++){
            if(int(point[j]*10000.0)!=t.climate[j])flags=0x80000000u;
            resultWords[dst+j]=uint(t.climate[j]);
        }
        resultWords[dst+6]=uint(t.winner)|flags;
        resultWords[dst+7]=uint(t.distance);
        resultWords[dst+8]=uint(t.distance>>32);
#else
        targets[b*Q+y*16+col]=t;
#endif
        prev=t.winner;
    }
#elif defined(CHAIN)
    if(i>=SEARCH_CHUNKS)return;
#ifdef LIVE
    int prev=NOISE_BATCH ? -1 : int(debugValues[i]);
    if(NOISE_BATCH){
        // The worker that publishes the chunk, not the queue owner, owns lastResult.
        Target first=targets[i*Q];
        int base=5*COUNT+9*i;
        for(int j=0;j<6;j++)debugValues[base+j]=uint(first.climate[j]);
        debugValues[base+6]=uint(first.winner);
        debugValues[base+7]=uint(first.distance);
        debugValues[base+8]=uint(first.distance>>32);
    }
#else
    int prev=-1;
#endif
    for(int p=0;p<Q;p++){
        int j=i*Q+(p&~63)+((p&12)<<2)+((p&3)<<2)+((p>>4)&3);
        Target t=targets[j];
        if(prev<0 || (t.winner!=prev && cost(prev,t)!=t.distance))prev=t.winner;
        quarts[j]=uint8_t(tree[prev].biome);
    }
#ifdef LIVE
    debugValues[i]=uint(prev);
#endif
#elif defined(ZOOM)
    if(i>=COUNT*B)return;
#ifdef LIVE
    if(PACKED_INPUT){
        // One uint offset per section, in words from the per-chunk base.
        int base=int(debugValues[5*COUNT+i/B]);
        int record=base+int(debugValues[base+(i%B)/4096]);
        int header=int(debugValues[record]),width=header>>16;
        int id=0;
        if(width!=0){
            int per=64/width,j=i&4095;
            int a=record+1+(header&65535)+2*(j/per);
            uint64_t bits=packUint2x32(uvec2(debugValues[a],debugValues[a+1]));
            id=int(bits>>((j%per)*width))&((1<<width)-1);
        }
        zoomed[i]=uint8_t(debugValues[record+1+id]);
        return;
    }
#endif
    ivec2 pos=origin(i/B)+ivec2(i&15,(i>>4)&15);
    zoomed[i]=quarts[zoomQuart(ivec3(pos.x,(i%B)/256+MIN_Y,pos.y),i/B)];
#endif
}
