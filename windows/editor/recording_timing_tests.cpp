#include "recording_timing.h"
int main(){
    using dxr::windows::quantize_recording_start_beat;
    using dxr::windows::quantize_recording_length_beats;
    if(quantize_recording_start_beat(500,120.0)!=1)return 1;
    if(quantize_recording_start_beat(1000,60.0)!=1)return 2;
    if(quantize_recording_start_beat(500,240.0)!=2)return 3;
    if(quantize_recording_start_beat(1000000,120.0)!=63)return 4;
    if(quantize_recording_length_beats(500,120.0)!=1)return 5;
    if(quantize_recording_length_beats(1000,60.0)!=1)return 6;
    if(quantize_recording_length_beats(1000,120.0)!=2)return 7;
    if(quantize_recording_length_beats(0,120.0)!=1)return 8;
    if(quantize_recording_length_beats(10000000,300.0)!=64)return 9;
    return 0;
}
