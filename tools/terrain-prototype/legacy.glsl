const uint64_t LEGACY_MULTIPLIER=0x5deece66dul,LEGACY_MASK=0xfffffffffffful;
uint64_t legacyAt(int id,int x,int y,int z){
    uint64_t s=uint64_t(int64_t(int(uint(x)*3129871u)))^(uint64_t(int64_t(z))*116129781ul)^uint64_t(int64_t(y));
    s=s*s*42317861ul+s*11ul;
    return (uint64_t(int64_t(s)>>16)^randoms[id][0]^LEGACY_MULTIPLIER)&LEGACY_MASK;
}
uint legacyNext(inout uint64_t state,int bits){
    state=(state*LEGACY_MULTIPLIER+11ul)&LEGACY_MASK;
    return uint(state>>(48-bits));
}
float legacyFloat(int id,int x,int y,int z){
    uint64_t state=legacyAt(id,x,y,z);
    return float(legacyNext(state,24))*(1.0/16777216.0);
}
double legacyDouble(int id,int x,int y,int z){
    uint64_t state=legacyAt(id,x,y,z);
    uint hi=legacyNext(state,26);
    uint lo=legacyNext(state,27);
    return double((uint64_t(hi)<<27)|uint64_t(lo))*(1.0lf/9007199254740992.0lf);
}
