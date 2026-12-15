#pragma once
#include <objidl.h>
#include <shlwapi.h>
#include <gdiplus.h>
#include <dwmapi.h>
#include <array>

enum Button { Connect=1, Enable, Auto, Ask, Startup, Quit, Guard, Warm };
struct Panel {
    using Color = Gdiplus::Color;
    static constexpr int width=368, height=578;
    std::array<HWND,8> controls{};
    float scale=1;
    bool dark=false, guard=true, warm=true;
    Color paper, card, text, detail, accent, track;
    HWND window{};
    int px(int value) const { return static_cast<int>(value*scale+0.5f); }
    void theme() {
        DWORD light=1, n=sizeof(light);
        RegGetValue(HKEY_CURRENT_USER,L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
            L"AppsUseLightTheme",RRF_RT_REG_DWORD,nullptr,&light,&n);
        dark=!light;
        BOOL enabled=dark;
        DwmSetWindowAttribute(window,DWMWA_USE_IMMERSIVE_DARK_MODE,&enabled,sizeof(enabled));
        paper=Color(dark?0xff101113:0xfff4f5f8);
        card=Color(dark?0xff1d1e21:0xffffffff);
        text=Color(dark?0xfff6f6f9:0xff17181c);
        detail=Color(dark?0xffb2b3b9:0xff656871);
        accent=Color(dark?0xff78b9ff:0xff0067d9);
        track=Color(dark?0xff38393d:0xffe4e6ec);
    }
    void layout(HWND hwnd) {
        window=hwnd;
        scale=GetDpiForWindow(hwnd)/96.f;
        theme();
        RECT r{0,0,px(width),px(height)};
        AdjustWindowRectExForDpi(&r,GetWindowLong(hwnd,GWL_STYLE),FALSE,0,GetDpiForWindow(hwnd));
        SetWindowPos(hwnd,nullptr,0,0,r.right-r.left,r.bottom-r.top,SWP_NOMOVE|SWP_NOZORDER);
        struct Item { int x,y,w,h; LPCWSTR title; };
        const Item items[]={
            {56,171,256,40,L"Connect"},
            {30,231,308,52,L"Auto-switch"},
            {35,289,149,40,L"Automatic"},
            {184,289,149,40,L"Ask first"},
            {30,453,308,52,L"Start at login"},
            {59,516,250,38,L"Quit PodSwitch"},
            {30,355,308,52,L"Mute laptop speakers"},
            {30,404,308,52,L"Connect on unlock"}
        };
        for (size_t i=0;i<controls.size();i++) {
            auto& item=items[i];
            if (!controls[i]) controls[i]=CreateWindow(L"BUTTON",item.title,
                WS_CHILD|WS_VISIBLE|WS_TABSTOP|BS_OWNERDRAW,0,0,0,0,hwnd,
                reinterpret_cast<HMENU>(i+1),nullptr,nullptr);
            MoveWindow(controls[i],px(item.x),px(item.y),px(item.w),px(item.h),TRUE);
        }
    }
    static void box(Gdiplus::Graphics& g,Color color,int x,int y,int w,int h,int radius) {
        Gdiplus::GraphicsPath path;
        const int d=radius*2;
        path.AddArc(x,y,d,d,180,90);
        path.AddArc(x+w-d,y,d,d,270,90);
        path.AddArc(x+w-d,y+h-d,d,d,0,90);
        path.AddArc(x,y+h-d,d,d,90,90);
        path.CloseFigure();
        Gdiplus::SolidBrush brush(color);
        g.FillPath(&brush,&path);
    }
    static void label(Gdiplus::Graphics& g,LPCWSTR string,Color color,float size,
                      int x,int y,int w,int h,bool bold=false,bool left=false) {
        using namespace Gdiplus;
        Font font(L"Segoe UI",size,bold?FontStyleBold:FontStyleRegular,UnitPixel);
        SolidBrush brush(color);
        StringFormat format;
        format.SetFormatFlags(StringFormatFlagsNoWrap);
        format.SetTrimming(StringTrimmingEllipsisCharacter);
        format.SetAlignment(left ? StringAlignmentNear : StringAlignmentCenter);
        format.SetLineAlignment(StringAlignmentCenter);
        g.DrawString(string,-1,&font,RectF(float(x),float(y),float(w),float(h)),&format,&brush);
    }
    static bool drawProduct(Gdiplus::Graphics& g) {
        auto resource=FindResource(nullptr,MAKEINTRESOURCE(2),RT_RCDATA);
        if (!resource) return false;
        auto data=static_cast<const BYTE*>(LockResource(LoadResource(nullptr,resource)));
        if (!data) return false;
        ComPtr<IStream> stream;
        stream.Attach(SHCreateMemStream(data,SizeofResource(nullptr,resource)));
        if (!stream) return false;
        Gdiplus::Bitmap image(stream.Get());
        if (image.GetLastStatus()!=Gdiplus::Ok) return false;
        g.SetInterpolationMode(Gdiplus::InterpolationModeHighQualityBicubic);
        return g.DrawImage(&image,118,7,132,88)==Gdiplus::Ok;
    }
    void draw(HDC dc,LPCWSTR name,LPCWSTR status,LPCWSTR peer) const {
        using namespace Gdiplus;
        Bitmap buffer(px(width),px(height));
        Graphics g(&buffer);
        g.Clear(paper);
        g.ScaleTransform(scale,scale);
        g.SetSmoothingMode(SmoothingModeAntiAlias);
        g.SetTextRenderingHint(TextRenderingHintAntiAliasGridFit);
        const bool product=wcsstr(name,L"AirPods Pro") && drawProduct(g);
        if (!product) for (int side : {-1,1}) {
            auto state=g.Save();
            g.TranslateTransform(184,6);
            g.ScaleTransform(float(side),1);
            g.TranslateTransform(-26,36);
            g.RotateTransform(-13);
            SolidBrush ink(text);
            box(g,text,-14,-16,15,57,7);
            g.FillEllipse(&ink,-15,-27,33,34);
            box(g,text,10,-20,14,22,6);
            box(g,paper,-9,-18,7,14,3);
            box(g,paper,-14,34,15,2,1);
            g.Restore(state);
        }
        label(g,name,text,26,12,94,344,38,true);
        label(g,status,detail,14,10,131,348,24);
        box(g,card,20,224,328,121,19);
        box(g,track,32,286,304,46,8);
        box(g,card,20,351,328,157,17);
        label(g,peer,detail,12,4,550,360,22);
        Graphics screen(dc);
        screen.DrawImage(&buffer,0,0,px(width),px(height));
    }
    void button(DRAWITEMSTRUCT& d,const Policy& policy,bool startup) const {
        using namespace Gdiplus;
        Graphics g(d.hDC);
        g.ScaleTransform(scale,scale);
        g.SetSmoothingMode(SmoothingModeAntiAlias);
        g.SetTextRenderingHint(TextRenderingHintAntiAliasGridFit);
        const int id=d.CtlID;
        wchar_t title[100]{};
        GetWindowText(d.hwndItem,title,100);
        const bool down=(d.itemState & ODS_SELECTED)!=0;
        if (id==Enable || id==Startup || id==Guard || id==Warm) {
            const bool on=id==Enable ? policy.enabled : id==Guard ? guard : id==Warm ? warm : startup;
            g.Clear(card);
            label(g,title,down?detail:text,15,5,0,245,52,false,true);
            box(g,on?Color(0xff28bb60):track,256,13,46,26,13);
            SolidBrush white(Color(0xffffffff));
            g.FillEllipse(&white,on?278:258,15,22,22);
        } else if (id==Ask || id==Auto) {
            bool selected=(id==Ask)==policy.ask;
            g.Clear(track);
            if (selected) box(g,card,1,0,147,40,10);
            label(g,title,selected?text:detail,14,0,0,149,40,selected);
        } else {
            g.Clear(paper);
            if (id==Connect) box(g,card,0,0,256,40,20);
            label(g,title,id==Connect && !down ? accent : detail,14,0,0,id==Connect?256:250,40,id==Connect);
        }
        if (d.itemState & ODS_FOCUS && !(d.itemState & ODS_NOFOCUSRECT)) DrawFocusRect(d.hDC,&d.rcItem);
    }
};
