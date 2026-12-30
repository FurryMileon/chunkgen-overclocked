#pragma once
#include <vulkan/vulkan.h>
#include <chrono>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include "seed.h"

constexpr int Blocks=98304,Quarts=1536,Words=54016;
constexpr const char* stages[]={"biome_columns","search","chain","zoom","axes","columns","corners","grid","skip","cells","fill","heights","material","pack"};
constexpr int N=std::size(stages),Bindings=14;
struct Region {int x,z,w,h,verify;};
#define VK(call) do{VkResult v_=(call);if(v_!=VK_SUCCESS)throw std::runtime_error(std::string(#call)+": "+std::to_string(v_));}while(0)
struct Compute {
    VkInstance instance{};
    VkPhysicalDevice physical{};
    VkDevice device{};
    VkQueue queue{};
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkFence fence{};
    VkQueryPool queries{};
    VkDescriptorPool descriptors{};
    VkDescriptorSetLayout setLayout{};
    VkDescriptorSet set{};
    VkPipelineLayout layout{};
    VkPipeline pipelines[N]{};
    VkPhysicalDeviceMemoryProperties memory{};
    struct Buffer {VkBuffer buf{}; VkDeviceMemory mem{}; VkDeviceSize size{}; void* mapped{};};
    Buffer buffers[Bindings],upload,download;
    int siteCount=0;
    double period=0;
    uint64_t timestampMask=0;
    int width,height;
    bool check;
    uint64_t total=0;
    Compute(int vendor,int w,int h,bool check):width(w),height(h),check(check){
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};app.apiVersion=VK_API_VERSION_1_2;
        VkInstanceCreateInfo ii{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};ii.pApplicationInfo=&app;
        VK(vkCreateInstance(&ii,nullptr,&instance));
        uint32_t count=0;VK(vkEnumeratePhysicalDevices(instance,&count,nullptr));
        std::vector<VkPhysicalDevice> gpus(count);VK(vkEnumeratePhysicalDevices(instance,&count,gpus.data()));
        for(auto gpu:gpus){
            VkPhysicalDeviceProperties props;vkGetPhysicalDeviceProperties(gpu,&props);
            if(props.vendorID!=uint32_t(vendor))continue;
            physical=gpu; period=props.limits.timestampPeriod;
            std::cout<<"device="<<props.deviceName<<std::endl;break;
        }
        if(!physical)throw std::runtime_error("requested vendor not found");
        vkGetPhysicalDeviceMemoryProperties(physical,&memory);
        vkGetPhysicalDeviceQueueFamilyProperties(physical,&count,nullptr);
        std::vector<VkQueueFamilyProperties> props(count);vkGetPhysicalDeviceQueueFamilyProperties(physical,&count,props.data());
        uint32_t family=0;while(family<count && (!(props[family].queueFlags&VK_QUEUE_COMPUTE_BIT)||!props[family].timestampValidBits))family++;
        if(family==count)throw std::runtime_error("no compute queue with timestamps");
        timestampMask=UINT64_MAX>>(64-props[family].timestampValidBits);
        float priority=0.2f;
        VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};qi.queueFamilyIndex=family;qi.queueCount=1;qi.pQueuePriorities=&priority;
        VkPhysicalDeviceVulkan12Features v12{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES};
        v12.scalarBlockLayout=v12.storageBuffer8BitAccess=v12.shaderInt8=VK_TRUE;
        VkPhysicalDeviceFeatures features{};features.shaderInt64=features.shaderFloat64=VK_TRUE;
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,&v12};di.pEnabledFeatures=&features;di.queueCreateInfoCount=1;di.pQueueCreateInfos=&qi;
        VK(vkCreateDevice(physical,&di,nullptr,&device));vkGetDeviceQueue(device,family,0,&queue);
        VkCommandPoolCreateInfo cp{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};cp.queueFamilyIndex=family;cp.flags=VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        VK(vkCreateCommandPool(device,&cp,nullptr,&pool));
        VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};ca.commandPool=pool;ca.commandBufferCount=1;
        VK(vkAllocateCommandBuffers(device,&ca,&cmd));
        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};VK(vkCreateFence(device,&fi,nullptr,&fence));
        VkQueryPoolCreateInfo qp{VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};qp.queryType=VK_QUERY_TYPE_TIMESTAMP;qp.queryCount=2;
        VK(vkCreateQueryPool(device,&qp,nullptr,&queries));
        VkDescriptorSetLayoutBinding bindings[Bindings]{};
        for(uint32_t i=0;i<Bindings;i++)bindings[i]={i,VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,1,VK_SHADER_STAGE_COMPUTE_BIT,nullptr};
        VkDescriptorSetLayoutCreateInfo sl{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};sl.bindingCount=Bindings;sl.pBindings=bindings;
        VK(vkCreateDescriptorSetLayout(device,&sl,nullptr,&setLayout));
        VkDescriptorPoolSize size{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,Bindings};
        VkDescriptorPoolCreateInfo dpi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};dpi.maxSets=1;dpi.poolSizeCount=1;dpi.pPoolSizes=&size;
        VK(vkCreateDescriptorPool(device,&dpi,nullptr,&descriptors));
        VkDescriptorSetAllocateInfo da{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};da.descriptorPool=descriptors;da.descriptorSetCount=1;da.pSetLayouts=&setLayout;
        VK(vkAllocateDescriptorSets(device,&da,&set));
        VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof(Region)};
        VkPipelineLayoutCreateInfo pl{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};pl.setLayoutCount=1;pl.pSetLayouts=&setLayout;pl.pushConstantRangeCount=1;pl.pPushConstantRanges=&range;
        VK(vkCreatePipelineLayout(device,&pl,nullptr,&layout));
        for(int i=0;i<N;i++){
            std::ifstream f(std::string(stages[i])+".spv",std::ios::binary|std::ios::ate);
            if(!f)throw std::runtime_error(std::string("missing shader ")+stages[i]);
            std::vector<uint32_t> code(f.tellg()/4);f.seekg(0);f.read((char*)code.data(),code.size()*4);
            VkShaderModuleCreateInfo sm{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};sm.codeSize=code.size()*4;sm.pCode=code.data();
            VkShaderModule module;VK(vkCreateShaderModule(device,&sm,nullptr,&module));
            VkComputePipelineCreateInfo ci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};ci.layout=layout;
            ci.stage={VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_COMPUTE_BIT,module,"main",nullptr};
            VK(vkCreateComputePipelines(device,VK_NULL_HANDLE,1,&ci,nullptr,pipelines+i));vkDestroyShaderModule(device,module,nullptr);
        }
        size_t n=w*h,nb=(w+2)*(h+2),cols=(w*4+1)*(h*4+1);
        size_t sizes[Bindings]={sizeof(Seed),cols*16,(size_t)(w*4+h*4+2)*512*12,cols*49*8*4,(size_t)(w*4+23)*(h*4+15)*8,
            nb*Quarts*40,nb*Quarts,n*315*16,n*Blocks,n*Blocks,n*257*4,n*Words*4,check?n*Blocks*8:4,nb*16*6*4};
        for(int i=0;i<Bindings;i++){
            alloc(buffers[i],sizes[i],false);total+=buffers[i].size;
            VkDescriptorBufferInfo info{buffers[i].buf,0,buffers[i].size};
            VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};write.dstSet=set;write.dstBinding=i;write.descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;write.descriptorCount=1;write.pBufferInfo=&info;
            vkUpdateDescriptorSets(device,1,&write,0,nullptr);
        }
        alloc(upload,sizeof(Seed),true);alloc(download,sizes[11]+sizes[12],true);
        std::cout<<"capacity="<<w<<'x'<<h<<" device_bytes="<<total<<" staging_bytes="<<upload.size+download.size<<std::endl;
    }
    void alloc(Buffer& b,VkDeviceSize size,bool host){
        VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};bi.size=b.size=size;bi.usage=VK_BUFFER_USAGE_TRANSFER_SRC_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT|VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
        VK(vkCreateBuffer(device,&bi,nullptr,&b.buf));VkMemoryRequirements req;vkGetBufferMemoryRequirements(device,b.buf,&req);
        VkMemoryPropertyFlags want=host?VK_MEMORY_PROPERTY_HOST_COHERENT_BIT|VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT:VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
        uint32_t i=0;
        for(;i<memory.memoryTypeCount;i++)if((req.memoryTypeBits&(1u<<i)) && (memory.memoryTypes[i].propertyFlags&want)==want && (!host || (memory.memoryTypes[i].propertyFlags&VK_MEMORY_PROPERTY_HOST_CACHED_BIT)))break;
        if(i==memory.memoryTypeCount)throw std::runtime_error("no memory type");
        VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,nullptr,req.size,i};VK(vkAllocateMemory(device,&ai,nullptr,&b.mem));
        VK(vkBindBufferMemory(device,b.buf,b.mem,0));if(host)VK(vkMapMemory(device,b.mem,0,size,0,&b.mapped));
    }
    void begin(){
        VK(vkResetCommandBuffer(cmd,0));VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};bi.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;VK(vkBeginCommandBuffer(cmd,&bi));
    }
    void submit(){
        VK(vkEndCommandBuffer(cmd));VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};si.commandBufferCount=1;si.pCommandBuffers=&cmd;
        VK(vkResetFences(device,1,&fence));VK(vkQueueSubmit(queue,1,&si,fence));VK(vkWaitForFences(device,1,&fence,VK_TRUE,30000000000ull));
    }
    void barrier(){
        VkMemoryBarrier b{VK_STRUCTURE_TYPE_MEMORY_BARRIER};b.srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT|VK_ACCESS_TRANSFER_WRITE_BIT;
        b.dstAccessMask=VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT|VK_ACCESS_TRANSFER_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,0,1,&b,0,nullptr,0,nullptr);
    }
    void seed(const mcc::TerrainSeed& data){
        auto* s=static_cast<Seed*>(upload.mapped);initialize(*s,data);siteCount=s->siteCount;
        begin();VkBufferCopy copy{0,0,sizeof(Seed)};vkCmdCopyBuffer(cmd,upload.buf,buffers[0].buf,1,&copy);barrier();submit();
    }
    std::array<double,N+2> run(int x,int z,int w,int h,bool isolate=false){
        assert(w<=width && h<=height);
        int n=w*h,nb=(w+2)*(h+2),nc=(w*4+1)*(h*4+1);
        int counts[N]={nb*16,nb*16*12,nb,n*Blocks,(w*4+h*4+2)*siteCount,nc,nc*49,(w*4+23)*(h*4+15),n,n*315,n*Blocks,n*256,n*256,n*24*128};
        Region r{x,z,w,h,check};begin();
        if(isolate)vkCmdResetQueryPool(cmd,queries,0,2);
        auto bind=[&]{
            vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,1,&set,0,nullptr);
            vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof r,&r);
        };
        std::array<double,N+2> out{};
        auto read=[&](int i){
            uint64_t t[2];
            VK(vkGetQueryPoolResults(device,queries,0,2,sizeof t,t,8,VK_QUERY_RESULT_64_BIT));
            out[i]=double((t[1]-t[0])&timestampMask)*period*0.001;
        };
        bind();
        if(isolate)vkCmdWriteTimestamp(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,queries,0);
        for(int i=0;i<N;i++){
            vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipelines[i]);int groups=(counts[i]+127)/128;
            vkCmdDispatch(cmd,std::min(groups,65535),(groups+65534)/65535,1);barrier();
            if(isolate){
                vkCmdWriteTimestamp(cmd,VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,queries,1);
                submit();read(i);begin();vkCmdResetQueryPool(cmd,queries,0,2);bind();
                vkCmdWriteTimestamp(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,queries,0);
            }
        }
        VkBufferCopy copy{0,0,size_t(n)*Words*4};vkCmdCopyBuffer(cmd,buffers[11].buf,download.buf,1,&copy);
        if(check){copy.dstOffset=copy.size;copy.size=size_t(n)*Blocks*8;vkCmdCopyBuffer(cmd,buffers[12].buf,download.buf,1,&copy);}
        else if(isolate)vkCmdWriteTimestamp(cmd,VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,queries,1);
        submit();
        if(isolate)read(N);
        return out;
    }
    ~Compute(){
        auto free=[&](Buffer b){if(b.mapped)vkUnmapMemory(device,b.mem);vkDestroyBuffer(device,b.buf,nullptr);vkFreeMemory(device,b.mem,nullptr);};
        for(auto b:buffers)free(b);
        free(upload);free(download);
        for(auto p:pipelines)vkDestroyPipeline(device,p,nullptr);
        vkDestroyPipelineLayout(device,layout,nullptr);vkDestroyDescriptorPool(device,descriptors,nullptr);vkDestroyDescriptorSetLayout(device,setLayout,nullptr);
        vkDestroyQueryPool(device,queries,nullptr);vkDestroyFence(device,fence,nullptr);vkDestroyCommandPool(device,pool,nullptr);vkDestroyDevice(device,nullptr);vkDestroyInstance(instance,nullptr);
    }
};
