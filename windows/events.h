#pragma once
#include "audio.h"
#include <audiopolicy.h>
#include <wrl/implements.h>
#include <vector>
#include <atomic>

constexpr UINT AudioChanged = WM_APP+1, SessionsChanged = WM_APP+2, OutputChanged = WM_APP+3,
               DeviceChanged = WM_APP+4, Tray = WM_APP+5, AttemptDone = WM_APP+6;

// WASAPI callbacks run on COM threads. Never enumerate or unregister from inside a callback.
class Events final : public Microsoft::WRL::RuntimeClass<
    Microsoft::WRL::RuntimeClassFlags<Microsoft::WRL::ClassicCom>,
    IMMNotificationClient, IAudioSessionNotification, IAudioSessionEvents> {
public:
    std::atomic<HWND> window{};
    HRESULT send(UINT msg) {
        if (auto hwnd = window.load()) PostMessage(hwnd, msg, 0, 0);
        return S_OK;
    }
    STDMETHOD(OnDefaultDeviceChanged)(EDataFlow flow, ERole role, LPCWSTR) override {
        return ((flow == eRender && role == eMultimedia) || (flow == eCapture && role == eCommunications))
            ? send(OutputChanged) : S_OK;
    }
    STDMETHOD(OnDeviceStateChanged)(LPCWSTR, DWORD) override { return send(DeviceChanged); }
    STDMETHOD(OnDeviceAdded)(LPCWSTR) override { return send(DeviceChanged); }
    STDMETHOD(OnDeviceRemoved)(LPCWSTR) override { return send(DeviceChanged); }
    STDMETHOD(OnPropertyValueChanged)(LPCWSTR, const PROPERTYKEY) override { return S_OK; }
    STDMETHOD(OnSessionCreated)(IAudioSessionControl*) override { return send(SessionsChanged); }
    STDMETHOD(OnStateChanged)(AudioSessionState s) override {
        return send(s == AudioSessionStateExpired ? SessionsChanged : AudioChanged);
    }
    STDMETHOD(OnSessionDisconnected)(AudioSessionDisconnectReason) override { return send(SessionsChanged); }
    STDMETHOD(OnSimpleVolumeChanged)(float, BOOL, LPCGUID) override { return send(AudioChanged); }
    STDMETHOD(OnDisplayNameChanged)(LPCWSTR, LPCGUID) override { return S_OK; }
    STDMETHOD(OnIconPathChanged)(LPCWSTR, LPCGUID) override { return S_OK; }
    STDMETHOD(OnChannelVolumeChanged)(DWORD, float*, DWORD, LPCGUID) override { return S_OK; }
    STDMETHOD(OnGroupingParamChanged)(LPCGUID, LPCGUID) override { return S_OK; }
};

struct Monitor {
    ComPtr<Events> events = Microsoft::WRL::Make<Events>();
    ComPtr<IAudioSessionManager2> manager;
    std::vector<ComPtr<IAudioSessionControl>> sessions;
    wstring output;

    void clear() {
        for (auto& session : sessions) session->UnregisterAudioSessionNotification(events.Get());
        sessions.clear();
    }
    void detach() {
        if (manager) manager->UnregisterSessionNotification(events.Get());
        manager.Reset();
        clear();
        output.clear();
    }
    void refresh() {
        if (!manager) return;
        ComPtr<IAudioSessionEnumerator> list;
        int count = 0;
        if (FAILED(manager->GetSessionEnumerator(&list)) || FAILED(list->GetCount(&count))) return;
        clear();
        for (int i=0; i<count; ++i) {
            ComPtr<IAudioSessionControl> session;
            ComPtr<IAudioSessionControl2> info;
            if (FAILED(list->GetSession(i, &session)) || FAILED(session.As(&info)) ||
                info->IsSystemSoundsSession() == S_OK) continue;
            AudioSessionState state{};
            if (FAILED(session->GetState(&state)) || state == AudioSessionStateExpired) continue;
            if (SUCCEEDED(session->RegisterAudioSessionNotification(events.Get()))) sessions.push_back(session);
        }
    }
    void attach(IMMDevice* device) {
        const auto id = idOf(device);
        if (manager && id == output) return;
        detach();
        if (!device || FAILED(device->Activate(__uuidof(IAudioSessionManager2), CLSCTX_ALL, nullptr, &manager))) return;
        output = id;
        manager->RegisterSessionNotification(events.Get());
        refresh();
    }
    bool active(bool capture=false) const {
        for (const auto& session : sessions) {
            AudioSessionState state{};
            if (FAILED(session->GetState(&state)) || state != AudioSessionStateActive) continue;
            if (capture) return true;
            ComPtr<ISimpleAudioVolume> volume;
            BOOL muted = FALSE;
            float level = 1;
            if (SUCCEEDED(session.As(&volume))) {
                volume->GetMute(&muted);
                volume->GetMasterVolume(&level);
            }
            if (!muted && level > 0) return true;
        }
        return false;
    }
};
