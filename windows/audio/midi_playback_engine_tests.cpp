#include "midi_playback_engine.h"
#include <array>
#include <cassert>
#include <cmath>
#include <algorithm>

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

    dxr::windows::MidiPlaybackEngine click;
    click.configure_output_format(48000,1);
    click.set_metronome_enabled(true);
    if(!click.metronome_enabled()) return 10;
    click.start_transport();
    std::array<float,2048> click_audio{};
    click.process(click_audio.data(),2048,1);
    bool click_audible=false;
    for(float v:click_audio) if(std::fabs(v)>0.0001f){click_audible=true;break;}
    if(!click_audible) return 11;
    click.set_metronome_enabled(false);
    if(click.metronome_enabled()) return 12;

    dxr::windows::MidiPlaybackEngine soft, loud;
    soft.configure_output_format(48000,1);
    loud.configure_output_format(48000,1);
    const dxr::windows::PlaybackNote soft_note[]={{0,60,1,32}};
    const dxr::windows::PlaybackNote loud_note[]={{0,60,1,127}};
    soft.set_sequence(soft_note,1,120.0);
    loud.set_sequence(loud_note,1,120.0);
    soft.start_transport();
    loud.start_transport();
    std::array<float,256> soft_audio{}, loud_audio{};
    soft.process(soft_audio.data(),256,1);
    loud.process(loud_audio.data(),256,1);
    float soft_peak=0.0f, loud_peak=0.0f;
    for(float v:soft_audio) soft_peak=(std::max)(soft_peak,std::fabs(v));
    for(float v:loud_audio) loud_peak=(std::max)(loud_peak,std::fabs(v));
    assert(loud_peak>soft_peak*3.0f);
    return 0;
}
