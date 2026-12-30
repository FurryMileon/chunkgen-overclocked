int endIslandHash(int i){return int(simplex[4*256+(i&255)]);}

double endIslandCorner(ivec2 cell,dvec2 v){
    double t=0.5lf-v.x*v.x-v.y*v.y;
    if(t<0.0lf)return 0.0lf;
    t*=t;
    dvec2 g=dvec2(grad(endIslandHash(cell.x+endIslandHash(cell.y))%12).xy);
    return t*t*(g.x*v.x+g.y*v.y);
}

float endIslandSimplex(ivec2 pos){
    const double f=0.3660254037844386lf,g=0.21132486540518713lf;
    dvec2 p=dvec2(pos);
    ivec2 cell=ivec2(floor(p+(p.x+p.y)*f));
    dvec2 v=p-(dvec2(cell)-double(cell.x+cell.y)*g);
    ivec2 second=v.x>v.y?ivec2(1,0):ivec2(0,1);
    double a=endIslandCorner(cell,v);
    double b=endIslandCorner(cell+second,v-dvec2(second)+g);
    double c=endIslandCorner(cell+1,v-1.0lf+2.0lf*g);
    return float(70.0lf*((a+b)+c));
}

float endIsland(int x,int z){
    ivec2 halfPos=ivec2(x,z)/8,chunkPos=halfPos/2;
    ivec2 rem=halfPos-chunkPos*2;
    float height=-100.0;
    for(int dx=-12;dx<=12;dx++){
        int cx=chunkPos.x+dx;
        int64_t xx=int64_t(cx)*int64_t(cx);
        for(int dz=-12;dz<=12;dz++){
            int cz=chunkPos.y+dz;
            if(xx+int64_t(cz)*int64_t(cz)<=4096l || endIslandSimplex(ivec2(cx,cz))>=-0.9)continue;
            // The rounded float sum is integral, even when it exceeds 32 bits.
            float weight=abs(float(cx))*3439.0+abs(float(cz))*147.0;
            float scale=float(uint64_t(weight)%13ul)+9.0;
            ivec2 d=rem-ivec2(dx,dz)*2;
            float candidate=100.0-densitySqrt(float(d.x*d.x+d.y*d.y))*scale;
            height=max(height,clamp(candidate,-100.0,80.0));
        }
    }
    return (height-8.0)*0.0078125;
}
