#pragma once
#include "audio.h"
#include "policy.h"
#include <fstream>
#include <vector>

// This undocumented Windows interface has no SDK wrapper. Keep the vtable order.
struct __declspec(uuid("f8679f50-850a-41cf-9c72-430f290290c8")) PolicyConfig : IUnknown {
    virtual HRESULT STDMETHODCALLTYPE GetMixFormat() = 0;
    virtual HRESULT STDMETHODCALLTYPE GetDeviceFormat() = 0;
    virtual HRESULT STDMETHODCALLTYPE ResetDeviceFormat() = 0;
    virtual HRESULT STDMETHODCALLTYPE SetDeviceFormat() = 0;
    virtual HRESULT STDMETHODCALLTYPE GetProcessingPeriod() = 0;
    virtual HRESULT STDMETHODCALLTYPE SetProcessingPeriod() = 0;
    virtual HRESULT STDMETHODCALLTYPE GetShareMode() = 0;
    virtual HRESULT STDMETHODCALLTYPE SetShareMode() = 0;
    virtual HRESULT STDMETHODCALLTYPE GetPropertyValue() = 0;
    virtual HRESULT STDMETHODCALLTYPE SetPropertyValue() = 0;
    virtual HRESULT STDMETHODCALLTYPE SetDefaultEndpoint(LPCWSTR, ERole) = 0;
};

inline ComPtr<IMMDevice> currentOutput(IMMDeviceEnumerator* devices) {
    ComPtr<IMMDevice> current;
    devices->GetDefaultAudioEndpoint(eRender,eMultimedia,&current);
    return current;
}

struct Target {
    static constexpr CLSID client{0x870af99c,0x171d,0x4f9e,{0xaf,0x0d,0xe6,0x3d,0xf4,0x0c,0x2b,0xc9}};
    wstring address, id, name = L"AirPods Pro";
    bool connected = false, active = false, headset = false;

    void find(IMMDeviceEnumerator* devices, const wstring& dir) {
        connected = active = headset = false;
        id.clear();
        std::wifstream(dir + L"\\target") >> address;
        ComPtr<IMMDeviceCollection> list;
        if (FAILED(devices->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE|DEVICE_STATE_UNPLUGGED, &list))) return;
        UINT count = 0;
        list->GetCount(&count);
        for (UINT i=0; i<count; ++i) {
            ComPtr<IMMDevice> dev;
            if (FAILED(list->Item(i,&dev))) continue;
            const auto title = property(dev.Get(),PKEY_Device_FriendlyName);
            if (address.empty() && title.find(L"AirPods Pro")==wstring::npos) continue;
            auto adapter = adapterOf(devices,dev.Get());
            if (!adapter) continue;
            auto mac = addressOf(property(adapter.Get(),PKEY_Device_InstanceId));
            if (mac.empty() || (!address.empty() && mac!=address)) continue;
            if (address.empty()) {
                address = mac;
                std::wofstream(dir + L"\\target") << address;
            }
            name = property(dev.Get(), PKEY_DeviceInterface_FriendlyName);
            if (name.empty()) name = title;
            id = idOf(dev.Get());
            DWORD state = 0;
            dev->GetState(&state);
            connected = state == DEVICE_STATE_ACTIVE;
            headset = handsFree(devices,dev.Get()) != nullptr;
            if (connected) break;
        }
        update(devices);
    }
    void update(IMMDeviceEnumerator* devices) {
        active = connected && idOf(currentOutput(devices).Get()) == id;
    }

    wstring voiceInput(IMMDeviceEnumerator* devices) const {
        ComPtr<IMMDevice> stereo;
        wstring input;
        if (active && SUCCEEDED(devices->GetDevice(id.c_str(),&stereo)))
            handsFree(devices,stereo.Get(),&input);
        return input;
    }

    static HRESULT routeInput(IMMDeviceEnumerator* devices, const wstring& input) {
        ComPtr<PolicyConfig> policy;
        for (auto role : {eCommunications,eConsole,eMultimedia}) {
            ComPtr<IMMDevice> current;
            devices->GetDefaultAudioEndpoint(eCapture,role,&current);
            if (idOf(current.Get())==input) continue;
            if (!policy) {
                auto hr=CoCreateInstance(client,nullptr,CLSCTX_ALL,IID_PPV_ARGS(&policy));
                if (FAILED(hr)) return hr;
            }
            auto hr=policy->SetDefaultEndpoint(input.c_str(),role);
            if (FAILED(hr)) return hr;
        }
        return S_OK;
    }

    static HRESULT route(IMMDeviceEnumerator* devices, const wstring& id) {
        if (idOf(currentOutput(devices).Get()) == id) return S_OK;
        ComPtr<PolicyConfig> policy;
        auto hr = CoCreateInstance(client,nullptr,CLSCTX_ALL,IID_PPV_ARGS(&policy));
        if (FAILED(hr)) return hr;
        policy->SetDefaultEndpoint(id.c_str(),eConsole);
        return policy->SetDefaultEndpoint(id.c_str(),eMultimedia);
    }
};
