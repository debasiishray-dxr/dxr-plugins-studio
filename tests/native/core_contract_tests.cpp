#include "dxr/core/audio_contracts.h"
#include "dxr/core/core_version.h"
#include "dxr/core/studio_contracts.h"

#include <cassert>
#include <cstring>
#include <type_traits>

int main() {
    static_assert(!std::is_copy_constructible<dxr::core::AudioBackend>::value,
                  "AudioBackend is an interface type.");
    static_assert(sizeof(dxr::core::TrackId) == sizeof(std::uint64_t),
                  "Track identifiers must remain fixed-width.");

    const char* version = dxr::core::version();
    assert(version != nullptr);
    assert(std::strcmp(version, "0.1.0-windows-foundation") == 0);

    const dxr::core::AudioFormat format{};
    assert(format.sample_rate == 48000);
    assert(format.channels == 2);

    return 0;
}
