#include "project_file.h"
#include <cassert>
#include <vector>
int main() {
    dxr::windows::ProjectData src{};
    src.bpm_milli=127500;src.note_count=2;
    src.notes[0]={0,4,2,120};src.notes[1]={15,9,4,48};
    std::vector<std::uint8_t> bytes;
    const bool encoded=dxr::windows::encode_project(src,bytes);
    assert(encoded);
    if(!encoded) return 1;
    dxr::windows::ProjectData dst{};
    const bool decoded_ok=dxr::windows::decode_project(bytes.data(),bytes.size(),dst);
    assert(decoded_ok);
    if(!decoded_ok) return 2;
    assert(dst.bpm_milli==127500&&dst.note_count==2);
    assert(dst.notes[0].beat==0&&dst.notes[0].key==4&&dst.notes[0].length==2&&dst.notes[0].velocity==120);
    assert(dst.notes[1].beat==15&&dst.notes[1].key==9&&dst.notes[1].length==4&&dst.notes[1].velocity==48);
    const bool truncated_ok=dxr::windows::decode_project(bytes.data(),bytes.size()-1,dst);
    assert(!truncated_ok);
    bytes[0]='X';
    const bool bad_magic_ok=dxr::windows::decode_project(bytes.data(),bytes.size(),dst);
    assert(!bad_magic_ok);
    src.notes[0].velocity=0;
    const bool bad_note_ok=dxr::windows::encode_project(src,bytes);
    assert(!bad_note_ok);
    src.notes[0].velocity=100;src.bpm_milli=5000;
    const bool bad_tempo_ok=dxr::windows::encode_project(src,bytes);
    assert(!bad_tempo_ok);
    return 0;
}
