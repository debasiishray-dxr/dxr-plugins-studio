#include "midi_file.h"
#include <vector>
int main(){
    dxr::windows::ProjectData src{};src.bpm_milli=128000;src.note_count=3;
    src.notes[0]={0,0,1,127};src.notes[1]={4,5,2,64};src.notes[2]={12,13,4,32};
    std::vector<std::uint8_t> bytes;
    if(!dxr::windows::encode_standard_midi(src,bytes))return 1;
    if(bytes.size()<22||bytes[0]!='M'||bytes[1]!='T'||bytes[2]!='h'||bytes[3]!='d')return 2;
    dxr::windows::ProjectData decoded{};
    if(!dxr::windows::decode_standard_midi(bytes.data(),bytes.size(),decoded))return 3;
    if(decoded.bpm_milli<127000||decoded.bpm_milli>129000||decoded.note_count!=3)return 4;
    if(decoded.notes[0].beat!=0||decoded.notes[0].key!=0||decoded.notes[0].velocity!=127)return 5;
    if(decoded.notes[1].beat!=4||decoded.notes[1].key!=5||decoded.notes[1].length!=2||decoded.notes[1].velocity!=64)return 6;
    if(decoded.notes[2].beat!=12||decoded.notes[2].key!=13||decoded.notes[2].length!=4||decoded.notes[2].velocity!=32)return 7;
    if(dxr::windows::decode_standard_midi(bytes.data(),bytes.size()-1,decoded))return 8;
    bytes[0]='X';if(dxr::windows::decode_standard_midi(bytes.data(),bytes.size(),decoded))return 9;
    return 0;
}
