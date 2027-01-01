#include "midi_file.h"
#include <algorithm>
#include <array>
#include <cstdint>
#include <vector>
namespace dxr::windows {
namespace {
struct Event { std::uint32_t tick; std::uint8_t status,pitch,velocity; };
void be16(std::vector<std::uint8_t>& b,std::uint16_t v){b.push_back(static_cast<std::uint8_t>(v>>8));b.push_back(static_cast<std::uint8_t>(v));}
void be32(std::vector<std::uint8_t>& b,std::uint32_t v){b.push_back(static_cast<std::uint8_t>(v>>24));b.push_back(static_cast<std::uint8_t>(v>>16));b.push_back(static_cast<std::uint8_t>(v>>8));b.push_back(static_cast<std::uint8_t>(v));}
std::uint16_t read_be16(const std::uint8_t* p){return static_cast<std::uint16_t>((p[0]<<8)|p[1]);}
std::uint32_t read_be32(const std::uint8_t* p){return (static_cast<std::uint32_t>(p[0])<<24)|(static_cast<std::uint32_t>(p[1])<<16)|(static_cast<std::uint32_t>(p[2])<<8)|p[3];}
void write_vlq(std::vector<std::uint8_t>& out,std::uint32_t value){
    std::uint8_t bytes[4];int count=0;bytes[count++]=static_cast<std::uint8_t>(value&0x7f);
    while((value>>=7)!=0)bytes[count++]=static_cast<std::uint8_t>((value&0x7f)|0x80);
    while(count>0)out.push_back(bytes[--count]);
}
bool read_vlq(const std::uint8_t* b,std::size_t end,std::size_t& p,std::uint32_t& value) noexcept{
    value=0;
    for(int i=0;i<4;++i){if(p>=end)return false;const std::uint8_t v=b[p++];value=(value<<7)|(v&0x7f);if((v&0x80)==0)return true;}
    return false;
}
bool parse_track(const std::uint8_t* b,std::size_t begin,std::size_t end,std::uint16_t ppq,ProjectData& out) noexcept{
    std::size_t p=begin;std::uint64_t tick=0;std::uint8_t running=0;
    bool active[16][128]{};std::uint64_t starts[16][128]{};std::uint8_t velocities[16][128]{};
    while(p<end){
        std::uint32_t delta=0;if(!read_vlq(b,end,p,delta))return false;tick+=delta;
        if(p>=end)return false;
        std::uint8_t status=b[p];
        if(status&0x80){++p;if(status>=0x80&&status<=0xef)running=status;}
        else {if(running==0)return false;status=running;}
        if(status==0xff){
            if(p>=end)return false;const std::uint8_t type=b[p++];std::uint32_t length=0;
            if(!read_vlq(b,end,p,length)||length>end-p)return false;
            if(type==0x51&&length==3){
                const std::uint32_t micros=(static_cast<std::uint32_t>(b[p])<<16)|(static_cast<std::uint32_t>(b[p+1])<<8)|b[p+2];
                if(micros>0){const std::uint64_t bpm=60000000000ull/micros;out.bpm_milli=static_cast<std::uint32_t>((std::max)(20000ull,(std::min)(300000ull,bpm)));}
            }
            p+=length;if(type==0x2f)break;continue;
        }
        if(status==0xf0||status==0xf7){std::uint32_t length=0;if(!read_vlq(b,end,p,length)||length>end-p)return false;p+=length;continue;}
        if(status<0x80||status>0xef)return false;
        const std::uint8_t kind=status&0xf0,channel=status&0x0f;
        const int data_count=(kind==0xc0||kind==0xd0)?1:2;
        if(p>=end)return false;const std::uint8_t d1=b[p++];
        std::uint8_t d2=0;if(data_count==2){if(p>=end)return false;d2=b[p++];}
        if((d1&0x80)||(data_count==2&&(d2&0x80)))return false;
        if(kind==0x90&&d2>0){active[channel][d1]=true;starts[channel][d1]=tick;velocities[channel][d1]=d2;}
        else if(kind==0x80||(kind==0x90&&d2==0)){
            if(active[channel][d1]){
                active[channel][d1]=false;
                const int row=72-static_cast<int>(d1);
                if(row>=0&&row<14&&out.note_count<out.notes.size()){
                    const std::uint64_t start_beat=(starts[channel][d1]+ppq/2)/ppq;
                    const std::uint64_t end_beat=(tick+ppq/2)/ppq;
                    if(start_beat<64){
                        const std::uint32_t beat=static_cast<std::uint32_t>(start_beat);
                        const std::uint32_t length=static_cast<std::uint32_t>((std::max)(1ull,end_beat>start_beat?end_beat-start_beat:1ull));
                        out.notes[out.note_count++]={static_cast<std::int32_t>(beat),row,
                            static_cast<std::int32_t>((std::min)(length,64-beat)),velocities[channel][d1]};
                    }
                }
            }
        }
    }
    return true;
}
}
bool encode_standard_midi(const ProjectData& project,std::vector<std::uint8_t>& output){
    if(project.bpm_milli<20000||project.bpm_milli>300000||project.note_count>project.notes.size())return false;
    std::vector<Event> events;events.reserve(project.note_count*2);
    for(std::uint32_t i=0;i<project.note_count;++i){
        const auto& n=project.notes[i];
        if(n.beat<0||n.beat>63||n.key<0||n.key>13||n.length<1||n.length>64-n.beat||n.velocity<1||n.velocity>127)return false;
        const std::uint8_t pitch=static_cast<std::uint8_t>(72-n.key);
        events.push_back({static_cast<std::uint32_t>(n.beat*480),0x90,pitch,static_cast<std::uint8_t>(n.velocity)});
        events.push_back({static_cast<std::uint32_t>((n.beat+n.length)*480),0x80,pitch,0});
    }
    std::sort(events.begin(),events.end(),[](const Event& a,const Event& b){if(a.tick!=b.tick)return a.tick<b.tick;return a.status<b.status;});
    std::vector<std::uint8_t> track;
    const std::uint32_t micros=60000000000ull/project.bpm_milli;
    track.insert(track.end(),{0x00,0xff,0x51,0x03,static_cast<std::uint8_t>(micros>>16),static_cast<std::uint8_t>(micros>>8),static_cast<std::uint8_t>(micros)});
    std::uint32_t previous=0;
    for(const auto& e:events){write_vlq(track,e.tick-previous);track.push_back(e.status);track.push_back(e.pitch);track.push_back(e.velocity);previous=e.tick;}
    track.insert(track.end(),{0x00,0xff,0x2f,0x00});
    std::vector<std::uint8_t> file;
    file.insert(file.end(),{'M','T','h','d'});be32(file,6);be16(file,0);be16(file,1);be16(file,480);
    file.insert(file.end(),{'M','T','r','k'});be32(file,static_cast<std::uint32_t>(track.size()));
    file.insert(file.end(),track.begin(),track.end());output.swap(file);return true;
}
bool decode_standard_midi(const std::uint8_t* b,std::size_t size,ProjectData& output) noexcept{
    if(!b||size<14||b[0]!='M'||b[1]!='T'||b[2]!='h'||b[3]!='d')return false;
    const std::uint32_t header_len=read_be32(b+4);
    if(header_len<6||header_len>size-8)return false;
    const std::uint16_t format=read_be16(b+8),tracks=read_be16(b+10),division=read_be16(b+12);
    if(format>1||tracks==0||tracks>256||division==0||(division&0x8000))return false;
    ProjectData decoded{};decoded.bpm_milli=120000;
    std::size_t p=8+header_len;std::uint16_t parsed=0;
    while(p+8<=size&&parsed<tracks){
        const std::uint32_t length=read_be32(b+p+4);
        if(length>size-(p+8))return false;
        if(b[p]=='M'&&b[p+1]=='T'&&b[p+2]=='r'&&b[p+3]=='k'){
            if(!parse_track(b,p+8,p+8+length,division,decoded))return false;
            ++parsed;
        }
        p+=8+length;
    }
    if(parsed!=tracks)return false;
    output=decoded;return true;
}
} // namespace dxr::windows
