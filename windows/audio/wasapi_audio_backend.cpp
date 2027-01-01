#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <audioclient.h>
#include <mmdeviceapi.h>
#include <functiondiscoverykeys_devpkey.h>
#include <ksmedia.h>
#include <wrl/client.h>

#include "wasapi_audio_backend.h"

#include <algorithm>
#include <cstring>
#include <limits>
#include <string>
#include <vector>

#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "uuid.lib")
#pragma comment(lib, "avrt.lib")

namespace dxr::windows {
namespace {
using Microsoft::WRL::ComPtr;

void set_error(char* destination, std::size_t capacity, const char* message) noexcept {
    if (destination == nullptr || capacity == 0) return;
    strncpy_s(destination, capacity, message, _TRUNCATE);
}

std::string narrow(const wchar_t* value) {
    if (value == nullptr) return {};
    const int length = WideCharToMultiByte(CP_UTF8, 0, value, -1, nullptr, 0, nullptr, nullptr);
    if (length <= 1) return {};
    std::string result(static_cast<std::size_t>(length), '\0');
    WideCharToMultiByte(CP_UTF8, 0, value, -1, &result[0], length, nullptr, nullptr);
    result.resize(static_cast<std::size_t>(length - 1));
    return result;
}

bool supported_format(const WAVEFORMATEX* format) noexcept {
    if (format == nullptr || format->nChannels == 0 || format->nChannels > 8) return false;
    if (format->wFormatTag == WAVE_FORMAT_IEEE_FLOAT && format->wBitsPerSample == 32) return true;
    if (format->wFormatTag == WAVE_FORMAT_PCM &&
        (format->wBitsPerSample == 16 || format->wBitsPerSample == 24 ||
         format->wBitsPerSample == 32)) return true;
    if (format->wFormatTag == WAVE_FORMAT_EXTENSIBLE &&
        format->cbSize >= sizeof(WAVEFORMATEXTENSIBLE) - sizeof(WAVEFORMATEX)) {
        const auto* extended = reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(format);
        if (IsEqualGUID(extended->SubFormat, KSDATAFORMAT_SUBTYPE_IEEE_FLOAT))
            return format->wBitsPerSample == 32;
        if (IsEqualGUID(extended->SubFormat, KSDATAFORMAT_SUBTYPE_PCM))
            return format->wBitsPerSample == 16 || format->wBitsPerSample == 24 ||
                   format->wBitsPerSample == 32;
    }
    return false;
}

void write_sample(BYTE* destination, float sample, const WAVEFORMATEX* format) noexcept {
    sample = (std::max)(-1.0f, (std::min)(sample, 1.0f));
    WORD tag = format->wFormatTag;
    if (tag == WAVE_FORMAT_EXTENSIBLE)
        tag = IsEqualGUID(reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(format)->SubFormat,
                          KSDATAFORMAT_SUBTYPE_IEEE_FLOAT) ? WAVE_FORMAT_IEEE_FLOAT : WAVE_FORMAT_PCM;
    if (tag == WAVE_FORMAT_IEEE_FLOAT) {
        std::memcpy(destination, &sample, sizeof(float));
    } else if (format->wBitsPerSample == 16) {
        const auto value = static_cast<std::int16_t>(sample * 32767.0f);
        std::memcpy(destination, &value, sizeof(value));
    } else if (format->wBitsPerSample == 24) {
        const auto value = static_cast<std::int32_t>(sample * 8388607.0f);
        destination[0] = static_cast<BYTE>(value);
        destination[1] = static_cast<BYTE>(value >> 8);
        destination[2] = static_cast<BYTE>(value >> 16);
    } else {
        const auto value = static_cast<std::int32_t>(sample * 2147483647.0f);
        std::memcpy(destination, &value, sizeof(value));
    }
}
}  // namespace

WasapiAudioBackend::WasapiAudioBackend(dxr::core::MixerEngine* engine) noexcept : engine_(engine) {}
WasapiAudioBackend::~WasapiAudioBackend() { shutdown(); }

bool WasapiAudioBackend::enumerate_output_devices(dxr::core::AudioDeviceInfo* devices,
                                                   std::uint32_t capacity,
                                                   std::uint32_t* count) noexcept {
    if (count == nullptr) return false;
    *count = 0;
    const HRESULT com_result = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const bool uninitialize = SUCCEEDED(com_result);
    if (FAILED(com_result) && com_result != RPC_E_CHANGED_MODE) return false;
    ComPtr<IMMDeviceEnumerator> enumerator;
    HRESULT hr = CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                                  IID_PPV_ARGS(&enumerator));
    ComPtr<IMMDeviceCollection> collection;
    if (SUCCEEDED(hr)) hr = enumerator->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, &collection);
    UINT total = 0;
    if (SUCCEEDED(hr)) hr = collection->GetCount(&total);
    ComPtr<IMMDevice> default_device;
    LPWSTR default_id = nullptr;
    if (SUCCEEDED(hr)) enumerator->GetDefaultAudioEndpoint(eRender, eConsole, &default_device);
    if (default_device) default_device->GetId(&default_id);
    for (UINT i = 0; SUCCEEDED(hr) && i < total; ++i) {
        ComPtr<IMMDevice> device;
        LPWSTR id = nullptr;
        if (FAILED(collection->Item(i, &device)) || FAILED(device->GetId(&id))) continue;
        if (devices != nullptr && *count < capacity) {
            auto& target = devices[*count];
            const std::string encoded_id = narrow(id);
            strncpy_s(target.id, sizeof(target.id), encoded_id.c_str(), _TRUNCATE);
            ComPtr<IPropertyStore> properties;
            PROPVARIANT name;
            PropVariantInit(&name);
            if (SUCCEEDED(device->OpenPropertyStore(STGM_READ, &properties)) &&
                SUCCEEDED(properties->GetValue(PKEY_Device_FriendlyName, &name)) &&
                name.vt == VT_LPWSTR) {
                const std::string encoded_name = narrow(name.pwszVal);
                strncpy_s(target.name, sizeof(target.name), encoded_name.c_str(), _TRUNCATE);
            }
            target.is_default = default_id != nullptr && wcscmp(default_id, id) == 0;
            PropVariantClear(&name);
        }
        CoTaskMemFree(id);
        ++(*count);
    }
    if (default_id) CoTaskMemFree(default_id);
    if (uninitialize) CoUninitialize();
    return SUCCEEDED(hr);
}

