#include "ble.h"
#include "target.h"
#include "events.h"
#include "panel.h"
#include <shellapi.h>
#include <thread>
#include <wtsapi32.h>
#include <winrt/Windows.Media.Control.h>
#include "speakers.h"

namespace {
constexpr wchar_t ClassName[]=L"PodSwitch.A2DP";
constexpr wchar_t Settings[]=L"Software\\PodSwitch";
constexpr wchar_t Run[]=L"Software\\Microsoft\\Windows\\CurrentVersion\\Run";
enum Timer { StopAudio=1, Refresh, WaitPeer, StopRadio, Verify, Release, CheckProfiles, Resume, CallEnd, Unlock };
const UINT taskbar=RegisterWindowMessage(L"TaskbarCreated");

DWORD read(LPCWSTR key, DWORD fallback) {
    DWORD v=0,n=sizeof(v);
    return RegGetValue(HKEY_CURRENT_USER,Settings,key,RRF_RT_REG_DWORD,nullptr,&v,&n)==ERROR_SUCCESS?v:fallback;
}
void save(LPCWSTR key,DWORD v) {
    RegSetKeyValue(HKEY_CURRENT_USER,Settings,key,REG_DWORD,&v,sizeof(v));
}
bool autostart(bool on) {
    if (!on) {
        auto result=RegDeleteKeyValue(HKEY_CURRENT_USER,Run,L"PodSwitch");
        return result==ERROR_SUCCESS || result==ERROR_FILE_NOT_FOUND;
    }
    wchar_t path[32768]{};
    GetModuleFileName(nullptr,path,32768);
    wstring cmd=L"\""+wstring(path)+L"\" --tray";
    return RegSetKeyValue(HKEY_CURRENT_USER,Run,L"PodSwitch",REG_SZ,cmd.c_str(),
        static_cast<DWORD>((cmd.size()+1)*sizeof(wchar_t)))==ERROR_SUCCESS;
}

// A pause command is idempotent. Never send a play/pause toggle.
winrt::fire_and_forget pausePlayer() {
    using namespace winrt::Windows::Media::Control;
    try {
        auto manager=co_await GlobalSystemMediaTransportControlsSessionManager::RequestAsync();
        auto session=manager.GetCurrentSession();
        if (session && session.GetPlaybackInfo().PlaybackStatus()==
            GlobalSystemMediaTransportControlsSessionPlaybackStatus::Playing)
            co_await session.TryPauseAsync();
    } catch (...) {}
}

bool recentInput(DWORD window=12000) {
    LASTINPUTINFO info{sizeof(info)};
    return GetLastInputInfo(&info) && GetTickCount()-info.dwTime<window;
}

struct App {
    HWND hwnd{};
    Panel panel;
    ComPtr<IMMDeviceEnumerator> devices;
    Target target;
    Policy policy{read(L"Enabled",1)!=0,read(L"Ask",0)!=0};
    Monitor monitor, microphone;
    SpeakerGuard speakers;
    bool protectedOutput=false, locked=false, borrowed=false, returning=false;
    int reason=0, releasingFor=0;
    ULONGLONG lastUnlock=0, lentUntil=0;
    void guard() {
        protectedOutput=speakers.attach(devices.Get(),hwnd,panel.guard);
    }
    void attachInput() {
        ComPtr<IMMDevice> device;
        devices->GetDefaultAudioEndpoint(eCapture,eCommunications,&device);
        microphone.attach(device.Get());
    }
    bool useMic=read(L"UseMic",1)!=0;
    wstring selectedInput;
    void syncInput() {
        // HFP can appear after stereo. Respect manual changes until the next connection.
        if (!policy.enabled || !useMic || !target.connected || release) {
            selectedInput.clear();
            return;
        }
        if (!target.active) return;
        auto input=target.voiceInput(devices.Get());
        if (input==selectedInput) return;
        selectedInput=input;
        if (!input.empty() && FAILED(Target::routeInput(devices.Get(),input)))
            error=L"Check microphone in Sound settings";
    }
    bool micBusy() const { return microphone.active(true); }
    radio::Link link;
    NOTIFYICONDATA icon{sizeof(icon)};
    bool startup=read(L"Startup",1)!=0, radioOK=false;
    wstring dir, error;
    int64_t request=0, release=0, last=0;
    int attempts=0, releasePass=0;
    UINT generation=0;
    std::jthread worker;
    ULONGLONG suppressUntil=0;

