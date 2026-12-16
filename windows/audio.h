#pragma once
#include <windows.h>
#include <mmdeviceapi.h>
#include <devicetopology.h>
#include <functiondiscoverykeys_devpkey.h>
#include <ks.h>
#include <ksmedia.h>
#include <ksproxy.h>
#include <wrl/client.h>
#include <string>
#include <memory>
using Microsoft::WRL::ComPtr;
using std::wstring;

inline wstring idOf(IMMDevice* device) {
    LPWSTR raw = nullptr;
    if (!device || FAILED(device->GetId(&raw))) return {};
    wstring id(raw);
    CoTaskMemFree(raw);
    return id;
}

inline wstring property(IMMDevice* device, const PROPERTYKEY& key) {
    ComPtr<IPropertyStore> props;
    PROPVARIANT value{};
    wstring result;
    if (SUCCEEDED(device->OpenPropertyStore(STGM_READ, &props)) &&
        SUCCEEDED(props->GetValue(key, &value)) && value.vt == VT_LPWSTR)
        result = value.pwszVal;
    PropVariantClear(&value);
    return result;
}

// The audio endpoint connects to the Bluetooth adapter filter at connector 0.
inline ComPtr<IMMDevice> adapterOf(IMMDeviceEnumerator* devices, IMMDevice* endpoint) {
    ComPtr<IDeviceTopology> topology;
    ComPtr<IConnector> connector;
    ComPtr<IMMDevice> adapter;
    LPWSTR id = nullptr;
    if (SUCCEEDED(endpoint->Activate(__uuidof(IDeviceTopology), CLSCTX_ALL, nullptr, &topology)) &&
        SUCCEEDED(topology->GetConnector(0, &connector)) &&
        SUCCEEDED(connector->GetDeviceIdConnectedTo(&id))) {
        devices->GetDevice(id, &adapter);
        CoTaskMemFree(id);
    }
    return adapter;
}

inline HRESULT setLink(IMMDevice* adapter, bool connect) {
    if (!adapter) return E_POINTER;
    ComPtr<IKsControl> control;
    HRESULT hr = adapter->Activate(__uuidof(IKsControl), CLSCTX_ALL, nullptr, &control);
    if (FAILED(hr)) return hr;
    KSPROPERTY request{KSPROPSETID_BtAudio, static_cast<ULONG>(connect ? KSPROPERTY_ONESHOT_RECONNECT : KSPROPERTY_ONESHOT_DISCONNECT), KSPROPERTY_TYPE_GET};
    ULONG returned = 0;
    return control->KsProperty(&request, sizeof(request), nullptr, 0, &returned);
}

// Hands-free and stereo share one physical device container. Never infer the
// hands-free endpoint from a localized name, nor touch a different headset.
// Windows 11 can hide the voice render endpoint but leave its capture endpoint active.
inline GUID containerOf(IMMDevice* device) {
    ComPtr<IPropertyStore> props;
    PROPVARIANT value{};
    GUID result{};
    if (SUCCEEDED(device->OpenPropertyStore(STGM_READ,&props)) &&
        SUCCEEDED(props->GetValue(PKEY_Device_ContainerId,&value)) && value.vt==VT_CLSID)
        result=*value.puuid;
    PropVariantClear(&value);
    return result;
}
inline ComPtr<IMMDevice> handsFree(IMMDeviceEnumerator* devices,IMMDevice* stereo, wstring* input=nullptr) {
    auto container=containerOf(stereo);
    ComPtr<IMMDeviceCollection> list;
    if (container==GUID_NULL || FAILED(devices->EnumAudioEndpoints(input ? eCapture : eAll,DEVICE_STATE_ACTIVE,&list))) return {};
    UINT n=0;
    list->GetCount(&n);
    for (UINT i=0;i<n;i++) {
        ComPtr<IMMDevice> other;
        if (FAILED(list->Item(i,&other)) || idOf(other.Get())==idOf(stereo) ||
            containerOf(other.Get())!=container) continue;
        auto adapter=adapterOf(devices,other.Get());
        if (adapter && property(adapter.Get(),PKEY_Device_InstanceId).starts_with(L"BTHHFENUM")) {
            if (input) *input=idOf(other.Get());
            return adapter;
        }
    }
    return {};
}
