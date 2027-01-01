#include "midi_playback_engine.h"

#include <algorithm>
#include <cmath>

namespace dxr::windows {
namespace { constexpr float kTau=6.28318530718f; }

void MidiPlaybackEngine::note_on(int note, int velocity) noexcept {
    const unsigned head=write_.load(std::memory_order_relaxed);
    const unsigned next=(head+1u)%static_cast<unsigned>(events_.size());
    if(next==read_.load(std::memory_order_acquire)) return;
    events_[head]=Event{note,(std::max)(1,(std::min)(127,velocity)),true};
    write_.store(next,std::memory_order_release);
}
void MidiPlaybackEngine::note_off(int note) noexcept {
    const unsigned head=write_.load(std::memory_order_relaxed);
    const unsigned next=(head+1u)%static_cast<unsigned>(events_.size());
    if(next==read_.load(std::memory_order_acquire)) return;
    events_[head]=Event{note,0,false};
    write_.store(next,std::memory_order_release);
}
void MidiPlaybackEngine::set_sequence(const PlaybackNote* notes,std::size_t count,double bpm) noexcept {
    const std::size_t bounded=(std::min)(count,sequence_.size());
    for(std::size_t i=0;i<bounded;++i) {
        sequence_[i].beat.store((std::max)(0,notes[i].beat),std::memory_order_relaxed);
        sequence_[i].key.store((std::max)(0,(std::min)(127,notes[i].key)),std::memory_order_relaxed);
        sequence_[i].length.store((std::max)(1,notes[i].length),std::memory_order_relaxed);
        sequence_[i].velocity.store((std::max)(1,(std::min)(127,notes[i].velocity)),std::memory_order_relaxed);
    }
    sequence_count_.store(bounded,std::memory_order_release);
    set_tempo(bpm);
    stop_transport();
}
void MidiPlaybackEngine::set_tempo(double bpm) noexcept {
    const double bounded=(std::max)(20.0,(std::min)(300.0,bpm));
    bpm_milli_.store(static_cast<std::uint32_t>(bounded*1000.0+0.5),std::memory_order_release);
}
double MidiPlaybackEngine::tempo() const noexcept { return static_cast<double>(bpm_milli_.load(std::memory_order_acquire))/1000.0; }
void MidiPlaybackEngine::set_metronome_enabled(bool enabled) noexcept { metronome_enabled_.store(enabled,std::memory_order_release); }
bool MidiPlaybackEngine::metronome_enabled() const noexcept { return metronome_enabled_.load(std::memory_order_acquire); }
void MidiPlaybackEngine::start_transport() noexcept {
    transport_generation_.fetch_add(1,std::memory_order_acq_rel);
    position_frames_.store(0,std::memory_order_release);
    transport_playing_.store(true,std::memory_order_release);
}
void MidiPlaybackEngine::pause_transport() noexcept {
    transport_generation_.fetch_add(1,std::memory_order_acq_rel);
    transport_playing_.store(false,std::memory_order_release);
}
void MidiPlaybackEngine::resume_transport() noexcept {
    transport_generation_.fetch_add(1,std::memory_order_acq_rel);
    transport_playing_.store(true,std::memory_order_release);
}
void MidiPlaybackEngine::stop_transport() noexcept {
    transport_generation_.fetch_add(1,std::memory_order_acq_rel);
    transport_playing_.store(false,std::memory_order_release);
    position_frames_.store(0,std::memory_order_release);
}
bool MidiPlaybackEngine::is_playing() const noexcept { return transport_playing_.load(std::memory_order_acquire); }
std::uint64_t MidiPlaybackEngine::position_frames() const noexcept { return position_frames_.load(std::memory_order_acquire); }
double MidiPlaybackEngine::position_beats() const noexcept {
    const double frames_per_beat=static_cast<double>(sample_rate_.load(std::memory_order_relaxed))*60.0/tempo();
    return frames_per_beat>0.0?static_cast<double>(position_frames())/frames_per_beat:0.0;
}
double MidiPlaybackEngine::position_seconds() const noexcept {
    const std::uint32_t rate=sample_rate_.load(std::memory_order_relaxed);
    return rate?static_cast<double>(position_frames())/rate:0.0;
}
void MidiPlaybackEngine::configure_output_format(std::uint32_t rate,std::uint16_t) noexcept {
    sample_rate_.store(rate?rate:48000,std::memory_order_relaxed);
}
void MidiPlaybackEngine::trigger_note(int note, int velocity) noexcept {
    Voice* target=nullptr;
    for(auto& v:voices_) if(v.active&&v.note==note){target=&v;break;}
    if(!target) for(auto& v:voices_) if(!v.active){target=&v;break;}
    if(!target) target=&voices_[0];
    const float rate=static_cast<float>(sample_rate_.load(std::memory_order_relaxed));
    const float hz=440.0f*std::pow(2.0f,static_cast<float>(note-69)/12.0f);
    const float gain=0.16f*static_cast<float>((std::max)(1,(std::min)(127,velocity)))/127.0f;
    *target=Voice{note,0.0f,kTau*hz/rate,gain,true,false};
}
void MidiPlaybackEngine::release_note(int note) noexcept {
    for(auto& v:voices_) if(v.active&&v.note==note)v.releasing=true;
}
void MidiPlaybackEngine::consume_live_events() noexcept {
    for(;;) {
        const unsigned tail=read_.load(std::memory_order_relaxed);
        if(tail==write_.load(std::memory_order_acquire)) break;
        const Event event=events_[tail];
        read_.store((tail+1u)%static_cast<unsigned>(events_.size()),std::memory_order_release);
        if(event.on) trigger_note(event.note,event.velocity); else release_note(event.note);
    }
}
void MidiPlaybackEngine::process(float* output,std::size_t frames,std::uint16_t channels) noexcept {
    if(!output||channels==0) return;
    const std::uint32_t rate=sample_rate_.load(std::memory_order_relaxed);
    const std::uint64_t generation=transport_generation_.load(std::memory_order_acquire);
    const bool playing=transport_playing_.load(std::memory_order_acquire);
    std::uint64_t cursor=position_frames_.load(std::memory_order_relaxed);
    const double frames_per_beat=static_cast<double>(rate)*60.0/tempo();
    const std::size_t count=sequence_count_.load(std::memory_order_acquire);
    for(std::size_t frame=0;frame<frames;++frame) {
        consume_live_events();
        if(playing) {
            if(metronome_enabled_.load(std::memory_order_relaxed)) {
                const std::uint64_t beat_index=static_cast<std::uint64_t>(static_cast<double>(cursor)/frames_per_beat);
                const std::uint64_t beat_frame=static_cast<std::uint64_t>(std::floor(beat_index*frames_per_beat+0.5));
                if(cursor==beat_frame) {
                    metronome_phase_=0.0f;
                    metronome_total_=(std::max)(1u,rate/40u);
                    metronome_remaining_=metronome_total_;
                    const float frequency=(beat_index%4u)==0u?2200.0f:1600.0f;
                    metronome_step_=kTau*frequency/static_cast<float>(rate);
                }
            }
            for(std::size_t i=0;i<count;++i) {
                const int beat=sequence_[i].beat.load(std::memory_order_relaxed);
                const int key=sequence_[i].key.load(std::memory_order_relaxed);
                const int length=(std::max)(1,sequence_[i].length.load(std::memory_order_relaxed));
                const int velocity=sequence_[i].velocity.load(std::memory_order_relaxed);
                const std::uint64_t begin=static_cast<std::uint64_t>(beat*frames_per_beat);
                const std::uint64_t end=static_cast<std::uint64_t>((beat+length)*frames_per_beat);
                if(cursor==begin) trigger_note(key,velocity);
                if(cursor==end) release_note(key);
            }
            ++cursor;
        }
        float mix=0.0f;
        if(!metronome_enabled_.load(std::memory_order_relaxed)) metronome_remaining_=0;
        if(metronome_remaining_>0&&metronome_total_>0) {
            const float envelope=static_cast<float>(metronome_remaining_)/static_cast<float>(metronome_total_);
            mix+=std::sin(metronome_phase_)*0.22f*envelope;
            metronome_phase_+=metronome_step_;
            if(metronome_phase_>=kTau)metronome_phase_-=kTau;
            --metronome_remaining_;
        }
        for(auto& voice:voices_) {
            if(!voice.active) continue;
            mix+=std::sin(voice.phase)*voice.gain;
            voice.phase+=voice.step;
            if(voice.phase>=kTau) voice.phase-=kTau;
            if(voice.releasing) {
                voice.gain-=1.0f/(static_cast<float>(rate)*0.08f);
                if(voice.gain<=0.0f) voice=Voice{};
            }
        }
        mix=(std::max)(-0.85f,(std::min)(mix,0.85f));
        for(std::uint16_t c=0;c<channels;++c) output[frame*channels+c]=mix;
    }
    if(playing && generation==transport_generation_.load(std::memory_order_acquire) &&
       transport_playing_.load(std::memory_order_acquire))
        position_frames_.store(cursor,std::memory_order_release);
}
} // namespace dxr::windows
