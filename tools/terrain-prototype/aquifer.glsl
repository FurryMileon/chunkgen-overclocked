const ivec2 scan[13]=ivec2[](ivec2(0),ivec2(-2,-1),ivec2(-1,-1),ivec2(0,-1),ivec2(1,-1),ivec2(-3,0),ivec2(-2,0),ivec2(-1,0),ivec2(1,0),ivec2(-2,1),ivec2(-1,1),ivec2(0,1),ivec2(1,1));
// Aquifer math adapted from minecraft-terrain-cuda, Copyright (c) 2026 bonquifo, MIT (LICENSE.bonquifo).
const int DRY_LEVEL=-32512;
const int LAVA_LEVEL=-54;
ivec2 globalFluid(int y){return y<LAVA_LEVEL?ivec2(LAVA_LEVEL,3):ivec2(63,2);}
int fluidAt(ivec2 status,int y){return y<status.x ? status.y : 0;}
bool excludesFluid(int ci,ivec2 p,int x,int y,int z){
    ivec2 local=ivec2(x,z)-p;
    if(((x|z)&3)!=0 || any(lessThan(local,ivec2(0))) || any(greaterThan(local,ivec2(16))))
        return query4(x,y,z)>0.0;
    // Java's aligned point lookup reuses the quart-volume samples from final density.
#ifdef LIVE
    if(pc.tallChannels!=0)return volumeExclusion(x,y,z)>0.0;
#endif
    ivec2 g=local>>2;
    int i;
#ifdef LIVE
    if(SCATTERED)i=ci*25+g.y*5+g.x;
    else
#endif
    {
        g+=4*chunk(ci);
        ivec2 area=(g>>2)+1;
        i=(area.y*(pc.w+2)+area.x)*16+(g.y&3)*4+(g.x&3);
    }
#ifdef LIVE
    float depth=1.5-float(clamp(y,-64,320)+64)*0.0078125+bcols[i*6+4];
#else
    float depth=1.5-float(clamp(y,-64,320)+64)*0.0078125+cols[(g.x+g.y*CW)*4];
#endif
    return depth>0.9 && bcols[i*6+3]< -0.225;
}
ivec2 computeFluid(int ci,ivec2 p,int x,int y,int z){
    ivec2 base=globalFluid(y);int lowest=INT_MAX;bool under=false;
    int w=gridWidth(ci),g=gridIndex(ci,ivec2(16,8),w);
    ivec2 local=(ivec2(x,z)-p)>>2;
    for(int i=0;i<13;i++){
        int h=gridLevel(g,w,local+4*scan[i]),v=h+8;
        if(i==0 && y-12>v)return base;
        if(i==0 || y+12>v){
            ivec2 s=globalFluid(v);
            if(fluidAt(s,v)!=0){if(i==0)under=true;if(y+12>v)return s;}
        }
        lowest=min(lowest,h);
    }
    if(excludesFluid(ci,p,x,y,z))return ivec2(DRY_LEVEL,base.y);
    int level=DRY_LEVEL;
    double t=under ? double(clamp(lowest+8-y,0,64))*0.015625lf : 1.0lf;
    double value=clamp(double(query1(x,y,z)),-1.0lf,1.0lf);
    if(value> -0.3lf+t*1.1lf)level=base.x;
    else if(value> -0.8lf+t*(0.4lf+0.8lf)){
        int sy=floorDiv(y,40);
        float spread=query2(x>>4,sy,z>>4)*10.0;
        level=min(lowest,sy*40+20+floorDiv(int(floor(spread)),3)*3);
    }
    if(level<=-10 && level!=DRY_LEVEL && base.y!=3 && abs(double(query3(x>>6,floorDiv(y,40),z>>6)))>0.3lf)base.y=3;
    return ivec2(level,base.y);
}
double pressure(ivec3 p,ivec2 a,ivec2 b,inout double barrier){
    if(fluidAt(a,p.y)+fluidAt(b,p.y)==5)return 2.0lf;
    int diff=abs(a.x-b.x);
    if(diff==0)return 0.0lf;
    double above=double(p.y)+0.5lf-0.5lf*double(a.x+b.x);
    double center=0.5lf*double(diff)-abs(above);
    double gradient;
    if(above>0.0lf)gradient=center/(center>0.0lf?1.5lf:2.5lf);
    else {center+=3.0lf;gradient=center/(center>0.0lf?3.0lf:10.0lf);}
    if(abs(gradient)>2.0lf)return 2.0lf*gradient;
    if(barrier==1000.0lf)barrier=double(query0(p.x,p.y,p.z));
    return 2.0lf*(barrier+gradient);
}
ivec2 status(int j){int s=cells[j].w;return ivec2(s>>2,s&3);}
int substance(int ci,ivec3 p,float density){
    if(density>0.0)return 1;
#ifdef LIVE
    if(pc.waterTable==0)return p.y<pc.sea ? pc.fluid : 0;
#endif
    if(p.y>heights[COUNT*256+ci])return fluidAt(globalFluid(p.y),p.y);
    if(p.y<LAVA_LEVEL)return 3;
    int base=ci*CELL_COUNT+9*(floorDiv(p.y+1,12)+6)+3*int((p.z&15)>=5)+int((p.x&15)>=5);
    ivec4 d=ivec4(INT_MAX),j=ivec4(0);
    for(int a=0;a<2;a++)for(int b=0;b<3;b++)for(int c=0;c<2;c++){
        int k=base+a+b*9+c*3;ivec3 v=cells[k].xyz-p;
        int dist=v.x*v.x+v.y*v.y+v.z*v.z;
        if(dist<=d.x){j=ivec4(k,j.xyz);d=ivec4(dist,d.xyz);}
        else if(dist<=d.y){j.yzw=ivec3(k,j.yz);d.yzw=ivec3(dist,d.yz);}
        else if(dist<=d.z){j.zw=ivec2(k,j.z);d.zw=ivec2(dist,d.z);}
        else if(dist<=d.w){j.w=k;d.w=dist;}
    }
    ivec2 a=status(j.x);int s=fluidAt(a,p.y);
    if(d.y-d.x>44)return s;
    ivec2 b=status(j.y);
    if(d.y-d.x>=25)return (s!=0 && a!=b)?s|128:s;
    if(s==2 && p.y==LAVA_LEVEL)return s|128;
    double barrier=1000.0lf;
    double ab=1.0lf-double(d.y-d.x)/25.0lf;
    if(double(density)+ab*pressure(p,a,b,barrier)>0.0lf)return 1;
    ivec2 c=status(j.z);
    if(d.z-d.x<25 && double(density)+ab*(1.0lf-double(d.z-d.x)/25.0lf)*pressure(p,a,c,barrier)>0.0lf)return 1;
    if(d.z-d.y<25 && double(density)+ab*(1.0lf-double(d.z-d.y)/25.0lf)*pressure(p,b,c,barrier)>0.0lf)return 1;
    bool update=a!=b || (d.z-d.y<=44 && b!=c) || (d.z-d.x<=44 && a!=c) || (d.w-d.x<=44 && a!=status(j.w));
    return s!=0 && update?s|128:s;
}
#if defined(LIVE) && defined(FILL)
bool payloadFits(int offset,int words,int end){
    return offset==0 || (offset>=5*COUNT && offset<=end-words);
}
#endif
void main(){
#ifdef LIVE
    if(!validBatch())return;
#endif
    int i=index();
#ifdef CELLS
    if(i>=COUNT*CELL_COUNT)return;
    int ci=i/CELL_COUNT,k=i%CELL_COUNT;
    ivec2 p=origin(ci),g=(p>>4)-1+ivec2(k%3,(k/3)%3);int gy=k/9-7;
    u64vec2 r=atPos(1,g.x,gy,g.y);
    int x=g.x*16+bounded(r,10u);int y=gy*12+bounded(r,9u);int z=g.y*16+bounded(r,10u);
    ivec2 s=computeFluid(ci,p,x,y,z);
    cells[i]=ivec4(x,y,z,(s.x<<2)|s.y);
#else
    if(i>=COUNT*B)return;
    int ci=i/B,yy=(i%B)>>8,x=i&15,z=(i>>4)&15,u=column(ci,x,z);
    ivec2 pos=origin(ci)+ivec2(x,z);
#ifdef LIVE
    int k=(x*16+z)*pc.height+yy;
    int p=int(debugValues[COUNT+ci]),mask=int(debugValues[2*COUNT+ci]);
    if(SCATTERED && (p!=0 || mask!=0)){
        int end=debugValues.length();
        if(!payloadFits(p,B,end) || !payloadFits(mask,B/32+(PACKED_INPUT?2:0),end)){
            if(k==0)atomicOr(debugValues[ci],1u);
            blocks[i]=uint8_t(0);
            carved[i]=uint8_t(0);
            return;
        }
    }
    int y=pc.minY+yy;
    float c[16],d[1];for(int j=0;j<pc.channels;j++)c[j]=interp(u,j,yy,x,z);
    float beard=p==0?0.0:uintBitsToFloat(debugValues[p+k]);
    blockDensity(pos.x,y,pos.y,c,beard,d);
    ivec3 block=ivec3(pos.x,y,pos.y);
    int state=substance(ci,block,d[0]);
    blocks[i]=uint8_t(state);
    int bit=k;
    if(PACKED_INPUT && mask!=0){
        int dy=y-int(debugValues[mask]),height=int(debugValues[mask+1]);
        bit=(x*16+z)*height+dy;
        mask=dy>=0 && dy<height ? mask+2 : 0;
    }
    bool cut=mask!=0 && ((debugValues[mask+(bit>>5)]>>(bit&31))&1u)!=0;
    carved[i]=uint8_t(cut ? 64|substance(ci,block,0.0) : 0);
#else
    float c[8],d[1];for(int j=0;j<5;j++)c[j]=interp(u,j,yy,x,z);
    blockDensity(pos.x,yy-64,pos.y,c,d);
    int state=substance(ci,ivec3(pos.x,yy-64,pos.y),d[0]);
    blocks[i]=uint8_t(state);
    if(pc.verify!=0){debugValues[i]=floatBitsToUint(d[0]);debugValues[COUNT*B+i]=uint(state&127);}
#endif
#endif
}
