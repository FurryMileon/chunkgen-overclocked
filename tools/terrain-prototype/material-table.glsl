// First-match program emitted by SurfaceBackend. The false edge skips the nested
// rules; a successful test or an ore miss falls through to the next instruction.
layout(scalar,binding=15) readonly buffer MaterialProgram { int program[]; };
#define material tableMaterial
int tableMaterial(int ci,int x,int y,int z,int biome,int gx,int gz,int above,int below,int water,int depth,double secondary,int preliminary){
    int cursor=0;
    while(cursor<program.length()){
        int code=program[cursor],op=abs(code),arg=cursor+2;
        int a=program[arg],b=program[arg+1],c=program[arg+2];
        bool test;
        switch(op){
        case 1: return a;
        case 2: return band(x,y,z);
        case 3: {
            int state=ore(a,x,y,z,ci,b,c,program[arg+3],intBitsToFloat(program[arg+4]));
            if(state!=-1)return state;
            test=true;
            break;
        }
        case 4: test=y>=preliminary;break;
        case 5: test=depth<=0;break;
        case 6: test=gx<=-4 || gz>=4;break;
        case 7: {
            int limit=1+a+(b!=0?depth:0);
            if(c!=0){
                double scaled=((secondary+1.0lf)*0.5lf)*double(c);
                limit+=isnan(scaled)?0:int(clamp(scaled,-2147483648.0lf,2147483647.0lf));
            }
            test=(program[arg+3]!=0?below:above)<=limit;
            break;
        }
        case 8: test=water==INT_MIN || y+(c!=0?above:0)>=water+a+b*depth;break;
        case 9: test=y+(c!=0?above:0)>=a+b*depth;break;
        case 10: test=(uint(program[arg+(biome>>5)])&(1u<<(biome&31)))!=0u;break;
        case 11: {
            double lo=packDouble2x32(uvec2(c,program[arg+3]));
            double hi=packDouble2x32(uvec2(program[arg+4],program[arg+5]));
            test=threshold(a,x,b!=0?y:0,z,lo,hi);
            break;
        }
        case 12: test=vertical(a,x,y,z,b,c);break;
        default: return -2;
        }
        cursor=(test==(code>0)) ? cursor+10 : program[cursor+1];
    }
    return -1;
}
