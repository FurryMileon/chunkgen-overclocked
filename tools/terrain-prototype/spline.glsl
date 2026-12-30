float evalLEVEL(int first,int n,int coord,vec4 cs) {
    float x=cs[coord];
    int lo=first, hi=first+n;
    while (lo<hi) {
        int mid=(lo+hi)>>1;
        if (x<knots[mid].loc) hi=mid;
        else lo=mid+1;
    }
    Knot a=knots[max(first,lo-1)];
    float va=a.child<0 ? a.value : evalCHILD(a.child,a.count,a.coord,cs);
    if (lo==first || lo==first+n) return a.der==0.0 ? va : va+a.der*(x-a.loc);
    Knot b=knots[lo];
    float vb=b.child<0 ? b.value : evalCHILD(b.child,b.count,b.coord,cs);
    float dx=b.loc-a.loc, dy=vb-va;
    float t=float(double(x-a.loc)/double(dx));
    return lp(t,va,vb)+t*(1.0-t)*lp(t,a.der*dx-dy,-b.der*dx+dy);
}