void WasapiAudioBackend::select_device(const wchar_t* device_id) {
    selected_device_id_ = device_id == nullptr ? L"" : device_id;
}

bool WasapiAudioBackend::initialize(const dxr::core::AudioFormat& format) {
    shutdown();
    if (engine_ == nullptr || format.channels == 0 || format.channels > 8 ||
        format.sample_rate < 8000 || format.sample_rate > 192000) {
        set_error(error_, sizeof(error_), "Invalid engine or requested audio format.");
        return false;
    }
    requested_format_ = format;
    startup_event_ = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    shutdown_event_ = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    control_event_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    if (!startup_event_ || !shutdown_event_ || !control_event_) {
        set_error(error_, sizeof(error_), "Could not create WASAPI control events.");
        shutdown();
        return false;
    }
    startup_result_.store(E_FAIL);
    worker_ = std::thread(&WasapiAudioBackend::worker_main, this);
    if (WaitForSingleObject(static_cast<HANDLE>(startup_event_), 10000) != WAIT_OBJECT_0 ||
        FAILED(static_cast<HRESULT>(startup_result_.load()))) {
        if (error_[0] == '\0') set_error(error_, sizeof(error_), "WASAPI initialization failed.");
        shutdown();
        return false;
    }
    initialized_.store(true);
    error_[0] = '\0';
    return true;
}

bool WasapiAudioBackend::start() {
    if (!initialized_.load()) return false;
    requested_running_.store(true, std::memory_order_release);
    SetEvent(static_cast<HANDLE>(control_event_));
    return true;
}
void WasapiAudioBackend::stop() noexcept {
    requested_running_.store(false, std::memory_order_release);
    if (worker_.joinable() && control_event_) SetEvent(static_cast<HANDLE>(control_event_));
}
void WasapiAudioBackend::shutdown() noexcept {
    requested_running_.store(false, std::memory_order_release);
    if (shutdown_event_) SetEvent(static_cast<HANDLE>(shutdown_event_));
    if (worker_.joinable()) worker_.join();
    initialized_.store(false);
    running_.store(false);
    HANDLE* events[] = {reinterpret_cast<HANDLE*>(&startup_event_),
                        reinterpret_cast<HANDLE*>(&shutdown_event_),
                        reinterpret_cast<HANDLE*>(&control_event_)};
    for (auto event : events) {
        if (*event) CloseHandle(*event);
        *event = nullptr;
    }
}
const char* WasapiAudioBackend::last_error() const noexcept { return error_; }

