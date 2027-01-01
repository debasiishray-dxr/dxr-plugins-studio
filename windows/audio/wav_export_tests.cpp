#include "wav_export.h"
#include <cstdint>
#include <vector>
int main(){
    dxr::windows::ProjectData p{};p.bpm_milli=120000;p.note_count=1;p.notes[0]={0,0,1,100};
    std::vector<std::uint8_t> wav;
    if(!dxr::windows::render_project_wav(p,wav))return 1;
    if(wav.size()<44||wav[0]!='R'||wav[1]!='I'||wav[2]!='F'||wav[3]!='F')return 2;
    if(wav[8]!='W'||wav[9]!='A'||wav[10]!='V'||wav[11]!='E')return 3;
    if(wav[20]!=1||wav[22]!=2||wav[34]!=16)return 4;
    bool audible=false;for(std::size_t i=44;i<wav.size();++i)if(wav[i]!=0){audible=true;break;}
    if(!audible)return 5;
    p.bpm_milli=1000;if(dxr::windows::render_project_wav(p,wav))return 6;
    return 0;
}
