#ifdef HEIGHTS
void main(){
#ifdef LIVE
    if(!validBatch())return;
#endif
    int i=index();if(i>=COUNT*256)return;
    int base=(i/256)*B+(i&255),y=MAX_Y;
    while(y>=MIN_Y && int(blocks[base+(y-MIN_Y)*256])==0)y--;
    heights[i]=y;
}
#else
#ifdef LIVE
shared uint counts[128];
#else
#define PREFIX (Q/4)
#define SECTION_WORDS 2224
#endif
shared uint bits[8];
shared uint remap[256];
shared uint entries[256];
shared int width;
shared int n;
int sampleId(int i,bool biome){return biome ? int(zoomed[i]) : int(blocks[i])&127;}
void packSection(int start,int dst,bool biome,int lane){
    if(lane<8)bits[lane]=0;
#ifdef LIVE
    if(!biome)counts[lane]=0;
    int previous=0;
    uint run=0;
#endif
    barrier();
    uint local[8]=uint[8](0,0,0,0,0,0,0,0);
    for(int i=lane;i<4096;i+=128){
        int v=sampleId(start+i,biome);
        local[v>>5]|=1u<<(v&31);
#ifdef LIVE
        if(!biome){
            if(previous!=v){
                if(run!=0)atomicAdd(counts[previous],run);
                previous=v;run=0;
            }
            run++;
        }
#endif
    }
#ifdef LIVE
    if(!biome)atomicAdd(counts[previous],run);
#endif
    for(int j=0;j<8;j++)if(local[j]!=0)atomicOr(bits[j],local[j]);
    barrier();
    if(lane==0){
        n=0;
        for(int j=0;j<8;j++){
            uint b=bits[j];
            while(b!=0){int v=j*32+findLSB(b);remap[v]=uint(n);entries[n++]=uint(v);b&=b-1;}
        }
        width=n==1?0:max(biome?1:4,findMSB(n-1)+1);
        resultWords[dst]=uint((width<<16)|n);
    }
    barrier();
#ifdef LIVE
    if(n>(biome?128:64)){
        if(lane==0)atomicOr(debugValues[dst/(ZOOM_BATCH?SECTIONS*1136:WORDS)],2u);
        return;
    }
    if(!biome && lane<n)resultWords[dst+65+lane]=counts[entries[lane]];
#endif
    if(lane<n)resultWords[dst+1+lane]=entries[lane];
    if(width!=0){
        int per=64/width;
        for(int j=lane;j*per<4096;j+=128){
            uint64_t word=0ul;
            for(int k=0;k<per && j*per+k<4096;k++)word|=uint64_t(remap[sampleId(start+j*per+k,biome)])<<(k*width);
            resultWords[dst+130+2*j]=uint(word);resultWords[dst+131+2*j]=uint(word>>32);
        }
    }
    barrier();
}
void main(){
#ifdef LIVE
    if(!validBatch())return;
#endif
    uint group=gl_WorkGroupID.x+65535u*gl_WorkGroupID.y;
    if(group>=uint(COUNT*SECTIONS))return;
    int section=int(group),ci=section/SECTIONS,sy=section%SECTIONS;
    int lane=int(gl_LocalInvocationID.x),base=ci*WORDS,start=section*4096;
#ifdef LIVE
    if(ZOOM_BATCH){
        packSection(start,section*1136,true,lane);
        return;
    }
#endif
    int dst=base+PREFIX+256+sy*SECTION_WORDS;
    packSection(start,dst,false,lane);
#ifdef LIVE
    if(!BLOCKS_ONLY)
#endif
        packSection(start,dst+960,true,lane);
    uint mask=0u;
    for(int j=0;j<32;j++)mask|=uint(int(blocks[start+lane*32+j])>>7)<<j;
    resultWords[dst+SECTION_WORDS-128+lane]=mask;
    if(sy*128+lane<PREFIX){
        int k=sy*128+lane,b;
#ifdef LIVE
        if(SCATTERED)b=ci;
        else
#endif
        {
            ivec2 c=chunk(ci)+1;
            b=c.y*(pc.w+2)+c.x;
        }
        int q=b*Q+k*4;
        resultWords[base+k]=uint(quarts[q])|(uint(quarts[q+1])<<8)|(uint(quarts[q+2])<<16)|(uint(quarts[q+3])<<24);
    }
    if(sy<2){
        int lxz=sy*128+lane,surface=MIN_Y,ocean=MIN_Y;
        for(int y=MAX_Y;y>=MIN_Y;y--){
            int s=int(blocks[ci*B+(y-MIN_Y)*256+lxz])&127;
            if(s==0)continue;
            if(surface==MIN_Y)surface=y+1;
#ifdef LIVE
            if(stateFlag(pc.motion,motionHigh,s)){ocean=y+1;break;}
#else
            if(((MOTION_MASK>>s)&1ul)!=0ul){ocean=y+1;break;}
#endif
        }
        resultWords[base+PREFIX+lxz]=(uint(surface)&65535u)|(uint(ocean)<<16);
    }
}
#endif
