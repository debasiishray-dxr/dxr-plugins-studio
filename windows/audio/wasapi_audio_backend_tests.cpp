#include "wasapi_audio_backend.h"

#include <cassert>

int main() {
    dxr::windows::WasapiAudioBackend backend(nullptr);
    dxr::core::AudioFormat invalid{};
    invalid.channels = 0;
    assert(!backend.initialize(invalid));
    assert(backend.last_error()[0] != '\0');
    backend.shutdown();
    return 0;
}
