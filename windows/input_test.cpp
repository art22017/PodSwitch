#include "target.h"
#include <endpointvolume.h>
#include <cstdio>
int main(){
    CoInitializeEx(nullptr,COINIT_MULTITHREADED);
    ComPtr<IMMDeviceEnumerator> e;
    if(FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator),nullptr,CLSCTX_ALL,IID_PPV_ARGS(&e)))) return 1;
    for(auto flow:{eCapture,eRender}){
        ComPtr<IMMDeviceCollection> list;
        e->EnumAudioEndpoints(flow,DEVICE_STATEMASK_ALL,&list);
        UINT n=0; list->GetCount(&n);
        for(UINT i=0;i<n;i++){
            ComPtr<IMMDevice> dev;
            list->Item(i,&dev);
            DWORD state=0; dev->GetState(&state);
            if(state!=DEVICE_STATE_ACTIVE) continue;
            auto adapter=adapterOf(e.Get(),dev.Get());
            auto path=adapter?property(adapter.Get(),PKEY_Device_InstanceId):L"";
            printf("%s %ls state=%lu group=%x ",flow==eCapture?"INPUT":"OUTPUT",path.substr(0,path.find(L'\\')).c_str(),state,containerOf(dev.Get()).Data1);
            for(auto role:{eConsole,eMultimedia,eCommunications}){
                ComPtr<IMMDevice> current;
                e->GetDefaultAudioEndpoint(flow,role,&current);
                if(idOf(current.Get())==idOf(dev.Get())) printf("default%d ",role);
            }
            ComPtr<IAudioEndpointVolume> v;
            if(state==1 && SUCCEEDED(dev->Activate(__uuidof(IAudioEndpointVolume),CLSCTX_ALL,nullptr,&v))){
                BOOL mute=0;float level=0; v->GetMute(&mute);v->GetMasterVolumeLevelScalar(&level);
                printf("mute=%d level=%.2f",mute,level);
            }
            puts("");
        }
    }
}
