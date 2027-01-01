#include "project_file.h"
#include <vector>
int main() {
    dxr::windows::ProjectData src{};
    src.bpm_milli=127500;src.note_count=2;
    src.notes[0]={0,4,2,120};src.notes[1]={15,9,4,48};
    std::vector<std::uint8_t> bytes;
    if(!dxr::windows::encode_project(src,bytes)) return 1;
    dxr::windows::ProjectData dst{};
    if(!dxr::windows::decode_project(bytes.data(),bytes.size(),dst)) return 2;
    if(dst.bpm_milli!=127500||dst.note_count!=2) return 3;
    if(dst.notes[0].beat!=0||dst.notes[0].key!=4||dst.notes[0].length!=2||dst.notes[0].velocity!=120) return 4;
    if(dst.notes[1].beat!=15||dst.notes[1].key!=9||dst.notes[1].length!=4||dst.notes[1].velocity!=48) return 5;
    if(dxr::windows::decode_project(bytes.data(),bytes.size()-1,dst)) return 6;
    bytes[0]='X';
    if(dxr::windows::decode_project(bytes.data(),bytes.size(),dst)) return 7;
    src.notes[0].velocity=0;
    if(dxr::windows::encode_project(src,bytes)) return 8;
    src.notes[0].velocity=100;src.bpm_milli=5000;
    if(dxr::windows::encode_project(src,bytes)) return 9;
    return 0;
}
