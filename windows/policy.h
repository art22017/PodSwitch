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

// Requests are ordered independently of the wire values.
namespace intent {
constexpr int media=1, manual=4, call=5, unlock=8, background=9, notification=10,
    giveBack=11, ownerReleased=12, earsOut=13;
constexpr int rank(int type) {
    switch (type) {
        case call: return 6;
        case manual: return 5;
        case media: return 4;
        case background: return 3;
        case notification: return 2;
        case unlock: return 1;
        default: return 0;
    }
}
constexpr bool refuse(int incoming, int pending, bool calling, bool playing, bool recent) {
    if (calling || !rank(incoming)) return true;
    if (rank(pending)>rank(incoming)) return true;
    if (incoming==unlock && recent) return true;
    return playing && rank(incoming)<rank(media);
}
}
