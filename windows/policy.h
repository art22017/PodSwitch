#pragma once
#include <string>
#include <string_view>
#include <cwctype>

inline std::wstring addressOf(std::wstring path) {
    for (auto& c : path) c = static_cast<wchar_t>(towupper(c));
    if (!path.starts_with(L"BTHENUM\\{0000110B-0000-1000-8000-00805F9B34FB}")) return {};
    auto end = path.rfind(L'_');
    if (end == std::wstring::npos || end < 13 || path[end-13] != L'&') return {};
    const auto mac = path.substr(end-12,12);
    return mac.find_first_not_of(L"0123456789ABCDEF") == std::wstring::npos ? mac : L"";
}

enum class Action { none, prompt, connect };

struct Policy {
    bool enabled = true, ask = false;
    bool playing = false, pending = false, connecting = false, manual = false;

    Action start(bool active) {
        if (!enabled || playing) return Action::none;
        playing = true;
        if (active || connecting) return Action::none;
        if (ask) {
            pending = true;
            return Action::prompt;
        }
        return begin(false);
    }
    Action accept() {
        if (!enabled || !playing || !pending) return Action::none;
        return begin(true);
    }
    Action begin(bool user) {
        pending = false;
        if (connecting) return Action::none;
        manual = user;
        connecting = true;
        return Action::connect;
    }
    void stop() {
        playing = pending = false;
        if (!manual) connecting = false;
    }
    void reset() {
        manual = false;
        stop();
    }
};
