#pragma once
#include "audio.h"
#include <endpointvolume.h>
#include <wrl/implements.h>
#include <atomic>
#include <vector>

constexpr UINT SpeakerChanged=WM_APP+11;

inline bool builtInSpeaker(IMMDeviceEnumerator* devices, IMMDevice* device) {
    ComPtr<IPropertyStore> properties;
    constexpr PROPERTYKEY formFactor{{0x1da5d803,0xd492,0x4edd,{0x8c,0x23,0xe0,0xc0,0xff,0xee,0x7f,0x0e}},0};
    PROPVARIANT v{};
    if (FAILED(device->OpenPropertyStore(STGM_READ,&properties)) ||
        FAILED(properties->GetValue(formFactor,&v))) return false;
    bool speaker=v.vt==VT_UI4 && v.ulVal==Speakers;
    PropVariantClear(&v);
    auto adapter=adapterOf(devices,device);
    if (!adapter || !speaker) return false;
    auto path=property(adapter.Get(),PKEY_Device_InstanceId);
    return path.starts_with(L"INTELAUDIO\\") || path.starts_with(L"HDAUDIO\\");
}

struct MuteEvent final : Microsoft::WRL::RuntimeClass<
    Microsoft::WRL::RuntimeClassFlags<Microsoft::WRL::ClassicCom>,IAudioEndpointVolumeCallback> {
    std::atomic<HWND> window{};
    STDMETHOD(OnNotify)(PAUDIO_VOLUME_NOTIFICATION_DATA data) override {
        if (!data->bMuted) if (auto hwnd=window.load()) PostMessage(hwnd,SpeakerChanged,0,0);
        return S_OK;
    }
};

class SpeakerGuard {
    static constexpr LPCWSTR Key=L"Software\\PodSwitch\\MutedByPodSwitch";
    struct Output { wstring id; ComPtr<IAudioEndpointVolume> volume; };
    std::vector<Output> outputs;
    ComPtr<MuteEvent> callback=Microsoft::WRL::Make<MuteEvent>();

    void detach() {
        callback->window=nullptr;
        for (auto& o: outputs) o.volume->UnregisterControlChangeNotify(callback.Get());
        outputs.clear();
    }

public:
    ~SpeakerGuard() { detach(); }
    bool muted() const {
        if (outputs.empty()) return false;
        for (auto& o: outputs) {
            BOOL mute=FALSE;
            if (FAILED(o.volume->GetMute(&mute)) || !mute) return false;
        }
        return true;
    }
    // Record the original mute state once per protected endpoint. This also survives a crash.
    bool enforce(bool protect) {
        for (auto& o: outputs) {
            BOOL mute=FALSE;
            if (FAILED(o.volume->GetMute(&mute))) continue;
            auto name=o.id.c_str();
            DWORD owned=0,n=sizeof(owned);
            const bool saved=RegGetValue(HKEY_CURRENT_USER,Key,name,RRF_RT_REG_DWORD,
                nullptr,&owned,&n)==ERROR_SUCCESS;
            if (protect) {
                if (!saved) {
                    owned=mute ? 0 : 1;
                    RegSetKeyValue(HKEY_CURRENT_USER,Key,name,REG_DWORD,&owned,sizeof(owned));
                }
                if (!mute) o.volume->SetMute(TRUE,nullptr);
            } else if (saved && (!owned || !mute || SUCCEEDED(o.volume->SetMute(FALSE,nullptr)))) {
                RegDeleteKeyValue(HKEY_CURRENT_USER,Key,name);
            }
        }
        return !protect || muted();
    }
    bool attach(IMMDeviceEnumerator* devices, HWND hwnd, bool protect) {
        detach();
        ComPtr<IMMDeviceCollection> list;
        if (FAILED(devices->EnumAudioEndpoints(eRender,DEVICE_STATE_ACTIVE,&list))) return false;
        UINT count=0;
        list->GetCount(&count);
        callback->window=hwnd;
        for (UINT i=0;i<count;i++) {
            ComPtr<IMMDevice> dev;
            ComPtr<IAudioEndpointVolume> volume;
            if (FAILED(list->Item(i,&dev)) || !builtInSpeaker(devices,dev.Get()) ||
                FAILED(dev->Activate(__uuidof(IAudioEndpointVolume),CLSCTX_ALL,nullptr,&volume))) continue;
            outputs.push_back({idOf(dev.Get()),volume});
            if (protect) volume->RegisterControlChangeNotify(callback.Get());
        }
        if (!hwnd) return muted(); // read-only diagnostic
        return enforce(protect);
    }
    void stop() { callback->window=nullptr; enforce(false); detach(); }
};
