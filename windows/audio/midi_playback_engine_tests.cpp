#include "midi_playback_engine.h"
#include <array>
#include <cassert>
#include <cmath>

int main() {
    dxr::windows::MidiPlaybackEngine engine;
    engine.configure_output_format(48000,2);
    const dxr::windows::PlaybackNote notes[]={{0,60,1},{1,64,2}};
    engine.set_sequence(notes,2,120.0);
    assert(engine.tempo()==120.0);
    engine.start_transport();
    std::array<float,48000*2> audio{};
    engine.process(audio.data(),48000,2);
    assert(engine.position_frames()==48000);
    assert(engine.position_beats()>1.99 && engine.position_beats()<2.01);
    bool audible=false;
    for(float sample:audio) if(std::fabs(sample)>0.0001f){audible=true;break;}
    assert(audible);

    engine.pause_transport();
    assert(!engine.is_playing());
    assert(engine.position_frames()==48000);
    engine.process(audio.data(),256,2);
    assert(engine.position_frames()==48000);

    engine.set_tempo(60.0);
    assert(engine.tempo()==60.0);
    assert(engine.position_beats()>0.99 && engine.position_beats()<1.01);
    engine.resume_transport();
    engine.process(audio.data(),24000,2);
    assert(engine.position_frames()==72000);
    assert(engine.position_beats()>1.49 && engine.position_beats()<1.51);

    engine.stop_transport();
    assert(!engine.is_playing());
    assert(engine.position_frames()==0);
    engine.start_transport();
    std::array<float,256> replay{};
    engine.process(replay.data(),128,2);
    assert(engine.position_frames()==128);
    engine.set_tempo(500.0);
    assert(engine.tempo()==300.0);
    engine.set_tempo(1.0);
    assert(engine.tempo()==20.0);
    return 0;
}
