#include "midi_playback_engine.h"
#include <array>
#include <cassert>
#include <cmath>

int main(){
    dxr::windows::MidiPlaybackEngine engine;
    engine.configure_output_format(48000,2);
    const dxr::windows::PlaybackNote notes[]={{0,60,1},{1,64,2}};
    engine.set_sequence(notes,2,120.0);
    engine.start_transport();
    std::array<float,48000*2> audio{};
    engine.process(audio.data(),48000,2);
    assert(engine.position_frames()==48000);
    bool audible=false;for(float sample:audio)if(std::fabs(sample)>0.0001f){audible=true;break;}
    assert(audible);
    engine.stop_transport();
    assert(engine.position_frames()==0);
    engine.start_transport();
    std::array<float,256> replay{};
    engine.process(replay.data(),128,2);
    assert(engine.position_frames()==128);
    return 0;
}