    void update() {
        SetWindowText(panel.controls[0],policy.connecting ? L"Cancel" :
            policy.pending ? L"Connect now" : target.active ? L"Connected" : L"Connect");
        RedrawWindow(hwnd,nullptr,nullptr,RDW_INVALIDATE|RDW_ALLCHILDREN);
    }
    LPCWSTR status() const {
        if (panel.guard && !protectedOutput) return L"Check speaker mute";
        if (!error.empty()) return error.c_str();
        if (policy.connecting) return L"Connecting…";
        if (target.id.empty()) return L"Check Bluetooth pairing";
        if (target.active) return L"Connected to this PC";
        return target.connected ? L"Available for playback" : L"Not connected";
    }
    void tray() {
        icon.hWnd=hwnd; icon.uID=1; icon.uFlags=NIF_ICON|NIF_TIP|NIF_MESSAGE;
        icon.uCallbackMessage=Tray;
        icon.hIcon=LoadIcon(GetModuleHandle(nullptr),MAKEINTRESOURCE(1));
        wcscpy_s(icon.szTip,L"PodSwitch");
        Shell_NotifyIcon(NIM_ADD,&icon);
    }
    void show() {
        ShowWindow(hwnd,SW_RESTORE);
        SetForegroundWindow(hwnd);
    }
    void ask() {
        icon.uFlags=NIF_INFO;
        wcscpy_s(icon.szInfoTitle,L"Connect headphones?");
        wcscpy_s(icon.szInfo,L"Audio started on this PC.");
        icon.dwInfoFlags=NIIF_NOSOUND;
        Shell_NotifyIcon(NIM_MODIFY,&icon);
    }
    void clearAsk() {
        if (!policy.pending) return;
        icon.uFlags=NIF_INFO;
        icon.szInfo[0]=0;
        Shell_NotifyIcon(NIM_MODIFY,&icon);
        policy.pending=false;
    }
    void listen() {
        if (!policy.enabled) {
            release=0;
            borrowed=returning=false;
            lentUntil=0;
            microphone.detach();
            KillTimer(hwnd,CheckProfiles);
            KillTimer(hwnd,Release);
            monitor.detach();
            link.close();
            radioOK=false;
        } else {
            monitor.attach(currentOutput(devices.Get()).Get());
            attachInput();
            radioOK=link.start(hwnd,target.address,dir+L"\\pair.key");
        }
        update();
    }
    bool init(HWND window) {
        hwnd=window;
        if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator),nullptr,CLSCTX_ALL,IID_PPV_ARGS(&devices)))) return false;
        wchar_t path[MAX_PATH]{};
        GetEnvironmentVariable(L"LOCALAPPDATA",path,MAX_PATH);
        dir=wstring(path)+L"\\PodSwitch";
        CreateDirectory(dir.c_str(),nullptr);
        target.find(devices.Get(),dir);
        std::wifstream(dir+L"\\last") >> last;
        monitor.events->window=hwnd;
        devices->RegisterEndpointNotificationCallback(monitor.events.Get());
        microphone.events->window=hwnd;
        WTSRegisterSessionNotification(hwnd,NOTIFY_FOR_THIS_SESSION);
        panel.guard=read(L"Guard",1)!=0;
        panel.warm=read(L"Warm",1)!=0;
        guard();
        panel.layout(hwnd);
        tray();
        if (!autostart(startup)) error=L"Could not update login settings";
        listen();
        syncInput();
        policy.playing=monitor.active();
        return true;
    }
    void close() {
        WTSUnRegisterSessionNotification(hwnd);
        speakers.stop();
        microphone.events->window=nullptr;
        microphone.detach();
        monitor.events->window=nullptr;
        devices->UnregisterEndpointNotificationCallback(monitor.events.Get());
        monitor.detach();
        link.close();
        Shell_NotifyIcon(NIM_DELETE,&icon);
    }
    void finish(LPCWSTR problem=L"") {
        ++generation;
        KillTimer(hwnd,Verify);
        KillTimer(hwnd,WaitPeer);
        if (request) link.silence();
        request=0;
        policy.connecting=false;
        reason=0;
        error=problem;
        update();
    }
    void send(uint8_t command, int64_t stamp) {
        if (link.send(command,stamp)) SetTimer(hwnd,StopRadio,3500,nullptr);
    }
    // KS may block in the audio driver. The worker owns its COM objects and only
    // posts a result. Only the message loop is allowed to change audio routing.
    void runDriver(bool connect) {
        auto seq=++generation;
        worker=std::jthread([window=hwnd,id=target.id,connect,seq] {
            winrt::init_apartment();
            {
                ComPtr<IMMDeviceEnumerator> enumerator;
                ComPtr<IMMDevice> device;
                HRESULT hr=CoCreateInstance(__uuidof(MMDeviceEnumerator),nullptr,CLSCTX_ALL,IID_PPV_ARGS(&enumerator));
                if (SUCCEEDED(hr)) hr=enumerator->GetDevice(id.c_str(),&device);
                if (SUCCEEDED(hr)) {
                    DWORD state=0;
                    device->GetState(&state);
                    // Drop stereo first. A simultaneous HFP disconnect can cause
                    // Windows to immediately reopen the voice profile.
                    if (connect || state==DEVICE_STATE_ACTIVE)
                        hr=setLink(adapterOf(enumerator.Get(),device.Get()).Get(),connect);
                    else if (auto hf=handsFree(enumerator.Get(),device.Get()))
                        hr=setLink(hf.Get(),false);
                }
                PostMessage(window,AttemptDone,seq,hr);
            }
            winrt::uninit_apartment();
        });
    }
    void route() {
        if (!policy.connecting || !target.connected) return;
        auto hr=Target::route(devices.Get(),target.id);
        target.update(devices.Get());
        if (target.active) { finish(); syncInput(); }
        else if (FAILED(hr)) finish(L"Select headphones in Sound settings");
        else SetTimer(hwnd,Verify,650,nullptr);
    }
    void attempt() {
        if (!policy.connecting) return;
        KillTimer(hwnd,WaitPeer);
        link.silence();
        request=0;
        target.find(devices.Get(),dir);
        if (target.id.empty()) return finish(L"Check Bluetooth pairing");
        if (++attempts>2) return finish(L"No response from headphones");
        if (target.connected) return route();
        runDriver(true);
        SetTimer(hwnd,Verify,4800,nullptr);
    }
    void act(Action action,int kind=0) {
        if (action==Action::none) return;
        error.clear();
        if (action==Action::prompt) ask();
        else {
            reason=kind ? kind : micBusy() ? intent::call :
                policy.manual ? intent::manual : !locked && recentInput() ? intent::media : intent::background;
            if (reason==intent::call) callHandled=true;
            lentUntil=0;
            attempts=0;
            if (target.connected) route();
            else if (radioOK && !target.id.empty() &&
                     link.send(static_cast<uint8_t>(reason),request=radio::now())) {
                KillTimer(hwnd,StopRadio);
                SetTimer(hwnd,WaitPeer,3400,nullptr);
            } else if (reason==intent::unlock) finish();
            else attempt();
        }
        update();
    }
    void startRelease(int kind,int64_t stamp) {
        clearAsk();
        suppressUntil=GetTickCount64()+4500;
        releasingFor=kind;
        release=stamp;
        if (!target.connected && !target.headset) return doneRelease();
        if (panel.guard && !speakers.enforce(true)) return doneRelease();
        if (target.active && monitor.active()) pausePlayer();
        releasePass=0;
        runDriver(false);
        SetTimer(hwnd,CheckProfiles,420,nullptr);
        SetTimer(hwnd,Release,3100,nullptr);
    }
    void doneRelease() {
        if (!release) return;
        KillTimer(hwnd,Release);
        KillTimer(hwnd,CheckProfiles);
        const bool free=!target.connected && !target.headset;
        if (returning) {
            if (free) send(intent::giveBack,radio::now());
            returning=false;
        } else if (free && releasingFor==intent::call) {
            lentUntil=GetTickCount64()+4*60*60*1000;
            send(intent::ownerReleased,release);
        } else send(free?radio::released:radio::busy,release);
        releasingFor=0;
        release=0;
        update();
    }
    void receive(UINT command,int64_t stamp) {
        if (!policy.enabled || !radioOK || command<1 || command>intent::earsOut) return;
        if (stamp<radio::now()-15000 || stamp>radio::now()+15000) return;
        if (command==radio::released || command==intent::ownerReleased || command==radio::busy) {
            if (!request || request!=stamp) return;
            if (command==intent::ownerReleased && reason==intent::call) borrowed=true;
            if (command!=radio::busy) attempt();
            else finish(L"Phone busy");
            return;
        }
        if (command==radio::pong || stamp<=last) return;
        last=stamp;
        std::wofstream(dir+L"\\last") << last;
        if (command==radio::ping) {
            if (!request && !release) send(radio::pong,stamp);
            return;
        }
        if (release) return;
        if (command==intent::giveBack) {
            if (lentUntil>GetTickCount64() && !policy.connecting && !target.connected && !micBusy()) {
                lentUntil=0;
                policy.begin(true);
                attempts=0;
                attempt();
            }
            return;
        }
        if (command==intent::earsOut) {
            if (target.active && !micBusy() && monitor.active()) pausePlayer();
            return;
        }
        if (intent::refuse(command,reason,micBusy(),monitor.active(),!locked && recentInput(30000)) ||
            (policy.connecting && !request)) {
            if (!request) send(radio::busy,stamp);
            return;
        }
        if (request) finish();
        borrowed=false;
        if (!target.connected && !target.headset) {
            send(radio::released,stamp);
            return;
        }
        startRelease(command,stamp);
    }
    bool callHandled=false;
    void evaluate() {
        if (!policy.enabled) return;
        const bool calling=micBusy();
        if (!calling) callHandled=false;
        if (calling) KillTimer(hwnd,CallEnd);
        else if (borrowed) SetTimer(hwnd,CallEnd,1200,nullptr);
        if (monitor.active()) {
            if (panel.guard) protectedOutput=speakers.enforce(true);
            if (reason==intent::unlock && request) finish();
            if (calling && !release && !target.active && !policy.ask && !policy.connecting &&
                !policy.pending && policy.playing && !callHandled) {
                act(policy.begin(true),intent::call);
            }
            KillTimer(hwnd,StopAudio);
            if (GetTickCount64()<suppressUntil || release) policy.playing=true;
            else act(policy.start(target.active));
        } else if (policy.playing) SetTimer(hwnd,StopAudio,450,nullptr);
    }
    void refresh() {
        guard();
        auto previous=target.address;
        target.find(devices.Get(),dir);
        if (policy.enabled) {
            monitor.attach(currentOutput(devices.Get()).Get());
            attachInput();
            if (target.address!=previous || (!radioOK && !target.id.empty())) listen();
        }
        if (release && !target.connected && !target.headset)
            SetTimer(hwnd,CheckProfiles,380,nullptr);
        if (policy.connecting && target.connected) route();
        if (target.active) { clearAsk(); error.clear(); }
        syncInput();
        evaluate();
        update();
    }
    void timer(UINT_PTR timer) {
        KillTimer(hwnd,timer);
        switch (timer) {
        case StopAudio:
            if (!monitor.active()) {
                clearAsk();
                if (policy.connecting && !policy.manual) finish();
                policy.stop();
                update();
            }
            break;
        case Refresh: refresh(); break;
        case WaitPeer:
            if (request && reason==intent::unlock) finish();
            else if (request) attempt();
            break;
        case Unlock:
            if (policy.enabled && panel.warm && !policy.ask && !locked && !target.connected &&
                !policy.connecting && !release && !micBusy() && !monitor.active() &&
                (!lastUnlock || GetTickCount64()-lastUnlock>60000)) {
                lastUnlock=GetTickCount64();
                act(policy.begin(true),intent::unlock);
            }
            break;
        case CallEnd:
            if (borrowed && !micBusy()) {
                borrowed=false;
                if (!release && target.connected && !monitor.active()) {
                    returning=true;
                    startRelease(intent::giveBack,radio::now());
                }
            }
            break;
        case Verify: if (!request) attempt(); break;
        case StopRadio: link.silence(); break;
        case CheckProfiles:
            if (release) {
                target.find(devices.Get(),dir);
                if (!target.connected && !target.headset) doneRelease();
                else if (releasePass++<3) {
                    runDriver(false);
                    SetTimer(hwnd,CheckProfiles,550,nullptr);
                }
            }
            break;
        case Release: refresh(); doneRelease(); break;
        case Resume: monitor.detach(); refresh(); listen(); break;
        }
    }
    void click(int id) {
        switch (id) {
        case Connect:
            if (policy.connecting) { finish(); break; }
            if (target.active || release) break;
            clearAsk();
            act(policy.begin(true));
            break;
        case Enable:
            clearAsk(); finish(); policy.reset();
            policy.enabled=!policy.enabled;
            save(L"Enabled",policy.enabled);
            listen();
            syncInput();
            break;
        case Auto: case Ask:
            clearAsk();
            policy.ask=id==Ask;
            save(L"Ask",policy.ask);
            break;
        case Guard:
            panel.guard=!panel.guard;
            save(L"Guard",panel.guard);
            guard();
            break;
        case 101:
            useMic=!useMic;
            save(L"UseMic",useMic);
            syncInput();
            break;
        case Warm:
            panel.warm=!panel.warm;
            save(L"Warm",panel.warm);
            break;
        case Startup:
            if (autostart(!startup)) { startup=!startup; save(L"Startup",startup); error.clear(); }
            else error=L"Could not update login settings";
            break;
        case Quit: DestroyWindow(hwnd); return;
        }
        update();
    }
    void menu() {
        HMENU menu=CreatePopupMenu();
        AppendMenu(menu,MF_STRING,100,L"Open PodSwitch");
        AppendMenu(menu,MF_STRING,Connect,L"Connect");
        AppendMenu(menu,MF_STRING|(policy.enabled?MF_CHECKED:0),Enable,L"Auto-switch");
        AppendMenu(menu,MF_STRING|(panel.guard?MF_CHECKED:0),Guard,L"Mute laptop speakers");
        AppendMenu(menu,MF_STRING|(useMic?MF_CHECKED:0),101,L"Use headset microphone");
        AppendMenu(menu,MF_SEPARATOR,0,nullptr);
        AppendMenu(menu,MF_STRING,Quit,L"Quit");
        POINT p{};
        GetCursorPos(&p);
        SetForegroundWindow(hwnd);
        int cmd=TrackPopupMenu(menu,TPM_RETURNCMD|TPM_RIGHTBUTTON,p.x,p.y,0,hwnd,nullptr);
        DestroyMenu(menu);
        if (cmd==100) show(); else if (cmd) click(cmd);
    }
};

