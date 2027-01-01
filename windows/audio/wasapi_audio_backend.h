#pragma once

#include "dxr/core/audio_contracts.h"

#include <atomic>
#include <cstdint>
#include <string>
#include <thread>

namespace dxr::windows {

class WasapiAudioBackend final : public dxr::core::AudioBackend {
public:
    explicit WasapiAudioBackend(dxr::core::MixerEngine* engine) noexcept;
    ~WasapiAudioBackend() override;

    WasapiAudioBackend(const WasapiAudioBackend&) = delete;
    WasapiAudioBackend& operator=(const WasapiAudioBackend&) = delete;

    static bool enumerate_output_devices(dxr::core::AudioDeviceInfo* devices,
                                         std::uint32_t capacity,
                                         std::uint32_t* count) noexcept;

    void select_device(const wchar_t* device_id);
    bool initialize(const dxr::core::AudioFormat& format) override;
    bool start() override;
    void stop() noexcept override;
    void shutdown() noexcept override;

    const char* last_error() const noexcept;

private:
    void worker_main() noexcept;

    dxr::core::MixerEngine* engine_;
    dxr::core::AudioFormat requested_format_{};
    std::wstring selected_device_id_;
    std::thread worker_;
    void* startup_event_ = nullptr;
    void* shutdown_event_ = nullptr;
    void* control_event_ = nullptr;
    std::atomic<bool> initialized_{false};
    std::atomic<bool> running_{false};
    std::atomic<bool> requested_running_{false};
    std::atomic<long> startup_result_{0};
    char error_[256]{};
};

}  // namespace dxr::windows