void WasapiAudioBackend::worker_main() noexcept {
    HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const bool com_initialized = SUCCEEDED(hr);
    if (FAILED(hr)) {
        startup_result_.store(hr);
        SetEvent(static_cast<HANDLE>(startup_event_));
        return;
    }
    ComPtr<IMMDeviceEnumerator> enumerator;
    ComPtr<IMMDevice> device;
    ComPtr<IAudioClient> client;
    ComPtr<IAudioRenderClient> render;
    WAVEFORMATEX* mix_format = nullptr;
    HANDLE audio_event = nullptr;
    hr = CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                          IID_PPV_ARGS(&enumerator));
    if (SUCCEEDED(hr)) {
        if (selected_device_id_.empty()) hr = enumerator->GetDefaultAudioEndpoint(eRender, eConsole, &device);
        else hr = enumerator->GetDevice(selected_device_id_.c_str(), &device);
    }
    if (SUCCEEDED(hr)) hr = device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr,
                                            reinterpret_cast<void**>(client.GetAddressOf()));
    if (SUCCEEDED(hr)) hr = client->GetMixFormat(&mix_format);
    if (SUCCEEDED(hr) && !supported_format(mix_format)) hr = AUDCLNT_E_UNSUPPORTED_FORMAT;
    if (SUCCEEDED(hr)) engine_->configure_output_format(mix_format->nSamplesPerSec,
                                                        mix_format->nChannels);
    if (SUCCEEDED(hr)) {
        audio_event = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        if (!audio_event) hr = HRESULT_FROM_WIN32(GetLastError());
    }
    if (SUCCEEDED(hr)) hr = client->Initialize(AUDCLNT_SHAREMODE_SHARED,
        AUDCLNT_STREAMFLAGS_EVENTCALLBACK, 0, 0, mix_format, nullptr);
    if (SUCCEEDED(hr)) hr = client->SetEventHandle(audio_event);
    if (SUCCEEDED(hr)) hr = client->GetService(IID_PPV_ARGS(&render));
    std::vector<float> mixed;
    UINT32 buffer_frames = 0;
    if (SUCCEEDED(hr)) hr = client->GetBufferSize(&buffer_frames);
    if (SUCCEEDED(hr)) {
        try {
            mixed.resize(static_cast<std::size_t>(buffer_frames) * mix_format->nChannels);
        } catch (...) {
            hr = E_OUTOFMEMORY;
        }
    }
    startup_result_.store(hr);
    SetEvent(static_cast<HANDLE>(startup_event_));
    if (FAILED(hr)) {
        if (mix_format) CoTaskMemFree(mix_format);
        if (audio_event) CloseHandle(audio_event);
        if (com_initialized) CoUninitialize();
        return;
    }

    HANDLE waits[] = {static_cast<HANDLE>(shutdown_event_),
                      static_cast<HANDLE>(control_event_), audio_event};
    bool started = false;
    const UINT32 channels = mix_format->nChannels;
    const UINT32 bytes_per_sample = mix_format->wBitsPerSample / 8;
    while (true) {
        const DWORD wait = WaitForMultipleObjects(3, waits, FALSE, INFINITE);
        if (wait == WAIT_OBJECT_0) break;
        if (wait == WAIT_OBJECT_0 + 1) {
            const bool should_run = requested_running_.load(std::memory_order_acquire);
            if (should_run && !started) {
                if (SUCCEEDED(client->Start())) { started = true; running_.store(true); }
            } else if (!should_run && started) {
                client->Stop();
                client->Reset();
                started = false;
                running_.store(false);
            }
        } else if (wait == WAIT_OBJECT_0 + 2) {
            // A render event can remain queued briefly after Stop/Reset.
            // Consume it without terminating the worker while transport is stopped;
            // otherwise the next Play request has no worker left to restart WASAPI.
            if (!started) continue;
            UINT32 padding = 0;
            if (FAILED(client->GetCurrentPadding(&padding))) break;
            const UINT32 available = buffer_frames - padding;
            if (available == 0) continue;
            BYTE* output = nullptr;
            if (FAILED(render->GetBuffer(available, &output))) break;
            const std::size_t samples = static_cast<std::size_t>(available) * channels;
            std::fill(mixed.begin(), mixed.begin() + samples, 0.0f);
            engine_->process(mixed.data(), available, static_cast<std::uint16_t>(channels));
            for (std::size_t i = 0; i < samples; ++i)
                write_sample(output + i * bytes_per_sample, mixed[i], mix_format);
            if (FAILED(render->ReleaseBuffer(available, 0))) break;
        } else {
            break;
        }
    }
    if (started) client->Stop();
    client.Reset();
    render.Reset();
    if (mix_format) CoTaskMemFree(mix_format);
    if (audio_event) CloseHandle(audio_event);
    if (com_initialized) CoUninitialize();
    running_.store(false);
}

}  // namespace dxr::windows