LRESULT CALLBACK proc(HWND hwnd,UINT msg,WPARAM w,LPARAM l) {
    auto app=reinterpret_cast<App*>(GetWindowLongPtr(hwnd,GWLP_USERDATA));
    if (!app) return DefWindowProc(hwnd,msg,w,l);
    if (msg==taskbar) { app->tray(); return 0; }
    switch (msg) {
    case SpeakerChanged:
        if (app->panel.guard) {
            app->protectedOutput=app->speakers.enforce(true);
            app->update();
        }
        return 0;
    case WM_WTSSESSION_CHANGE:
        if (w==WTS_SESSION_LOCK) app->locked=true;
        if (w==WTS_SESSION_UNLOCK) {
            app->locked=false;
            SetTimer(hwnd,Unlock,750,nullptr);
        }
        return 0;
    case WM_COMMAND: app->click(LOWORD(w)); return 0;
    case WM_DRAWITEM: app->panel.button(*reinterpret_cast<DRAWITEMSTRUCT*>(l),app->policy,app->startup); return TRUE;
    case WM_ERASEBKGND: return 1;
    case WM_PRINTCLIENT:
        app->panel.draw(reinterpret_cast<HDC>(w),app->target.name.c_str(),app->status(),
            !app->policy.enabled?L"":app->radioOK?L"Bluetooth LE enabled":L"Local mode");
        return 0;
    case WM_PAINT: {
        PAINTSTRUCT paint{};
        auto dc=BeginPaint(hwnd,&paint);
        app->panel.draw(dc,app->target.name.c_str(),app->status(),
            !app->policy.enabled?L"":app->radioOK?L"Bluetooth LE enabled":L"Local mode");
        EndPaint(hwnd,&paint);
        return 0;
    }
    case WM_DPICHANGED: app->panel.layout(hwnd); app->update(); return 0;
    case WM_SETTINGCHANGE: app->panel.theme(); app->update(); return 0;
    case WM_CLOSE: ShowWindow(hwnd,SW_HIDE); return 0;
    case WM_SIZE: if (w==SIZE_MINIMIZED) ShowWindow(hwnd,SW_HIDE); break;
    case WM_DESTROY: app->close(); PostQuitMessage(0); return 0;
    case WM_TIMER: app->timer(w); return 0;
    case WM_POWERBROADCAST: if (w==PBT_APMRESUMEAUTOMATIC) SetTimer(hwnd,Resume,900,nullptr); break;
    case WM_APP+20: app->show(); return 0;
    case Tray:
        if (l==WM_LBUTTONUP) app->show();
        if (l==WM_RBUTTONUP) app->menu();
        if (l==NIN_BALLOONUSERCLICK) app->act(app->policy.accept());
        return 0;
    case radio::failed: app->radioOK=false; app->update(); return 0;
    case radio::received: app->receive(static_cast<UINT>(w),l); return 0;
    case AttemptDone:
        if (w==app->generation && FAILED(static_cast<HRESULT>(l))) {
            if (app->release) SetTimer(hwnd,Refresh,100,nullptr);
            else app->finish(L"Bluetooth request failed");
        }
        return 0;
    case SessionsChanged: app->monitor.refresh(); app->microphone.refresh(); [[fallthrough]];
    case AudioChanged: app->evaluate(); return 0;
    case OutputChanged: case DeviceChanged: SetTimer(hwnd,Refresh,60,nullptr); return 0;
    }
    return DefWindowProc(hwnd,msg,w,l);
}
}

