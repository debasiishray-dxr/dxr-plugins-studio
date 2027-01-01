#include "midi_playback_engine.h"

#include <algorithm>
#include <cmath>

namespace dxr::windows {
namespace { constexpr float kTau=6.28318530718f; }

void MidiPlaybackEngine::note_on(int note) noexcept {
    const unsigned head=write_.load(std::memory_order_relaxed);
    const unsigned next=(head+1u)%static_cast<unsigned>(events_.size());
    if(next==read_.load(std::memory_order_acquire)) return;
    events_[head]=Event{note,true};
    write_.store(next,std::memory_order_release);
}
void MidiPlaybackEngine::note_off(int note) noexcept {
    const unsigned head=write_.load(std::memory_order_relaxed);
    const unsigned next=(head+1u)%static_cast<unsigned>(events_.size());
    if(next==read_.load(std::memory_order_acquire)) return;
    events_[head]=Event{note,false};
    write_.store(next,std::memory_order_release);
}
void MidiPlaybackEngine::set_sequence(const PlaybackNote* notes,std::size_t count,double bpm) noexcept {
    if(transport_playing_.load(std::memory_order_acquire)) return;
    sequence_count_=(std::min)(count,sequence_.size());
    for(std::size_t i=0;i<sequence_count_;++i) sequence_[i]=notes[i];
    bpm_=(std::max)(20.0,(std::min)(300.0,bpm));
    position_frames_.store(0,std::memory_order_release);
}
void MidiPlaybackEngine::start_transport() noexcept { position_frames_.store(0,std::memory_order_release);transport_playing_.store(true,std::memory_order_release); }
void MidiPlaybackEngine::stop_transport() noexcept { transport_playing_.store(false,std::memory_order_release);position_frames_.store(0,std::memory_order_release); }
std::uint64_t MidiPlaybackEngine::position_frames() const noexcept { return position_frames_.load(std::memory_order_acquire); }
void MidiPlaybackEngine::configure_output_format(std::uint32_t rate,std::uint16_t) noexcept { sample_rate_.store(rate?rate:48000,std::memory_order_relaxed); }
void MidiPlaybackEngine::trigger_note(int note) noexcept {
    Voice* target=nullptr;
    for(auto& v:voices_) if(v.active&&v.note==note){target=&v;break;}
    if(!target) for(auto& v:voices_) if(!v.active){target=&v;break;}
    if(!target) target=&voices_[0];
    const float rate=static_cast<float>(sample_rate_.load(std::memory_order_relaxed));
    const float hz=440.0f*std::pow(2.0f,static_cast<float>(note-69)/12.0f);
    *target=Voice{note,0.0f,kTau*hz/rate,0.16f,true,false};
}
void MidiPlaybackEngine::release_note(int note) noexcept { for(auto& v:voices_) if(v.active&&v.note==note)v.releasing=true; }
void MidiPlaybackEngine::consume_live_events() noexcept {
    for(;;){const unsigned tail=read_.load(std::memory_order_relaxed);if(tail==write_.load(std::memory_order_acquire))break;
        const Event event=events_[tail];read_.store((tail+1u)%static_cast<unsigned>(events_.size()),std::memory_order_release);
        if(event.on)trigger_note(event.note);else release_note(event.note);
    }
}
void MidiPlaybackEngine::process(float* output,std::size_t frames,std::uint16_t channels) noexcept {
    if(!output||channels==0)return;
    const std::uint32_t rate=sample_rate_.load(std::memory_order_relaxed);
    const bool playing=transport_playing_.load(std::memory_order_acquire);
    std::uint64_t cursor=position_frames_.load(std::memory_order_relaxed);
    const double frames_per_beat=static_cast<double>(rate)*60.0/bpm_;
    for(std::size_t frame=0;frame<frames;++frame){
        consume_live_events();
        if(playing){
            for(std::size_t i=0;i<sequence_count_;++i){
                const std::uint64_t begin=static_cast<std::uint64_t>((std::max)(0,sequence_[i].beat)*frames_per_beat);
                const std::uint64_t end=static_cast<std::uint64_t>((std::max)(0,sequence_[i].beat+sequence_[i].length)*frames_per_beat);
                if(cursor==begin)trigger_note(sequence_[i].key);
                if(cursor==end)release_note(sequence_[i].key);
            }
            ++cursor;
        }
        float mix=0.0f;
        for(auto& voice:voices_){if(!voice.active)continue;mix+=std::sin(voice.phase)*voice.gain;voice.phase+=voice.step;if(voice.phase>=kTau)voice.phase-=kTau;
            if(voice.releasing){voice.gain-=1.0f/(static_cast<float>(rate)*0.08f);if(voice.gain<=0.0f)voice=Voice{};}
        }
        mix=(std::max)(-0.85f,(std::min)(mix,0.85f));
        for(std::uint16_t c=0;c<channels;++c)output[frame*channels+c]=mix;
    }
    if(playing)position_frames_.store(cursor,std::memory_order_release);
}
} // namespace dxr::windows
