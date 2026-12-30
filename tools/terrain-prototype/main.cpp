#include "compute.h"
#include "compare.h"
#include <iomanip>
#include <sstream>

struct Area {
    int64_t seed;
    int x,z,w,h;
    int dx=0,dz=0,nx,nz;
    std::string path;

    explicit Area(std::string spec) {
        path=spec.substr(0,spec.find('@'))+".bin";
        std::replace(spec.begin(),spec.end(),',',' ');
        std::istringstream in(spec);
        if(!(in>>seed>>x>>z>>w>>h) || w<1 || h<1 || w>4096 || h>4096)throw std::invalid_argument(spec);
        nx=w;nz=h;
        if(in.peek()=='@') {
            in.get();
            if(!(in>>dx>>dz>>nx>>nz) || dx<0 || dz<0 || nx<1 || nz<1 || dx>w-nx || dz>h-nz)
                throw std::invalid_argument(spec);
        }
        if(!in.eof())throw std::invalid_argument(spec);
    }
};

bool verify(Compute& gpu,const Area& a) {
    std::ifstream file(a.path,std::ios::binary|std::ios::ate);
    constexpr size_t stride=Comparison::Stride;
    if(!file || file.tellg()!=std::streamoff(stride*a.w*a.h))throw std::runtime_error("missing or wrong size: "+a.path);
    auto row=std::make_unique_for_overwrite<uint8_t[]>(stride*gpu.width);
    Comparison stats;
    for(int z=a.dz;z<a.dz+a.nz;z+=gpu.height)for(int x=a.dx;x<a.dx+a.nx;x+=gpu.width){
        int w=std::min(gpu.width,a.dx+a.nx-x),h=std::min(gpu.height,a.dz+a.nz-z);
        gpu.run(a.x+x,a.z+z,w,h);
        auto result=static_cast<const uint32_t*>(gpu.download.mapped);
        auto density=result+w*h*Words, aquifer=density+w*h*Blocks;
        for(int j=0;j<h;j++){
            file.seekg(stride*((z+j)*a.w+x));
            if(!file.read(reinterpret_cast<char*>(row.get()),stride*w))throw std::runtime_error("read failed: "+a.path);
            for(int k=0;k<w;k++){
                int i=j*w+k;
                stats.add(result+i*Words,density+i*Blocks,aquifer+i*Blocks,row.get()+k*stride,a.x+x+k,a.z+z+j);
            }
        }
    }
    return stats.report();
}

void bench(Compute& gpu,const Area& a,int trials) {
    std::cout<<"chunks,trial";
    for(auto stage:stages)std::cout<<','<<stage<<"_us";
    std::cout<<",download_us,wall_us,chunks_s\n"<<std::fixed<<std::setprecision(3);
    for(auto [w,h]:{std::pair{1,1},{4,4},{16,16},{64,32}}){
        if(w>a.nx || h>a.nz)continue;
        auto run=[&](bool isolate){
            std::array<double,N+2> times{};
            const auto start=std::chrono::steady_clock::now();
            for(int z=0;z<h;z+=gpu.height)for(int x=0;x<w;x+=gpu.width){
                auto tile=gpu.run(a.x+a.dx+x,a.z+a.dz+z,std::min(w-x,gpu.width),std::min(h-z,gpu.height),isolate);
                for(int j=0;j<=N;j++)times[j]+=tile[j];
            }
            times.back()=std::chrono::duration<double,std::micro>(std::chrono::steady_clock::now()-start).count();
            return times;
        };
        run(false);
        for(int i=1;i<=trials;i++){
            auto times=run(true);
            times.back()=run(false).back();
            std::cout<<w*h<<','<<i;
            for(double us:times)std::cout<<','<<us;
            std::cout<<','<<1e6*w*h/times.back()<<std::endl;
        }
    }
}

int main(int argc,char** argv) try {
    const bool check=argc>=4 && std::string_view(argv[2])=="check";
    if(argc<4 || (!check && (std::string_view(argv[2])!="bench" || argc>5)))
        throw std::invalid_argument("terrain VENDOR check SEED,X,Z,W,H[@DX,DZ,NX,NZ] ... | terrain VENDOR bench SEED,X,Z,W,H [TRIALS]");
    const int trials=!check && argc==5 ? std::stoi(argv[4]) : 5;
    if(trials<1)throw std::invalid_argument("positive trial count required");
    const auto ir=mcc::load_ir("ir.json");
    const auto model=mcc::load_terrain_model("terrain.json");
    Area first(argv[3]);
    int vendor=std::stoi(argv[1],nullptr,0);
    bool tiled=std::getenv("TERRAIN_TILE_16")!=nullptr;
    Compute gpu(vendor,check?8:std::min(first.nx,tiled?16:64),check?4:std::min(first.nz,tiled?16:32),check);
    bool pass=true;
    for(int i=3;i<(check?argc:4);i++){
        Area a(argv[i]);
        std::cout<<"region="<<argv[i]<<std::endl;
        gpu.seed(mcc::TerrainSeed(ir,model,a.seed));
        if(check)pass&=verify(gpu,a);
        else bench(gpu,a,trials);
    }
    return pass?0:1;
} catch(const std::exception& e) {
    std::cerr<<e.what()<<'\n';
    return 2;
}
