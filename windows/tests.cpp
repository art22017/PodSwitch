#include "policy.h"
#include <cstdio>
#define CHECK(condition) if (!(condition)) { std::printf("failure at %d\n", __LINE__); return 1; }
int main() {
    CHECK(addressOf(L"BTHENUM\\{0000110b-0000-1000-8000-00805f9b34fb}\\1&0&aabbccddeeff_C00000000") == L"AABBCCDDEEFF")
    CHECK(addressOf(L"BTHENUM\\{0000111E-0000-1000-8000-00805f9b34fb}\\1&0&aabbccddeeff_C00000000").empty())
    CHECK(addressOf(L"bad").empty())
    for (bool ask : {true,false}) for (bool enabled : {true,false}) for (bool active : {true,false}) {
        Policy p{enabled,ask};
        CHECK(p.accept() == Action::none)
        CHECK(p.start(active) == (!enabled || active ? Action::none : ask ? Action::prompt : Action::connect))
        CHECK(p.start(false) == Action::none)
        CHECK(p.accept() == (ask && enabled && !active ? Action::connect : Action::none))
        CHECK(p.accept() == Action::none)
        p.reset();
        CHECK(!p.connecting && !p.pending && !p.playing)
    }
    Policy p{true,true};
    CHECK(p.start(false) == Action::prompt)
    p.stop();
    CHECK(p.accept() == Action::none)
    CHECK(p.begin(true) == Action::connect)
    p.stop();
    CHECK(p.connecting && p.begin(false) == Action::none)
    p.reset();
    CHECK(p.begin(false) == Action::connect)
    p.stop();
    CHECK(!p.connecting)
}