int WINAPI wWinMain(HINSTANCE instance,HINSTANCE,PWSTR args,int) {
    HANDLE mutex=CreateMutex(nullptr,FALSE,ClassName);
    const bool tray=wcsstr(args,L"--tray")!=nullptr;
    if (GetLastError()==ERROR_ALREADY_EXISTS) {
        if (!tray) if (auto existing=FindWindow(ClassName,nullptr)) PostMessage(existing,WM_APP+20,0,0);
        return 0;
    }
    SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    winrt::init_apartment();
    Gdiplus::GdiplusStartupInput input;
    ULONG_PTR token{};
    Gdiplus::GdiplusStartup(&token,&input,nullptr);
    {
        WNDCLASS cls{};
        cls.hInstance=instance; cls.lpszClassName=ClassName; cls.lpfnWndProc=proc;
        cls.hCursor=LoadCursor(nullptr,IDC_ARROW);
        cls.hIcon=LoadIcon(instance,MAKEINTRESOURCE(1));
        RegisterClass(&cls);
        auto hwnd=CreateWindow(ClassName,L"PodSwitch",WS_CAPTION|WS_SYSMENU|WS_MINIMIZEBOX|WS_CLIPCHILDREN,
            CW_USEDEFAULT,CW_USEDEFAULT,368,492,nullptr,nullptr,instance,nullptr);
        App app;
        if (!hwnd || !app.init(hwnd)) return 1;
        SetWindowLongPtr(hwnd,GWLP_USERDATA,reinterpret_cast<LONG_PTR>(&app));
        if (!tray) app.show();
        MSG msg{};
        while (GetMessage(&msg,nullptr,0,0)>0) {
            if (msg.message==WM_KEYDOWN && msg.wParam==VK_ESCAPE) ShowWindow(hwnd,SW_HIDE);
            else if (!IsDialogMessage(hwnd,&msg)) {
                TranslateMessage(&msg);
                DispatchMessage(&msg);
            }
        }
    }
    Gdiplus::GdiplusShutdown(token);
    winrt::uninit_apartment();
    CloseHandle(mutex);
    return 0;
}
