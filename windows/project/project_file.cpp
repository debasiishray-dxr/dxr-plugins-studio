#include "project_file.h"
namespace dxr::windows {
namespace {
constexpr std::uint8_t kMagic[8]={'D','X','R','P','R','J','1',0};
constexpr std::uint32_t kVersion=1;
void append_u32(std::vector<std::uint8_t>& out,std::uint32_t v) {
    out.push_back(static_cast<std::uint8_t>(v));
    out.push_back(static_cast<std::uint8_t>(v>>8));
    out.push_back(static_cast<std::uint8_t>(v>>16));
    out.push_back(static_cast<std::uint8_t>(v>>24));
}
bool read_u32(const std::uint8_t* b,std::size_t n,std::size_t& p,std::uint32_t& v) noexcept {
    if(p>n||n-p<4)return false;
    v=static_cast<std::uint32_t>(b[p])|(static_cast<std::uint32_t>(b[p+1])<<8)|
      (static_cast<std::uint32_t>(b[p+2])<<16)|(static_cast<std::uint32_t>(b[p+3])<<24);
    p+=4; return true;
}
}
bool encode_project(const ProjectData& p,std::vector<std::uint8_t>& output) {
    if(p.bpm_milli<20000||p.bpm_milli>300000||p.note_count>p.notes.size())return false;
    std::vector<std::uint8_t> out;
    out.reserve(20+static_cast<std::size_t>(p.note_count)*16);
    out.insert(out.end(),kMagic,kMagic+8);
    append_u32(out,kVersion);append_u32(out,p.bpm_milli);append_u32(out,p.note_count);
    for(std::uint32_t i=0;i<p.note_count;++i) {
        const auto& n=p.notes[i];
        if(n.beat<0||n.beat>63||n.key<0||n.key>13||n.length<1||n.length>64-n.beat||n.velocity<1||n.velocity>127)return false;
        append_u32(out,static_cast<std::uint32_t>(n.beat));
        append_u32(out,static_cast<std::uint32_t>(n.key));
        append_u32(out,static_cast<std::uint32_t>(n.length));
        append_u32(out,static_cast<std::uint32_t>(n.velocity));
    }
    output.swap(out);return true;
}
bool decode_project(const std::uint8_t* b,std::size_t size,ProjectData& output) noexcept {
    if(!b||size<20)return false;
    for(std::size_t i=0;i<8;++i)if(b[i]!=kMagic[i])return false;
    std::size_t pos=8;std::uint32_t version=0,bpm=0,count=0;
    if(!read_u32(b,size,pos,version)||!read_u32(b,size,pos,bpm)||!read_u32(b,size,pos,count))return false;
    if(version!=kVersion||bpm<20000||bpm>300000||count>output.notes.size()||
       size-pos!=static_cast<std::size_t>(count)*16)return false;
    ProjectData decoded{};decoded.bpm_milli=bpm;decoded.note_count=count;
    for(std::uint32_t i=0;i<count;++i) {
        std::uint32_t beat=0,key=0,length=0,velocity=0;
        if(!read_u32(b,size,pos,beat)||!read_u32(b,size,pos,key)||!read_u32(b,size,pos,length)||!read_u32(b,size,pos,velocity))return false;
        if(beat>63||key>13||length<1||length>64-beat||velocity<1||velocity>127)return false;
        decoded.notes[i]={static_cast<std::int32_t>(beat),static_cast<std::int32_t>(key),
                          static_cast<std::int32_t>(length),static_cast<std::int32_t>(velocity)};
    }
    output=decoded;return true;
}
} // namespace dxr::windows
