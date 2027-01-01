#include "wav_export.h"
#include "midi_playback_engine.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <limits>
namespace dxr::windows {
namespace {
void put16(std::vector<std::uint8_t>& b,std::size_t p,std::uint16_t v){b[p]=static_cast<std::uint8_t>(v);b[p+1]=static_cast<std::uint8_t>(v>>8);}
void put32(std::vector<std::uint8_t>& b,std::size_t p,std::uint32_t v){b[p]=static_cast<std::uint8_t>(v);b[p+1]=static_cast<std::uint8_t>(v>>8);b[p+2]=static_cast<std::uint8_t>(v>>16);b[p+3]=static_cast<std::uint8_t>(v>>24);}
}
bool render_project_wav(const ProjectData& project,std::vector<std::uint8_t>& wav_bytes) {
    std::vector<std::uint8_t> validation;
    if(!encode_project(project,validation))return false;
    int end_beat=1;
    std::array<PlaybackNote,128> notes{};
    for(std::uint32_t i=0;i<project.note_count;++i) {
        const auto& n=project.notes[i];
        end_beat=(std::max)(end_beat,n.beat+n.length);
        notes[i]=PlaybackNote{n.beat,72-n.key,n.length,n.velocity};
    }
    constexpr std::uint32_t rate=48000,channels=2,bytes_per_frame=4;
    const double bpm=static_cast<double>(project.bpm_milli)/1000.0;
    const std::uint64_t frames=static_cast<std::uint64_t>(std::ceil(end_beat*rate*60.0/bpm))+rate/10;
    const std::uint64_t data_size=frames*bytes_per_frame;
    if(data_size>std::numeric_limits<std::uint32_t>::max()-36)return false;
    std::vector<std::uint8_t> output(static_cast<std::size_t>(44+data_size),0);
    output[0]='R';output[1]='I';output[2]='F';output[3]='F';put32(output,4,static_cast<std::uint32_t>(36+data_size));
    output[8]='W';output[9]='A';output[10]='V';output[11]='E';
    output[12]='f';output[13]='m';output[14]='t';output[15]=' ';put32(output,16,16);
    put16(output,20,1);put16(output,22,static_cast<std::uint16_t>(channels));put32(output,24,rate);
    put32(output,28,rate*bytes_per_frame);put16(output,32,static_cast<std::uint16_t>(bytes_per_frame));
    put16(output,34,16);output[36]='d';output[37]='a';output[38]='t';output[39]='a';
    put32(output,40,static_cast<std::uint32_t>(data_size));

    MidiPlaybackEngine engine;
    engine.configure_output_format(rate,static_cast<std::uint16_t>(channels));
    engine.set_sequence(notes.data(),project.note_count,bpm);
    engine.start_transport();
    std::array<float,1024> mixed{};
    std::size_t byte_offset=44;
    std::uint64_t remaining=frames;
    while(remaining>0) {
        const std::size_t block=static_cast<std::size_t>((std::min<std::uint64_t>)(remaining,512));
        engine.process(mixed.data(),block,static_cast<std::uint16_t>(channels));
        const std::size_t sample_count=block*channels;
        for(std::size_t i=0;i<sample_count;++i) {
            const float sample=(std::max)(-1.0f,(std::min)(1.0f,mixed[i]));
            const std::int32_t scaled=static_cast<std::int32_t>(sample<0?sample*32768.0f:sample*32767.0f);
            const std::uint16_t pcm=static_cast<std::uint16_t>(static_cast<std::int16_t>(scaled));
            output[byte_offset++]=static_cast<std::uint8_t>(pcm);
            output[byte_offset++]=static_cast<std::uint8_t>(pcm>>8);
        }
        remaining-=block;
    }
    wav_bytes.swap(output);
    return true;
}
} // namespace dxr::windows
