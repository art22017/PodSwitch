#include "ble.h"
#include <cstdio>
int wmain(int argc,wchar_t** argv) {
    winrt::init_apartment();
    if (argc!=3) return 1;
    HWND window=CreateWindow(L"STATIC",nullptr,0,0,0,0,0,HWND_MESSAGE,nullptr,nullptr,nullptr);
    radio::Link link;
    auto t=radio::now();
    if(!link.start(window,argv[1],argv[2]) || !link.send(radio::ping,t)) return 2;
    SetTimer(window,1,8000,nullptr);
    MSG m{};
    while(GetMessage(&m,nullptr,0,0)>0) {
        if(m.message==radio::received && m.wParam==radio::pong && m.lParam==t) {
            printf("signed BLE round trip: %lld ms\n",radio::now()-t);
            return 0;
        }
        if(m.message==WM_TIMER || m.message==radio::failed) {
            printf("no reply; publisher=%d watcher=%d\n",(int)link.publisher.Status(),(int)link.watcher.Status());
            return 3;
        }
        DispatchMessage(&m);
    }
    return 4;
}
