#pragma once
#include <windows.h>
#include <bcrypt.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Foundation.Collections.h>
#include <winrt/Windows.Devices.Bluetooth.Advertisement.h>
#include <winrt/Windows.Storage.Streams.h>
#include <array>
#include <fstream>
#include <cstring>
#include <chrono>
#include <string>

namespace radio {
namespace bt = winrt::Windows::Devices::Bluetooth::Advertisement;
using namespace winrt::Windows::Storage::Streams;
constexpr UINT received = WM_APP + 9, failed = WM_APP + 10;
constexpr uint16_t company = 0xffff;
constexpr uint8_t take = 1, released = 2, busy = 3, manual = 4, call = 5, ping = 6, pong = 7;
using Packet = std::array<uint8_t,23>;
using Key = std::array<uint8_t,32>;

inline int64_t now() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(system_clock::now().time_since_epoch()).count();
}

// PS, direction | command, little-endian Unix milliseconds, HMAC-SHA256/96.
// Bind the tag to the selected headset, without transmitting the Bluetooth address.
inline bool sign(Packet& p, const Key& key, const std::string& mac) {
    if (mac.size()!=12) return false;
    uint8_t input[23], digest[32];
    memcpy(input,p.data(),11);
    memcpy(input+11,mac.data(),12);
    if (BCryptHash(BCRYPT_HMAC_SHA256_ALG_HANDLE, const_cast<PUCHAR>(key.data()),32,
                   input,sizeof(input),digest,sizeof(digest)) < 0) return false;
    memcpy(p.data()+11,digest,12);
    return true;
}

struct Link {
    bt::BluetoothLEAdvertisementWatcher watcher{nullptr};
    bt::BluetoothLEAdvertisementPublisher publisher{nullptr};
    Key key{};
    std::string mac;
    HWND window{};
    bool start(HWND hwnd, const std::wstring& address, const std::wstring& keyPath) try {
        close();
        std::ifstream f(keyPath, std::ios::binary);
        if (address.size()!=12 || !f.read(reinterpret_cast<char*>(key.data()),32)) return false;
        mac = winrt::to_string(address);
        window = hwnd;
        watcher = bt::BluetoothLEAdvertisementWatcher();
        watcher.ScanningMode(bt::BluetoothLEScanningMode::Passive);
        DataWriter prefix;
        prefix.WriteUInt16(company);
        prefix.WriteByte('P'); prefix.WriteByte('S');
        watcher.AdvertisementFilter().BytePatterns().Append(
            bt::BluetoothLEAdvertisementBytePattern(0xff,0,prefix.DetachBuffer()));
        watcher.Received([hwnd, secret=key, target=mac](auto const&, auto const& event) {
            try {
                for (auto const& field : event.Advertisement().GetManufacturerDataByCompanyId(company)) {
                    auto data = field.Data();
                    if (data.Length()!=23) continue;
                    Packet raw{};
                    DataReader::FromBuffer(data).ReadBytes(raw);
                    if (raw[0]!='P' || raw[1]!='S' || raw[2]<1 || raw[2]>pong) continue;
                    Packet check = raw;
                    if (!sign(check,secret,target)) continue;
                    unsigned diff=0;
                    for (int i=11;i<23;i++) diff |= raw[i]^check[i];
                    if (diff) continue;
                    int64_t stamp=0;
                    memcpy(&stamp,raw.data()+3,8);
                    if (stamp>now()-15000 && stamp<now()+15000)
                        PostMessage(hwnd, received, raw[2], stamp);
                }
            } catch (const winrt::hresult_error&) {}
        });
        watcher.Stopped([hwnd](auto const&, auto const& event) {
            if (static_cast<int>(event.Error())!=0) PostMessage(hwnd,failed,0,0);
        });
        watcher.Start();
        return true;
    } catch (const winrt::hresult_error&) { close(); return false; }

    void silence() {
        if (publisher) {
            try { publisher.Stop(); } catch (const winrt::hresult_error&) {}
            publisher=nullptr;
        }
    }
    bool send(uint8_t command, int64_t stamp) try {
        if (!watcher) return false;
        silence();
        Packet packet{'P','S',static_cast<uint8_t>(command|128)};
        memcpy(packet.data()+3,&stamp,8);
        if (!sign(packet,key,mac)) return false;
        publisher=bt::BluetoothLEAdvertisementPublisher();
        DataWriter writer;
        writer.WriteBytes(packet);
        publisher.Advertisement().ManufacturerData().Append(
            bt::BluetoothLEManufacturerData(company,writer.DetachBuffer()));
        publisher.StatusChanged([hwnd=window](auto const&, auto const& event) {
            if (event.Status()==bt::BluetoothLEAdvertisementPublisherStatus::Aborted)
                PostMessage(hwnd,failed,0,0);
        });
        publisher.Start();
        return true;
    } catch (const winrt::hresult_error&) { silence(); return false; }
    void close() {
        silence();
        if (watcher) {
            try { watcher.Stop(); } catch (const winrt::hresult_error&) {}
            watcher=nullptr;
        }
    }
    ~Link() { close(); }
};
}
