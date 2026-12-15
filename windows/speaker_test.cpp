#include "speakers.h"
#include <cstdio>
int main() {
    CoInitializeEx(nullptr,COINIT_MULTITHREADED);
    ComPtr<IMMDeviceEnumerator> devices;
    if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator),nullptr,CLSCTX_ALL,IID_PPV_ARGS(&devices)))) return 1;
    SpeakerGuard speakers;
    bool ok=speakers.attach(devices.Get(),nullptr,false);
    std::puts(ok ? "Internal speaker mute verified" : "No muted internal speaker detected");
    return ok ? 0 : 2;
}
