#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>

#include "wasapi_audio_backend.h"
#include "midi_playback_engine.h"
#include "project_file.h"
#include "midi_file.h"
#include "wav_export.h"
#include "recording_timing.h"
#include <commdlg.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <array>
#include <string>
#include <fstream>
#include <vector>

namespace {

constexpr wchar_t kWindowClass[] = L"DXRPluginStudioWindow";
constexpr wchar_t kWindowTitle[] = L"DXR Plugin Studio";

struct Track {
    const wchar_t* name;
    COLORREF color;
    bool muted;
    bool solo;
};

struct MidiNote {
    int beat;
    int key;
    int length;
    int velocity = 100;
};

enum class NoteDragMode { None, Move, Resize, Velocity };

struct EditSnapshot {
    std::array<MidiNote,128> notes{};
    int note_count=0;
    int selected_note=-1;
};

enum class View { Arrangement, Mixer, PianoRoll };
enum class Theme { DxrDark, Light, Midnight };
enum class Accent { Mint, Blue, Purple, Amber };
enum class ConsoleLevel { Info, Warning, Error };
enum class ConsoleFilter { All, Info, Warning, Error };
struct ConsoleEntry { wchar_t message[112]{}; ConsoleLevel level=ConsoleLevel::Info; };

struct AppState {
    View view = View::Arrangement;
    Theme theme = Theme::DxrDark;
    Accent accent = Accent::Mint;
    ConsoleFilter console_filter = ConsoleFilter::All;
    bool console_visible = true;
    std::array<ConsoleEntry, 32> console{};
    int console_count = 0;
    bool playing = false;
    bool recording = false;
    double bpm = 120.0;
    bool metronome = false;
    bool count_in_enabled = false;
    bool count_in_active = false;
    double recording_origin_beat = 0.0;
    int octave_shift = 0;
    ULONGLONG recording_start_ms = 0;
    std::array<int, 256> held_notes{};
    std::array<ULONGLONG, 256> held_start_ms{};
    std::array<int, 256> held_start_beats{};
    std::array<double, 256> held_start_bpm{};
    AppState() { held_notes.fill(-1); }
    int selected_track = 0;
    int selected_browser_item = 0;
    wchar_t project_name[64] = L"Untitled Project";
    int track_count = 4;
    std::array<MidiNote, 128> midi_notes{};
    int midi_note_count = 0;
    int selected_note = -1;
    NoteDragMode note_drag_mode = NoteDragMode::None;
    int drag_start_x = 0;
    int drag_start_y = 0;
    int drag_original_beat = 0;
    int drag_original_key = 0;
    int drag_original_length = 1;
    int drag_original_velocity = 100;
    std::array<EditSnapshot,32> undo_stack{};
    std::array<EditSnapshot,32> redo_stack{};
    int undo_count=0;
    int redo_count=0;
    std::array<Track, 8> tracks{{
        {L"Audio 01", RGB(66, 164, 190), false, false},
        {L"MIDI 01", RGB(151, 112, 218), false, false},
        {L"Synth 01", RGB(72, 177, 133), false, false},
        {L"Drums", RGB(213, 151, 74), false, false},
        {L"Audio 02", RGB(66, 164, 190), false, false},
        {L"MIDI 02", RGB(151, 112, 218), false, false},
        {L"Synth 02", RGB(72, 177, 133), false, false},
        {L"FX Bus", RGB(190, 104, 125), false, false}
    }};
};

AppState g_state;

EditSnapshot capture_edit() {
    EditSnapshot snapshot{};
    snapshot.notes=g_state.midi_notes;
    snapshot.note_count=g_state.midi_note_count;
    snapshot.selected_note=g_state.selected_note;
    return snapshot;
}
void push_history(std::array<EditSnapshot,32>& stack,int& count,const EditSnapshot& snapshot) {
    if(count==static_cast<int>(stack.size())) {
        for(int i=1;i<count;++i) stack[i-1]=stack[i];
        --count;
    }
    stack[count++]=snapshot;
}
void push_undo() {
    push_history(g_state.undo_stack,g_state.undo_count,capture_edit());
    g_state.redo_count=0;
}
void restore_edit(const EditSnapshot& snapshot) {
    g_state.midi_notes=snapshot.notes;
    g_state.midi_note_count=snapshot.note_count;
    g_state.selected_note=snapshot.selected_note>=0&&snapshot.selected_note<snapshot.note_count
        ?snapshot.selected_note:-1;
}
void clear_edit_history() { g_state.undo_count=0;g_state.redo_count=0; }
void undo_edit(HWND window) {
    if(g_state.undo_count==0)return;
    push_history(g_state.redo_stack,g_state.redo_count,capture_edit());
    restore_edit(g_state.undo_stack[--g_state.undo_count]);
    InvalidateRect(window,nullptr,TRUE);
}
void redo_edit(HWND window) {
    if(g_state.redo_count==0)return;
    push_history(g_state.undo_stack,g_state.undo_count,capture_edit());
    restore_edit(g_state.redo_stack[--g_state.redo_count]);
    InvalidateRect(window,nullptr,TRUE);
}

int qwerty_to_midi(WPARAM key,int octave_shift) noexcept{
    int n=-1;
    switch(key){
    case 'Z':n=0;break;case 'S':n=1;break;case 'X':n=2;break;case 'D':n=3;break;
    case 'C':n=4;break;case 'V':n=5;break;case 'G':n=6;break;case 'B':n=7;break;
    case 'H':n=8;break;case 'N':n=9;break;case 'J':n=10;break;case 'M':n=11;break;
    case 'Q':n=12;break;case '2':n=13;break;case 'W':n=14;break;case '3':n=15;break;
    case 'E':n=16;break;case 'R':n=17;break;case '5':n=18;break;case 'T':n=19;break;
    case '6':n=20;break;case 'Y':n=21;break;case '7':n=22;break;case 'U':n=23;break;
    default:return -1;}
    return (std::max)(0,(std::min)(127,60+octave_shift*12+n));
}

dxr::windows::MidiPlaybackEngine g_midi_engine;
dxr::windows::WasapiAudioBackend g_audio_backend(&g_midi_engine);
bool g_audio_ready = false;
std::array<dxr::core::AudioDeviceInfo,16> g_audio_devices{};
std::uint32_t g_audio_device_count=0;
std::uint32_t g_audio_device_index=0;
wchar_t g_audio_device_label[64]=L"Default Audio";

void console_log(ConsoleLevel level, const wchar_t* message) {
    if (g_state.console_count == static_cast<int>(g_state.console.size())) {
        for (int i = 1; i < g_state.console_count; ++i) g_state.console[i - 1] = g_state.console[i];
        --g_state.console_count;
    }
    ConsoleEntry& entry=g_state.console[g_state.console_count++];
    entry.level=level;
    lstrcpynW(entry.message,message,112);
}
void console_log(const wchar_t* message) { console_log(ConsoleLevel::Info,message); }

COLORREF accent_color() {
    switch(g_state.accent) {
    case Accent::Blue: return RGB(75,155,245);
    case Accent::Purple: return RGB(166,112,235);
    case Accent::Amber: return RGB(235,166,65);
    default: return RGB(75,205,165);
    }
}
const wchar_t* accent_name() {
    switch(g_state.accent) {
    case Accent::Blue:return L"BLUE";
    case Accent::Purple:return L"PURPLE";
    case Accent::Amber:return L"AMBER";
    default:return L"MINT";
    }
}
void ui_preferences_path(wchar_t* path, DWORD capacity) {
    DWORD n=GetModuleFileNameW(nullptr,path,capacity);
    if(n==0||n>=capacity) { lstrcpynW(path,L"DXRPluginStudio.ini",capacity); return; }
    wchar_t* slash=wcsrchr(path,L'\\');
    if(slash) *(slash+1)=L'\0';
    else path[0]=L'\0';
    lstrcatW(path,L"DXRPluginStudio.ini");
}
void load_ui_preferences() {
    wchar_t path[MAX_PATH]{};ui_preferences_path(path,MAX_PATH);
    g_state.theme=static_cast<Theme>((std::min)(2,(int)GetPrivateProfileIntW(L"UI",L"Theme",0,path)));
    g_state.accent=static_cast<Accent>((std::min)(3,(int)GetPrivateProfileIntW(L"UI",L"Accent",0,path)));
    g_state.console_filter=static_cast<ConsoleFilter>((std::min)(3,(int)GetPrivateProfileIntW(L"UI",L"ConsoleFilter",0,path)));
    g_state.console_visible=GetPrivateProfileIntW(L"UI",L"ConsoleVisible",1,path)!=0;
}
void save_ui_preferences() {
    wchar_t path[MAX_PATH]{},value[16]{};ui_preferences_path(path,MAX_PATH);
    wsprintfW(value,L"%d",(int)g_state.theme);WritePrivateProfileStringW(L"UI",L"Theme",value,path);
    wsprintfW(value,L"%d",(int)g_state.accent);WritePrivateProfileStringW(L"UI",L"Accent",value,path);
    wsprintfW(value,L"%d",(int)g_state.console_filter);WritePrivateProfileStringW(L"UI",L"ConsoleFilter",value,path);
    wsprintfW(value,L"%d",g_state.console_visible?1:0);WritePrivateProfileStringW(L"UI",L"ConsoleVisible",value,path);
}
COLORREF C(int r, int g, int b) {
    if (g_state.theme == Theme::DxrDark) return RGB(r, g, b);
    const int brightness = (r * 30 + g * 59 + b * 11) / 100;
    const int saturation = (std::max)({r, g, b}) - (std::min)({r, g, b});
    if (g_state.theme == Theme::Light) {
        if (brightness < 85 && saturation < 90) return RGB(238, 241, 245);
        if (brightness > 205 && saturation < 90) return RGB(48, 55, 66);
        if (brightness < 65) return RGB(222, 227, 234);
    } else {
        if (brightness < 85 && saturation < 90) return RGB(12, 15, 23);
        if (brightness > 205 && saturation < 90) return RGB(232, 238, 248);
        if (brightness < 65) return RGB(25, 31, 43);
    }
    return RGB(r, g, b);
}

void Fill(HDC dc, const RECT& r, COLORREF color) {
    HBRUSH brush = CreateSolidBrush(color);
    FillRect(dc, &r, brush);
    DeleteObject(brush);
}

void Text(HDC dc, const wchar_t* value, int x, int y, COLORREF color,
          int size = 12, bool bold = false) {
    HFONT font = CreateFontW(-size, 0, 0, 0, bold ? FW_SEMIBOLD : FW_NORMAL,
        FALSE, FALSE, FALSE, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS,
        CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH | FF_DONTCARE,
        L"Segoe UI");
    HFONT old = static_cast<HFONT>(SelectObject(dc, font));
    SetTextColor(dc, color);
    SetBkMode(dc, TRANSPARENT);
    TextOutW(dc, x, y, value, lstrlenW(value));
    SelectObject(dc, old);
    DeleteObject(font);
}

void Panel(HDC dc, int x, int y, int w, int h, COLORREF color) {
    RECT r{x, y, x + w, y + h};
    Fill(dc, r, color);
}

void Stroke(HDC dc, int x1, int y1, int x2, int y2, COLORREF color) {
    HPEN pen = CreatePen(PS_SOLID, 1, color);
    HPEN old = static_cast<HPEN>(SelectObject(dc, pen));
    MoveToEx(dc, x1, y1, nullptr);
    LineTo(dc, x2, y2);
    SelectObject(dc, old);
    DeleteObject(pen);
}

void Button(HDC dc, int x, int y, int w, int h, const wchar_t* label,
            bool active = false) {
    Panel(dc, x, y, w, h, active ? accent_color() : C(48, 54, 65));
    Text(dc, label, x + 10, y + 6, active ? C(235, 255, 250) : C(205, 211, 220), 12, true);
}

void DrawHeader(HDC dc, int width) {
    Panel(dc, 0, 0, width, 48, C(25, 29, 36));
    Panel(dc, 0, 47, width, 1, C(53, 60, 72));
    Text(dc, L"DXR", 20, 12, C(91, 211, 178), 21, true);
    Text(dc, L"PLUGIN STUDIO", 67, 17, C(232, 236, 242), 12, true);
    Text(dc, L"FILE     EDIT     VIEW     TRACK     TOOLS     HELP", 250, 18, C(154, 163, 176), 11);
    Text(dc, L"CTRL+O OPEN  CTRL+S SAVE  CTRL+I IN  CTRL+E OUT  CTRL+R WAV", 570, 18, C(118, 190, 164), 9, true);
    Text(dc, L"WINDOWS x86  |  LOCAL PROJECT", width - 260, 18, C(116, 130, 147), 10, true);
}

void DrawTransport(HDC dc, int width) {
    Panel(dc, 0, 48, width, 54, C(32, 37, 46));
    Button(dc, 18, 60, 64, 30, g_state.playing ? L"PAUSE" : L"PLAY", g_state.playing);
    Button(dc, 90, 60, 58, 30, L"STOP");
    Button(dc,156,60,58,30,g_state.count_in_active?L"COUNT...":(g_state.recording?L"REC*":L"REC"),g_state.recording||g_state.count_in_active);
    const int total_seconds = static_cast<int>(g_midi_engine.position_seconds());
    wchar_t time_label[16]{};
    wsprintfW(time_label, L"%02d:%02d:%02d", total_seconds / 3600,
              (total_seconds / 60) % 60, total_seconds % 60);
    Text(dc, time_label, 244, 65, C(237, 241, 247), 18, true);
    Button(dc, 378, 62, 24, 26, L"-");
    wchar_t bpm_label[24]{};
    wsprintfW(bpm_label, L"%.2f BPM", g_state.bpm);
    Text(dc, bpm_label, 410, 68, C(188, 198, 211), 12, true);
    Button(dc, 500, 62, 24, 26, L"+");
    Button(dc, 590, 62, 70, 26, L"METRO", g_state.metronome);
    Text(dc, L"4/4", 680, 68, C(188, 198, 211), 12, true);
    Button(dc, 750, 62, 82, 26, L"COUNT-IN", g_state.count_in_enabled);
    Button(dc, 850, 62, 86, 26, L"OUTPUT");
    Text(dc, L"48 kHz  |  32-bit float", width - 235, 68, C(130, 146, 163), 11);
}

void DrawSidebar(HDC dc, int y, int height) {
    Panel(dc, 0, y, 190, height, C(29, 34, 42));
    Text(dc, L"PROJECT", 18, y + 18, C(130, 145, 162), 10, true);
    Text(dc, g_state.project_name, 18, y + 43, C(229, 234, 241), 13, true);
    Stroke(dc, 14, y + 70, 176, y + 70, C(54, 62, 74));
    Text(dc, L"BROWSER", 18, y + 88, C(130, 145, 162), 10, true);
    const wchar_t* items[] = {L"  Instruments", L"  Audio Files", L"  Samples", L"  Presets", L"  Projects"};
    for (int i = 0; i < 5; ++i) {
        if (i == g_state.selected_browser_item) Panel(dc, 8, y + 111 + i * 34, 174, 29, C(48, 61, 69));
        Text(dc, items[i], 18, y + 118 + i * 34,
             i == g_state.selected_browser_item ? accent_color() : C(178, 187, 199), 12);
    }
    const wchar_t* browser_hint[] = {
        L"VST instruments", L"WAV / audio files", L"Sample library",
        L"Plugin presets", L"DXR projects"
    };
    Text(dc, L"SELECTED CATEGORY", 18, y + 286, C(119, 137, 155), 8, true);
    Text(dc, browser_hint[g_state.selected_browser_item], 18, y + 300,
         accent_color(), 10, true);
    Stroke(dc, 14, y + 320, 176, y + 320, C(54, 62, 74));
    Text(dc, L"MASTER", 18, y + 332, C(130, 145, 162), 10, true);
    Panel(dc, 18, y + 354, 150, 7, C(49, 57, 69));
    Panel(dc, 18, y + 354, 112, 7, C(69, 177, 142));
    Text(dc, L"OUTPUT  -6.0 dB", 18, y + 371, C(159, 171, 185), 10);
}

void DrawTabs(HDC dc, int x, int y) {
    Panel(dc, x, y, 710, 42, C(34, 40, 49));
    Button(dc, x + 12, y + 6, 116, 30, L"ARRANGEMENT", g_state.view == View::Arrangement);
    Button(dc, x + 136, y + 6, 76, 30, L"MIXER", g_state.view == View::Mixer);
    Button(dc, x + 220, y + 6, 104, 30, L"PIANO ROLL", g_state.view == View::PianoRoll);
    Button(dc, x + 344, y + 6, 96, 30, L"+ ADD TRACK");
    Button(dc, x + 454, y + 6, 88, 30, L"CONSOLE", g_state.console_visible);
    Button(dc, x + 552, y + 6, 76, 30, L"THEME");
    Button(dc, x + 636, y + 6, 68, 30, L"ACCENT");
}

void DrawArrangement(HDC dc, int x, int y, int width, int height) {
    const int label_width = 150;
    Panel(dc, x, y, width, height, C(24, 29, 36));
    Panel(dc, x, y, label_width, height, C(31, 37, 46));
    const int grid_x = x + label_width;
    Text(dc, L"TRACK", x + 16, y + 15, C(125, 140, 157), 10, true);
    for (int bar = 1; bar <= 16; ++bar) {
        int gx = grid_x + (bar - 1) * 54;
        Stroke(dc, gx, y + 35, gx, y + height, bar % 4 == 1 ? C(72, 82, 96) : C(45, 53, 65));
        wchar_t number[8]{};
        wsprintfW(number, L"%d", bar);
        Text(dc, number, gx + 5, y + 13, C(142, 153, 168), 10);
    }
    for (int i = 0; i < g_state.track_count; ++i) {
        const int row_y = y + 36 + i * 62;
        Stroke(dc, x, row_y, x + width, row_y, C(48, 56, 68));
        if (i == g_state.selected_track) Panel(dc, x + 1, row_y + 1, label_width - 2, 60, C(43, 52, 63));
        Text(dc, g_state.tracks[i].name, x + 14, row_y + 10,
             C(220, 226, 234), 12, true);
        Button(dc, x + 12, row_y + 31, 24, 22, g_state.tracks[i].muted ? L"M" : L"m",
               g_state.tracks[i].muted);
        Button(dc, x + 42, row_y + 31, 24, 22, g_state.tracks[i].solo ? L"S" : L"s",
               g_state.tracks[i].solo);
        const int clip_x = grid_x + 8 + (i % 2) * 108;
        const int clip_w = (i == 3 ? 230 : 184);
        Panel(dc, clip_x, row_y + 8, clip_w, 42, g_state.tracks[i].color);
        Panel(dc, clip_x + 5, row_y + 13, clip_w - 10, 2, C(235, 241, 245));
        Text(dc, i == 3 ? L"Drum pattern" : L"Pattern 01",
             clip_x + 9, row_y + 25, C(22, 29, 35), 10, true);
    }
    const int playhead_x = grid_x + 8 + static_cast<int>(g_midi_engine.position_beats() * 13.5);
    Stroke(dc, playhead_x, y + 30, playhead_x, y + height, C(245, 105, 105));
    Panel(dc, playhead_x - 3, y + 27, 7, 7, C(245, 105, 105));
}

void DrawMixer(HDC dc, int x, int y, int width, int height) {
    Panel(dc, x, y, width, height, C(24, 29, 36));
    const int count = g_state.track_count + 1;
    const int channel_w = (std::max)(92, (width - 24) / count);
    for (int i = 0; i < count; ++i) {
        const int cx = x + 12 + i * channel_w;
        Panel(dc, cx, y + 12, channel_w - 8, height - 24, C(34, 41, 51));
        const wchar_t* name = i == count - 1 ? L"MASTER" : g_state.tracks[i].name;
        Text(dc, name, cx + 8, y + 24, C(218, 226, 235), 11, true);
        Panel(dc, cx + 13, y + 64, 10, height - 150, C(22, 27, 34));
        Panel(dc, cx + 13, y + height - 105, 10, 45, C(72, 179, 140));
        Panel(dc, cx + 31, y + 64, 10, height - 150, C(22, 27, 34));
        Panel(dc, cx + 31, y + height - 126, 10, 66, C(72, 179, 140));
        Text(dc, L"0.0", cx + 8, y + height - 48, C(164, 176, 190), 10);
        if(i<count-1) {
            Button(dc,cx+7,y+height-25,28,20,g_state.tracks[i].muted?L"M":L"m",g_state.tracks[i].muted);
            Button(dc,cx+39,y+height-25,28,20,g_state.tracks[i].solo?L"S":L"s",g_state.tracks[i].solo);
        } else {
            Text(dc,L"MASTER",cx+8,y+height-25,C(137,151,169),9,true);
        }
    }
}

void DrawPianoRoll(HDC dc, int x, int y, int width, int height) {
    Panel(dc, x, y, width, height, C(25, 30, 38));
    const int key_width = 54;
    const int row_height = 24;
    const int beat_width = 42;
    const int rows = (std::min)(14, (height - 70) / row_height);
    const int beats = (std::max)(1, (width - key_width) / beat_width);

    for (int key = 0; key < rows; ++key) {
        const int ky = y + key * row_height;
        const bool black_key = (key % 7 == 1 || key % 7 == 3 || key % 7 == 6);
        Panel(dc, x, ky, key_width - 1, row_height - 1,
              black_key ? C(116, 126, 140) : C(209, 216, 224));
        wchar_t label[16]{};
        wsprintfW(label, L"%s%d", (key % 7 == 0 ? L"C" : key % 7 == 1 ? L"C#" :
            key % 7 == 2 ? L"D" : key % 7 == 3 ? L"D#" :
            key % 7 == 4 ? L"E" : key % 7 == 5 ? L"F" : L"G"), 5 - key / 7);
        SetBkMode(dc, TRANSPARENT);
        SetTextColor(dc, black_key ? C(242, 245, 249) : C(35, 42, 51));
        Text(dc, label, x + 8, ky + 7, black_key ? C(242, 245, 249) : C(35, 42, 51), 10, true);
        Fill(dc, RECT{x + key_width, ky, x + width, ky + row_height - 1},
             key % 2 == 0 ? C(31, 37, 46) : C(27, 33, 41));
        Stroke(dc, x + key_width, ky + row_height - 1, x + width, ky + row_height - 1, C(54, 64, 77));
    }
    for (int beat = 0; beat <= beats; ++beat) {
        const int gx = x + key_width + beat * beat_width;
        Stroke(dc, gx, y, gx, y + rows * row_height,
               beat % 4 == 0 ? C(100, 115, 135) : C(52, 62, 76));
        if (beat < beats) {
            wchar_t number[8]{};
            wsprintfW(number, L"%d", beat + 1);
            Text(dc, number, gx + 4, y + rows * row_height + 3, C(150, 163, 180), 9);
        }
    }
    const int playhead_x = x + key_width + static_cast<int>(g_midi_engine.position_beats() * beat_width);
    Stroke(dc, playhead_x, y, playhead_x, y + rows * row_height, C(245, 105, 105));
    for (int i = 0; i < g_state.midi_note_count; ++i) {
        const MidiNote& note = g_state.midi_notes[i];
        const int nx = x + key_width + note.beat * beat_width + 2;
        const int ny = y + note.key * row_height + 4;
        const int nw = note.length * beat_width - 4;
        Panel(dc, nx, ny, nw, row_height - 8,
              i == g_state.selected_note ? C(91, 211, 178) : C(151, 112, 218));
        Panel(dc, nx + 3, ny + 3, (std::max)(1, nw - 6), 2, C(220, 205, 245));
        if (i == g_state.selected_note)
            Stroke(dc, nx + nw - 2, ny, nx + nw - 2, ny + row_height - 8, C(245, 226, 130));
    }
    const int velocity_top = y + rows * row_height + 16;
    const int velocity_bottom = y + height - 40;
    const int velocity_height = (std::max)(1, velocity_bottom - velocity_top);
    Panel(dc, x + key_width, velocity_top, width - key_width, velocity_height, C(29, 35, 44));
    Text(dc, L"VELOCITY", x + key_width + 8, velocity_top + 3, C(137, 151, 169), 9, true);
    for (int i = 0; i < g_state.midi_note_count; ++i) {
        const MidiNote& note = g_state.midi_notes[i];
        const int bar_x = x + key_width + note.beat * beat_width + 6;
        const int bar_height = (std::max)(2, (velocity_height - 20) * note.velocity / 127);
        if (bar_x + 14 < x + width) {
            Panel(dc, bar_x, velocity_bottom - bar_height, 12, bar_height,
                  i == g_state.selected_note ? C(91, 211, 178) : C(151, 112, 218));
        }
    }
    Text(dc, L"CLICK EMPTY: ADD   DRAG NOTE: MOVE   DRAG EDGE: RESIZE   DRAG VELOCITY BAR: ADJUST",
         x + key_width + 12, y + height - 17, C(137, 151, 169), 9, true);
    wchar_t count_label[48]{};
    wsprintfW(count_label, L"NOTES: %d", g_state.midi_note_count);
    Text(dc, count_label, x + 8, y + height - 17, C(137, 151, 169), 9, true);
}

void DrawConsole(HDC dc, int width, int height) {
    const int top = height - 160;
    Panel(dc, 190, top, width - 190, 132, C(29, 34, 42));
    Stroke(dc, 190, top, width, top, C(65, 76, 91));
    Text(dc, L"DXR CONSOLE", 208, top + 10, accent_color(), 10, true);
    const wchar_t* filter_name=g_state.console_filter==ConsoleFilter::All?L"ALL":
        (g_state.console_filter==ConsoleFilter::Info?L"INFO":
        (g_state.console_filter==ConsoleFilter::Warning?L"WARN":L"ERROR"));
    Button(dc, 300, top + 5, 72, 22, filter_name);
    Text(dc, L"APPLICATION EVENTS", 382, top + 10, C(139, 151, 168), 9);
    Button(dc, width - 146, top + 5, 58, 22, L"CLEAR");
    Button(dc, width - 80, top + 5, 64, 22, L"HIDE");
    int visible=0;
    for(int i=g_state.console_count-1;i>=0&&visible<4;--i) {
        const ConsoleEntry& entry=g_state.console[i];
        if(g_state.console_filter!=ConsoleFilter::All &&
           (int)entry.level!=(int)g_state.console_filter-1) continue;
        const wchar_t* tag=entry.level==ConsoleLevel::Error?L"[ERROR]":
            (entry.level==ConsoleLevel::Warning?L"[WARN]":L"[INFO]");
        const COLORREF level_color=entry.level==ConsoleLevel::Error?RGB(240,105,105):
            (entry.level==ConsoleLevel::Warning?RGB(235,174,75):RGB(100,190,160));
        Text(dc,tag,210,top+38+visible*20,level_color,10,true);
        Text(dc,entry.message,270,top+38+visible*20,C(170,184,199),10);
        ++visible;
    }
    if(visible==0) Text(dc,L"No messages for this filter.",210,top+42,C(135,148,164),10);
}

void DrawFooter(HDC dc, int width, int height) {
    Panel(dc, 0, height - 28, width, 28, C(25, 30, 37));
    Stroke(dc, 0, height - 28, width, height - 28, C(53, 61, 73));
    Text(dc, L"READY", 16, height - 20, C(101, 207, 166), 10, true);
    Text(dc, g_audio_ready ? L"WASAPI READY" : L"AUDIO DEVICE UNAVAILABLE",
         90, height - 20, g_audio_ready ? C(125, 190, 160) : C(226, 145, 112), 10);
    Text(dc, g_audio_device_label, 225, height - 20, C(157, 177, 195), 10);
    Text(dc, L"QWERTY MIDI KEYBOARD", 420, height - 20, C(125, 190, 160), 10);
    Text(dc, L"DXR STUDIOS", width - 112, height - 20, C(108, 122, 140), 10, true);
}

void Paint(HWND window) {
    PAINTSTRUCT ps{};
    HDC target = BeginPaint(window, &ps);
    RECT client{};
    GetClientRect(window, &client);
    const int pixel_width = client.right;
    const int pixel_height = client.bottom;
    if (pixel_width <= 0 || pixel_height <= 0) { EndPaint(window, &ps); return; }

    // Render the complete interface into an off-screen surface, then present it
    // in one BitBlt. This prevents the 50 ms transport refresh from exposing
    // intermediate GDI drawing operations as visible flicker.
    HDC buffer = CreateCompatibleDC(target);
    HBITMAP bitmap = CreateCompatibleBitmap(target, pixel_width, pixel_height);
    HGDIOBJ previous_bitmap = SelectObject(buffer, bitmap);
    RECT full{0, 0, pixel_width, pixel_height};
    Fill(buffer, full, C(24, 29, 36));

    // The UI is authored on a 1180x760 design surface. Uniform scaling keeps
    // text, controls, panels and hit targets proportional when the window is
    // resized, rather than letting fixed coordinates collide.
    constexpr int design_width = 1180;
    constexpr int design_height = 760;
    const double scale = (std::min)(pixel_width / static_cast<double>(design_width),
                                    pixel_height / static_cast<double>(design_height));
    const int offset_x = (pixel_width - static_cast<int>(design_width * scale)) / 2;
    const int offset_y = (pixel_height - static_cast<int>(design_height * scale)) / 2;
    SetGraphicsMode(buffer, GM_ADVANCED);
    XFORM transform{};
    transform.eM11 = static_cast<FLOAT>(scale);
    transform.eM22 = static_cast<FLOAT>(scale);
    transform.eDx = static_cast<FLOAT>(offset_x);
    transform.eDy = static_cast<FLOAT>(offset_y);
    SetWorldTransform(buffer, &transform);

    const int width = design_width;
    const int height = design_height;
    Panel(buffer, 0, 0, width, height, C(24, 29, 36));
    DrawHeader(buffer, width);
    DrawTransport(buffer, width);
    const int content_y = 102;
    const int content_h = (std::max)(180, height - content_y - 28);
    DrawSidebar(buffer, content_y, content_h);
    const int main_x = 190;
    DrawTabs(buffer, main_x, content_y);
    const int view_y = content_y + 42;
    const int view_h = (std::max)(120, height - view_y - 28 - (g_state.console_visible ? 132 : 0));
    const int view_w = (std::max)(400, width - main_x);
    if (g_state.view == View::Arrangement)
        DrawArrangement(buffer, main_x, view_y, view_w, view_h);
    else if (g_state.view == View::Mixer)
        DrawMixer(buffer, main_x, view_y, view_w, view_h);
    else
        DrawPianoRoll(buffer, main_x, view_y, view_w, view_h);
    if (g_state.console_visible) DrawConsole(buffer, width, height);
    DrawFooter(buffer, width, height);

    ModifyWorldTransform(buffer, nullptr, MWT_IDENTITY);
    BitBlt(target, 0, 0, pixel_width, pixel_height, buffer, 0, 0, SRCCOPY);
    SelectObject(buffer, previous_bitmap);
    DeleteObject(bitmap);
    DeleteDC(buffer);
    EndPaint(window, &ps);
}
void Invalidate(HWND window) { InvalidateRect(window, nullptr, TRUE); }
bool ensure_audio_stream(){return g_audio_ready&&g_audio_backend.start();}
void release_held_keys();

std::wstring utf8_to_wide(const char* value) {
    if(value==nullptr||value[0]=='\0')return {};
    const int length=MultiByteToWideChar(CP_UTF8,0,value,-1,nullptr,0);
    if(length<=1)return {};
    std::wstring result(static_cast<std::size_t>(length),L'\0');
    MultiByteToWideChar(CP_UTF8,0,value,-1,&result[0],length);
    result.resize(static_cast<std::size_t>(length-1));
    return result;
}
void refresh_audio_devices() {
    std::uint32_t count=0;
    dxr::windows::WasapiAudioBackend::enumerate_output_devices(
        g_audio_devices.data(),static_cast<std::uint32_t>(g_audio_devices.size()),&count);
    g_audio_device_count=(std::min)(count,static_cast<std::uint32_t>(g_audio_devices.size()));
    g_audio_device_index=0;
    for(std::uint32_t i=0;i<g_audio_device_count;++i)
        if(g_audio_devices[i].is_default){g_audio_device_index=i;break;}
    if(g_audio_device_count==0) {
        lstrcpynW(g_audio_device_label,L"Default Audio",28);
        g_audio_backend.select_device(L"");
        return;
    }
    std::wstring name=utf8_to_wide(g_audio_devices[g_audio_device_index].name);
    lstrcpynW(g_audio_device_label,name.empty()?L"Audio Device":name.c_str(),28);
}
void apply_audio_device() {
    if(g_audio_device_count==0||g_audio_devices[g_audio_device_index].is_default) {
        g_audio_backend.select_device(L"");
        return;
    }
    const std::wstring id=utf8_to_wide(g_audio_devices[g_audio_device_index].id);
    g_audio_backend.select_device(id.c_str());
}
void cycle_audio_device(HWND window) {
    if(g_audio_device_count<2)return;
    const bool was_playing=g_state.playing&&!g_state.count_in_active;
    if(was_playing)g_midi_engine.pause_transport();
    g_state.playing=false;
    if(g_state.count_in_active) {
        g_state.count_in_active=false;g_state.recording=false;g_midi_engine.stop_transport();
        g_midi_engine.set_metronome_enabled(g_state.metronome);
    }
    release_held_keys();
    g_audio_backend.shutdown();
    g_audio_device_index=(g_audio_device_index+1)%g_audio_device_count;
    std::wstring name=utf8_to_wide(g_audio_devices[g_audio_device_index].name);
    lstrcpynW(g_audio_device_label,name.empty()?L"Audio Device":name.c_str(),64);
    apply_audio_device();
    dxr::core::AudioFormat format{};
    format.sample_rate=48000;format.channels=2;format.bits_per_sample=32;
    g_audio_ready=g_audio_backend.initialize(format);
    if(g_audio_ready&&was_playing) {
        g_midi_engine.resume_transport();
        g_state.playing=ensure_audio_stream();
    } else if(g_audio_ready&&g_state.recording) {
        ensure_audio_stream();
    }
    Invalidate(window);
}
void prepare_midi_playback(){
    std::array<dxr::windows::PlaybackNote,128> notes{};
    const std::size_t count=static_cast<std::size_t>(g_state.midi_note_count);
    for(std::size_t i=0;i<count;++i){
        const MidiNote& note=g_state.midi_notes[i];
        notes[i]=dxr::windows::PlaybackNote{note.beat,72-note.key,note.length,note.velocity};
    }
    g_midi_engine.set_sequence(notes.data(),count,g_state.bpm);
}
void release_held_keys(){for(int k=0;k<256;++k)if(g_state.held_notes[k]>=0){g_midi_engine.note_off(g_state.held_notes[k]);g_state.held_notes[k]=-1;}}

void update_project_name(const wchar_t* path) {
    const wchar_t* name=path;
    for(const wchar_t* p=path;*p;++p) if(*p==L'\\'||*p==L'/') name=p+1;
    lstrcpynW(g_state.project_name,name,static_cast<int>(sizeof(g_state.project_name)/sizeof(g_state.project_name[0])));
    const wchar_t* suffix=wcsrchr(g_state.project_name,L'.');
    if(suffix&&_wcsicmp(suffix,L".dxrproj")==0) *const_cast<wchar_t*>(suffix)=L'\\0';
    if(g_state.project_name[0]==L'\\0') lstrcpynW(g_state.project_name,L"Untitled Project",64);
}

bool save_project_file(HWND window) {
    wchar_t path[MAX_PATH]=L"Untitled.dxrproj";
    const wchar_t filter[]=L"DXR Project (*.dxrproj)\0*.dxrproj\0All Files (*.*)\0*.*\0\0";
    OPENFILENAMEW dialog{};
    dialog.lStructSize=sizeof(dialog);
    dialog.hwndOwner=window;
    dialog.lpstrFilter=filter;
    dialog.lpstrFile=path;
    dialog.nMaxFile=MAX_PATH;
    dialog.lpstrDefExt=L"dxrproj";
    dialog.Flags=OFN_EXPLORER|OFN_PATHMUSTEXIST|OFN_OVERWRITEPROMPT;
    if(!GetSaveFileNameW(&dialog)) return false;

    dxr::windows::ProjectData project{};
    project.bpm_milli=static_cast<std::uint32_t>(g_state.bpm*1000.0+0.5);
    project.note_count=static_cast<std::uint32_t>(g_state.midi_note_count);
    for(std::uint32_t i=0;i<project.note_count;++i) {
        const MidiNote& note=g_state.midi_notes[i];
        project.notes[i]={note.beat,note.key,note.length,note.velocity};
    }
    std::vector<std::uint8_t> bytes;
    if(!dxr::windows::encode_project(project,bytes)) return false;
    std::ofstream file(path,std::ios::binary|std::ios::trunc);
    if(!file) return false;
    file.write(reinterpret_cast<const char*>(bytes.data()),static_cast<std::streamsize>(bytes.size()));
    if(!file.good()) return false;
    update_project_name(path);
    console_log(L"Project saved successfully.");
    Invalidate(window);
    MessageBoxW(window,L"DXR project saved successfully.",L"DXR Plugin Studio",MB_OK|MB_ICONINFORMATION);
    return true;
}

bool load_project_file(HWND window) {
    wchar_t path[MAX_PATH]{};
    const wchar_t filter[]=L"DXR Project (*.dxrproj)\0*.dxrproj\0All Files (*.*)\0*.*\0\0";
    OPENFILENAMEW dialog{};
    dialog.lStructSize=sizeof(dialog);dialog.hwndOwner=window;dialog.lpstrFilter=filter;
    dialog.lpstrFile=path;dialog.nMaxFile=MAX_PATH;dialog.lpstrDefExt=L"dxrproj";
    dialog.Flags=OFN_EXPLORER|OFN_PATHMUSTEXIST|OFN_FILEMUSTEXIST;
    if(!GetOpenFileNameW(&dialog)) return false;
    std::ifstream file(path,std::ios::binary|std::ios::ate);
    if(!file) return false;
    const std::streamoff length=file.tellg();
    if(length<20||length>20+128*16) return false;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(length));
    file.seekg(0,std::ios::beg);
    file.read(reinterpret_cast<char*>(bytes.data()),static_cast<std::streamsize>(bytes.size()));
    if(!file.good()) return false;
    dxr::windows::ProjectData project{};
    if(!dxr::windows::decode_project(bytes.data(),bytes.size(),project)) return false;
    release_held_keys();g_state.count_in_active=false;g_midi_engine.stop_transport();g_state.playing=false;g_state.recording=false;g_midi_engine.set_metronome_enabled(g_state.metronome);
    g_state.bpm=static_cast<double>(project.bpm_milli)/1000.0;g_midi_engine.set_tempo(g_state.bpm);
    g_state.midi_note_count=static_cast<int>(project.note_count);g_state.selected_note=-1;clear_edit_history();
    for(std::uint32_t i=0;i<project.note_count;++i) {
        const auto& note=project.notes[i];
        g_state.midi_notes[i]=MidiNote{note.beat,note.key,note.length,note.velocity};
    }
    update_project_name(path);
    console_log(L"Project loaded successfully.");
    Invalidate(window);
    MessageBoxW(window,L"DXR project loaded successfully.",L"DXR Plugin Studio",MB_OK|MB_ICONINFORMATION);
    return true;
}

bool export_midi_file(HWND window) {
    wchar_t path[MAX_PATH]=L"Untitled.mid";
    const wchar_t filter[]=L"MIDI Files (*.mid)\0*.mid\0All Files (*.*)\0*.*\0\0";
    OPENFILENAMEW dialog{};
    dialog.lStructSize=sizeof(dialog);dialog.hwndOwner=window;dialog.lpstrFilter=filter;
    dialog.lpstrFile=path;dialog.nMaxFile=MAX_PATH;dialog.lpstrDefExt=L"mid";
    dialog.Flags=OFN_EXPLORER|OFN_PATHMUSTEXIST|OFN_OVERWRITEPROMPT;
    if(!GetSaveFileNameW(&dialog)) return false;
    dxr::windows::ProjectData project{};
    project.bpm_milli=static_cast<std::uint32_t>(g_state.bpm*1000.0+0.5);
    project.note_count=static_cast<std::uint32_t>(g_state.midi_note_count);
    for(std::uint32_t i=0;i<project.note_count;++i) {
        const MidiNote& note=g_state.midi_notes[i];
        project.notes[i]={note.beat,note.key,note.length,note.velocity};
    }
    std::vector<std::uint8_t> bytes;
    if(!dxr::windows::encode_standard_midi(project,bytes)) return false;
    std::ofstream file(path,std::ios::binary|std::ios::trunc);
    if(!file) return false;
    file.write(reinterpret_cast<const char*>(bytes.data()),static_cast<std::streamsize>(bytes.size()));
    if(!file.good()) return false;
    MessageBoxW(window,L"Standard MIDI file exported successfully.",L"DXR Plugin Studio",MB_OK|MB_ICONINFORMATION);
    return true;
}

bool import_midi_file(HWND window) {
    wchar_t path[MAX_PATH]{};
    const wchar_t filter[]=L"MIDI Files (*.mid;*.midi)\0*.mid;*.midi\0All Files (*.*)\0*.*\0\0";
    OPENFILENAMEW dialog{};
    dialog.lStructSize=sizeof(dialog);dialog.hwndOwner=window;dialog.lpstrFilter=filter;
    dialog.lpstrFile=path;dialog.nMaxFile=MAX_PATH;dialog.lpstrDefExt=L"mid";
    dialog.Flags=OFN_EXPLORER|OFN_PATHMUSTEXIST|OFN_FILEMUSTEXIST;
    if(!GetOpenFileNameW(&dialog)) return false;
    std::ifstream file(path,std::ios::binary|std::ios::ate);
    if(!file) return false;
    const std::streamoff length=file.tellg();
    if(length<14||length>16*1024*1024) return false;
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(length));
    file.seekg(0,std::ios::beg);
    file.read(reinterpret_cast<char*>(bytes.data()),static_cast<std::streamsize>(bytes.size()));
    if(!file.good()) return false;
    dxr::windows::ProjectData project{};
    if(!dxr::windows::decode_standard_midi(bytes.data(),bytes.size(),project)) return false;
    release_held_keys();g_state.count_in_active=false;g_midi_engine.stop_transport();g_state.playing=false;g_state.recording=false;g_midi_engine.set_metronome_enabled(g_state.metronome);
    g_state.bpm=static_cast<double>(project.bpm_milli)/1000.0;g_midi_engine.set_tempo(g_state.bpm);
    g_state.midi_note_count=static_cast<int>(project.note_count);g_state.selected_note=-1;clear_edit_history();
    for(std::uint32_t i=0;i<project.note_count;++i) {
        const auto& note=project.notes[i];
        g_state.midi_notes[i]=MidiNote{note.beat,note.key,note.length,note.velocity};
    }
    Invalidate(window);
    MessageBoxW(window,L"MIDI file imported successfully.",L"DXR Plugin Studio",MB_OK|MB_ICONINFORMATION);
    return true;
}

bool export_wav_file(HWND window) {
    wchar_t path[MAX_PATH]=L"Untitled.wav";
    const wchar_t filter[]=L"WAV Audio (*.wav)\0*.wav\0All Files (*.*)\0*.*\0\0";
    OPENFILENAMEW dialog{};
    dialog.lStructSize=sizeof(dialog);dialog.hwndOwner=window;dialog.lpstrFilter=filter;
    dialog.lpstrFile=path;dialog.nMaxFile=MAX_PATH;dialog.lpstrDefExt=L"wav";
    dialog.Flags=OFN_EXPLORER|OFN_PATHMUSTEXIST|OFN_OVERWRITEPROMPT;
    if(!GetSaveFileNameW(&dialog)) return false;
    dxr::windows::ProjectData project{};
    project.bpm_milli=static_cast<std::uint32_t>(g_state.bpm*1000.0+0.5);
    project.note_count=static_cast<std::uint32_t>(g_state.midi_note_count);
    for(std::uint32_t i=0;i<project.note_count;++i) {
        const MidiNote& note=g_state.midi_notes[i];
        project.notes[i]={note.beat,note.key,note.length,note.velocity};
    }
    std::vector<std::uint8_t> bytes;
    if(!dxr::windows::render_project_wav(project,bytes)) return false;
    std::ofstream file(path,std::ios::binary|std::ios::trunc);
    if(!file) return false;
    file.write(reinterpret_cast<const char*>(bytes.data()),static_cast<std::streamsize>(bytes.size()));
    if(!file.good()) return false;
    MessageBoxW(window,L"48 kHz stereo 16-bit WAV rendered successfully.",L"DXR Plugin Studio",MB_OK|MB_ICONINFORMATION);
    return true;
}

LRESULT CALLBACK WindowProcedure(HWND window, UINT message, WPARAM w_param, LPARAM l_param) {
    // Mouse coordinates are converted back to the 1180x760 design space used
    // by the drawing and hit-testing code, keeping controls clickable at any size.
    if (message == WM_LBUTTONDOWN || message == WM_LBUTTONUP ||
        message == WM_MOUSEMOVE || message == WM_RBUTTONDOWN) {
        RECT client{};
        GetClientRect(window, &client);
        if (client.right > 0 && client.bottom > 0) {
            constexpr double design_width = 1180.0;
            constexpr double design_height = 760.0;
            const double scale = (std::min)(client.right / design_width,
                                            client.bottom / design_height);
            const double offset_x = (client.right - design_width * scale) / 2.0;
            const double offset_y = (client.bottom - design_height * scale) / 2.0;
            const int screen_x = static_cast<short>(LOWORD(l_param));
            const int screen_y = static_cast<short>(HIWORD(l_param));
            const int logical_x = static_cast<int>((screen_x - offset_x) / scale + 0.5);
            const int logical_y = static_cast<int>((screen_y - offset_y) / scale + 0.5);
            l_param = MAKELPARAM(static_cast<WORD>(logical_x), static_cast<WORD>(logical_y));
        }
    }
    switch (message) {
    case WM_CREATE: {
        load_ui_preferences();
        console_log(L"DXR Plugin Studio Windows x86 interface initialized.");
        console_log(L"Console panel ready. UI preferences are stored locally.");
        dxr::core::AudioFormat format{};
        format.sample_rate = 48000;
        format.channels = 2;
        format.bits_per_sample = 32;
        refresh_audio_devices();
        apply_audio_device();
        g_audio_ready = g_audio_backend.initialize(format);
        console_log(g_audio_ready ? ConsoleLevel::Info : ConsoleLevel::Warning,
            g_audio_ready ? L"Audio backend initialized." : L"Audio device unavailable; UI remains available.");
        SetTimer(window, 1, 50, nullptr);
        return 0;
    }
    case WM_PAINT:
        Paint(window);
        return 0;
    case WM_TIMER:
        if(g_state.count_in_active&&dxr::windows::count_in_complete(g_midi_engine.position_beats(),4)){
            g_state.count_in_active=false;g_state.recording=true;
            g_state.recording_start_ms=GetTickCount64();g_state.recording_origin_beat=4.0;
            g_midi_engine.set_metronome_enabled(g_state.metronome);
        }
        Invalidate(window);
        return 0;
    case WM_ERASEBKGND:
        return 1;
    case WM_GETMINMAXINFO: {
        auto* info = reinterpret_cast<MINMAXINFO*>(l_param);
        info->ptMinTrackSize.x = 900;
        info->ptMinTrackSize.y = 600;
        return 0;
    }
    case WM_LBUTTONDOWN: {
        const int x = LOWORD(l_param);
        const int y = HIWORD(l_param);
        if (g_state.console_visible) {
            RECT client{}; GetClientRect(window, &client);
            const int top = client.bottom - 160;
            if (y >= top + 5 && y < top + 27 && x >= client.right - 146 && x < client.right - 88) {
                g_state.console_count = 0; Invalidate(window); return 0;
            }
            if (y >= top + 5 && y < top + 27 && x >= 300 && x < 372) {
                g_state.console_filter=static_cast<ConsoleFilter>(((int)g_state.console_filter+1)%4);
                save_ui_preferences();Invalidate(window);return 0;
            }
            if (y >= top + 5 && y < top + 27 && x >= client.right - 80) {
                g_state.console_visible = false; save_ui_preferences(); Invalidate(window); return 0;
            }
        }
        if(y>=48&&y<102&&x>=18&&x<82){
            if(!g_state.playing){
                if(g_midi_engine.position_frames()>0) g_midi_engine.resume_transport();
                else { prepare_midi_playback(); g_midi_engine.start_transport(); }
                g_state.playing=ensure_audio_stream();
            } else {
                g_midi_engine.pause_transport();
                g_state.playing=false;
            }
        }else if(y>=48&&y<102&&x>=90&&x<148){
            release_held_keys();g_state.count_in_active=false;g_state.recording=false;
            g_midi_engine.stop_transport();g_state.playing=false;
            g_midi_engine.set_metronome_enabled(g_state.metronome);
        }else if(y>=48&&y<102&&x>=378&&x<402){
            g_state.bpm=(std::max)(20.0,g_state.bpm-1.0);g_midi_engine.set_tempo(g_state.bpm);
        }else if(y>=48&&y<102&&x>=500&&x<526){
            g_state.bpm=(std::min)(300.0,g_state.bpm+1.0);g_midi_engine.set_tempo(g_state.bpm);
        }else if(y>=48&&y<102&&x>=590&&x<660){
            g_state.metronome=!g_state.metronome;
            g_midi_engine.set_metronome_enabled(g_state.metronome||g_state.count_in_active);
        }else if(y>=48&&y<102&&x>=850&&x<936){
            cycle_audio_device(window);
        }else if(y>=48&&y<102&&x>=750&&x<832){
            g_state.count_in_enabled=!g_state.count_in_enabled;
            if(!g_state.count_in_enabled&&g_state.count_in_active){
                g_state.count_in_active=false;g_state.recording=false;g_state.playing=false;
                g_midi_engine.stop_transport();g_midi_engine.set_metronome_enabled(g_state.metronome);
            }
        }else if(y>=48&&y<102&&x>=156&&x<214){
            if(g_state.count_in_active){
                g_state.count_in_active=false;g_state.recording=false;g_state.playing=false;
                g_midi_engine.stop_transport();g_midi_engine.set_metronome_enabled(g_state.metronome);
            }else if(g_state.recording){
                g_state.recording=false;
            }else if(g_state.count_in_enabled&&!g_state.playing&&g_midi_engine.position_frames()==0){
                g_state.count_in_active=true;g_state.recording=false;g_state.recording_origin_beat=4.0;
                g_midi_engine.set_sequence(nullptr,0,g_state.bpm);
                g_midi_engine.set_metronome_enabled(true);
                g_midi_engine.start_transport();
                g_state.playing=ensure_audio_stream();
                if(!g_state.playing){
                    g_state.count_in_active=false;g_midi_engine.stop_transport();
                    g_midi_engine.set_metronome_enabled(g_state.metronome);
                }
            }else{
                g_state.recording=true;g_state.recording_start_ms=GetTickCount64();
                g_state.recording_origin_beat=0.0;
                if(!g_state.playing)ensure_audio_stream();
            }
        }else if (x >= 8 && x < 182 && y >= 213 && y < 383) {
            const int item = (y - 213) / 34;
            if (item >= 0 && item < 5 && item != g_state.selected_browser_item) {
                g_state.selected_browser_item = item;
                const wchar_t* category[] = {L"Instruments",L"Audio Files",L"Samples",L"Presets",L"Projects"};
                wchar_t message[96]{};
                wsprintfW(message,L"Browser category selected: %s.",category[item]);
                console_log(message);
            }
        }else if(y>=102&&y<144){
            if (x >= 202 && x < 330) g_state.view = View::Arrangement;
            else if (x >= 326 && x < 414) g_state.view = View::Mixer;
            else if (x >= 410 && x < 540) g_state.view = View::PianoRoll;
            else if (x >= 534 && x < 650 && g_state.track_count < 8) {
                ++g_state.track_count;
                g_state.selected_track = g_state.track_count - 1;
                console_log(L"Track added to the arrangement.");
            } else if (x >= 644 && x < 738) {
                g_state.console_visible = !g_state.console_visible;
                save_ui_preferences();
            } else if (x >= 742 && x < 828) {
                g_state.theme = g_state.theme == Theme::DxrDark ? Theme::Light :
                    (g_state.theme == Theme::Light ? Theme::Midnight : Theme::DxrDark);
                console_log(g_state.theme == Theme::Light ? L"Theme changed: Light." :
                    (g_state.theme == Theme::Midnight ? L"Theme changed: Midnight." : L"Theme changed: DXR Dark."));
                save_ui_preferences();
            } else if (x >= 826 && x < 894) {
                g_state.accent=static_cast<Accent>(((int)g_state.accent+1)%4);
                wchar_t message[64]{};wsprintfW(message,L"Accent preset changed: %s.",accent_name());
                console_log(message);save_ui_preferences();
            }
        } else if (g_state.view == View::PianoRoll && x >= 244 && y >= 144 + 14 * 24 + 16) {
            RECT client{};
            GetClientRect(window, &client);
            const int velocity_top = 144 + 14 * 24 + 16;
            const int velocity_bottom = client.bottom - 68;
            g_state.selected_note = -1;
            if (y < velocity_bottom) {
                for (int i = g_state.midi_note_count - 1; i >= 0; --i) {
                    const int bar_x = 244 + g_state.midi_notes[i].beat * 42 + 6;
                    if (x >= bar_x - 2 && x <= bar_x + 14) {
                        push_undo();
                        g_state.selected_note = i;
                        g_state.note_drag_mode = NoteDragMode::Velocity;
                        g_state.drag_start_x = x;
                        g_state.drag_start_y = y;
                        g_state.drag_original_velocity = g_state.midi_notes[i].velocity;
                        SetCapture(window);
                        const int range = (std::max)(1, velocity_bottom - velocity_top);
                        g_state.midi_notes[i].velocity = (std::max)(1, (std::min)(127,
                            (velocity_bottom - y) * 127 / range));
                        break;
                    }
                }
            }
        } else if (g_state.view == View::PianoRoll && x >= 244 && y >= 144 &&
                   y < 144 + 14 * 24) {
            g_state.selected_note = -1;
            g_state.note_drag_mode = NoteDragMode::None;
            for (int i = g_state.midi_note_count - 1; i >= 0; --i) {
                const MidiNote& note = g_state.midi_notes[i];
                const int left = 244 + note.beat * 42 + 2;
                const int right = 244 + (note.beat + note.length) * 42 - 2;
                const int top = 144 + note.key * 24 + 4;
                const int bottom = top + 16;
                if (x >= left && x <= right && y >= top && y <= bottom) {
                    push_undo();
                    g_state.selected_note = i;
                    g_state.drag_start_x = x;
                    g_state.drag_start_y = y;
                    g_state.drag_original_beat = note.beat;
                    g_state.drag_original_key = note.key;
                    g_state.drag_original_length = note.length;
                    g_state.note_drag_mode = (x >= right - 8)
                        ? NoteDragMode::Resize : NoteDragMode::Move;
                    SetCapture(window);
                    break;
                }
            }
            if (g_state.selected_note < 0) {
                const int beat = (x - 244) / 42;
                const int key = (y - 144) / 24;
                if (beat >= 0 && beat < 64 && key >= 0 && key < 14 &&
                    g_state.midi_note_count < static_cast<int>(g_state.midi_notes.size())) {
                    push_undo();
                    g_state.selected_note = g_state.midi_note_count;
                    g_state.midi_notes[g_state.midi_note_count++] = MidiNote{beat, key, 1};
                }
            }
        } else if (g_state.view == View::Mixer && x >= 190 && y >= 144) {
            RECT client{}; GetClientRect(window,&client);
            const int width=client.right;
            const int height=client.bottom;
            const int view_height=height-144-28-(g_state.console_visible?132:0);
            const int count=g_state.track_count+1;
            const int channel_w=(std::max)(92,(width-190-24)/count);
            const int row_y=144+view_height-25;
            if(y>=row_y&&y<row_y+20) {
                const int channel=(x-202)/channel_w;
                if(channel>=0&&channel<g_state.track_count) {
                    const int local_x=(x-202)-channel*channel_w;
                    if(local_x>=0&&local_x<35) g_state.tracks[channel].muted=!g_state.tracks[channel].muted;
                    else if(local_x>=32&&local_x<68) g_state.tracks[channel].solo=!g_state.tracks[channel].solo;
                }
            }
        } else if (g_state.view == View::Arrangement && x >= 190 && y >= 180) {
            const int row = (y - 180) / 62;
            if (row >= 0 && row < g_state.track_count) {
                g_state.selected_track = row;
                if (x < 240) g_state.tracks[row].muted = !g_state.tracks[row].muted;
                else if (x < 270) g_state.tracks[row].solo = !g_state.tracks[row].solo;
            }
        }
        Invalidate(window);
        return 0;
    }
    case WM_MOUSEMOVE: {
        if (GetCapture() == window && g_state.selected_note >= 0 &&
            g_state.selected_note < g_state.midi_note_count &&
            g_state.note_drag_mode != NoteDragMode::None) {
            const int x = static_cast<short>(LOWORD(l_param));
            const int y = static_cast<short>(HIWORD(l_param));
            const int dx = x - g_state.drag_start_x;
            const int dy = y - g_state.drag_start_y;
            const int beat_delta = dx >= 0 ? (dx + 21) / 42 : (dx - 21) / 42;
            const int key_delta = dy >= 0 ? (dy + 12) / 24 : (dy - 12) / 24;
            MidiNote& note = g_state.midi_notes[g_state.selected_note];
            if (g_state.note_drag_mode == NoteDragMode::Move) {
                note.beat = (std::max)(0, (std::min)(64 - note.length,
                    g_state.drag_original_beat + beat_delta));
                note.key = (std::max)(0, (std::min)(13,
                    g_state.drag_original_key + key_delta));
            } else if (g_state.note_drag_mode == NoteDragMode::Resize) {
                note.length = (std::max)(1, (std::min)(64 - g_state.drag_original_beat,
                    g_state.drag_original_length + beat_delta));
            } else if (g_state.note_drag_mode == NoteDragMode::Velocity) {
                RECT client{};
                GetClientRect(window, &client);
                const int velocity_top = 144 + 14 * 24 + 16;
                const int velocity_bottom = client.bottom - 68;
                const int range = (std::max)(1, velocity_bottom - velocity_top);
                note.velocity = (std::max)(1, (std::min)(127,
                    (velocity_bottom - y) * 127 / range));
            }
            Invalidate(window);
        }
        return 0;
    }
    case WM_LBUTTONUP:
        if (GetCapture() == window) {
            ReleaseCapture();
            g_state.note_drag_mode = NoteDragMode::None;
            Invalidate(window);
        }
        return 0;
    case WM_KEYDOWN: {
        if((GetKeyState(VK_CONTROL)&0x8000)!=0) {
            if(w_param=='Z'||w_param=='z') { undo_edit(window); return 0; }
            if(w_param=='Y'||w_param=='y') { redo_edit(window); return 0; }
            if(w_param=='S'||w_param=='s') { save_project_file(window); return 0; }
            if(w_param=='O'||w_param=='o') { load_project_file(window); return 0; }
            if(w_param=='E'||w_param=='e') { export_midi_file(window); return 0; }
            if(w_param=='I'||w_param=='i') { import_midi_file(window); return 0; }
            if(w_param=='R'||w_param=='r') { export_wav_file(window); return 0; }
        }
        const int k=static_cast<int>(w_param)&0xff;
        if((GetKeyState(VK_CONTROL)&0x8000)!=0&&(w_param==VK_UP||w_param==VK_DOWN)){
            g_state.octave_shift=(std::max)(-2,(std::min)(2,g_state.octave_shift+(w_param==VK_UP?1:-1)));
            Invalidate(window);return 0;
        }
        if(k<256&&g_state.held_notes[k]<0&&(l_param&(1LL<<30))==0){
            const int note=qwerty_to_midi(static_cast<WPARAM>(k),g_state.octave_shift);
            if(note>=0&&ensure_audio_stream()){
                g_state.held_notes[k]=note;g_state.held_start_ms[k]=GetTickCount64();
                g_state.held_start_bpm[k]=g_state.bpm;
                if(g_state.recording) {
                    if(g_midi_engine.position_frames()>0)
                        g_state.held_start_beats[k]=dxr::windows::quantize_playhead_recording_beat(g_midi_engine.position_beats(),g_state.recording_origin_beat);
                    else
                        g_state.held_start_beats[k]=dxr::windows::quantize_recording_start_beat(
                            g_state.held_start_ms[k]-g_state.recording_start_ms,g_state.held_start_bpm[k]);
                } else g_state.held_start_beats[k]=0;
                g_midi_engine.note_on(note);
            }
        }return 0;
    }
    case WM_KEYUP: {
        const int k=static_cast<int>(w_param)&0xff;
        if(k<256&&g_state.held_notes[k]>=0){
            const int note=g_state.held_notes[k];g_midi_engine.note_off(note);
            if(g_state.recording&&g_state.midi_note_count<static_cast<int>(g_state.midi_notes.size())){
                const ULONGLONG ms=GetTickCount64()-g_state.held_start_ms[k];
                const int len=(std::min)(64-g_state.held_start_beats[k],dxr::windows::quantize_recording_length_beats(ms,g_state.held_start_bpm[k]));
                const int row=72-note;
                if(row>=0&&row<14)g_state.midi_notes[g_state.midi_note_count++]=MidiNote{g_state.held_start_beats[k],row,len};
            }
            g_state.held_notes[k]=-1;Invalidate(window);
        }return 0;
    }
    case WM_KILLFOCUS:
        release_held_keys();
        g_state.note_drag_mode = NoteDragMode::None;
        if (GetCapture() == window) ReleaseCapture();
        return 0;
    case WM_RBUTTONDOWN: {
        if (g_state.view == View::PianoRoll) {
            const int x = LOWORD(l_param);
            const int y = HIWORD(l_param);
            if (x >= 244 && y >= 144) {
                const int beat = (x - 244) / 42;
                const int key = (y - 144) / 24;
                for (int i = g_state.midi_note_count - 1; i >= 0; --i) {
                    const MidiNote& note = g_state.midi_notes[i];
                    if (note.key == key && beat >= note.beat && beat < note.beat + note.length) {
                        push_undo();
                        for (int j = i; j + 1 < g_state.midi_note_count; ++j)
                            g_state.midi_notes[j] = g_state.midi_notes[j + 1];
                        --g_state.midi_note_count;
                        g_state.selected_note = -1;
                        break;
                    }
                }
                Invalidate(window);
            }
        }
        return 0;
    }
    case WM_DESTROY:
        KillTimer(window, 1);
        release_held_keys();
        g_state.count_in_active=false;g_state.recording=false;
        g_midi_engine.stop_transport();
        g_audio_backend.shutdown();
        g_audio_ready = false;
        save_ui_preferences();
        PostQuitMessage(0);
        return 0;
    default:
        return DefWindowProcW(window, message, w_param, l_param);
    }
}

}  // namespace

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int show_command) {
    static_assert(sizeof(void*) == 4, "DXR Plugin Studio Windows build must be x86.");

    WNDCLASSEXW window_class{};
    window_class.cbSize = sizeof(window_class);
    window_class.lpfnWndProc = WindowProcedure;
    window_class.hInstance = instance;
    window_class.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    window_class.hbrBackground = GetSysColorBrush(COLOR_WINDOW);
    window_class.lpszClassName = kWindowClass;
    window_class.style = CS_HREDRAW | CS_VREDRAW;

    if (!RegisterClassExW(&window_class)) return static_cast<int>(GetLastError());

    HWND window = CreateWindowExW(
        0, kWindowClass, kWindowTitle, WS_OVERLAPPEDWINDOW,
        CW_USEDEFAULT, CW_USEDEFAULT, 1180, 760,
        nullptr, nullptr, instance, nullptr);
    if (window == nullptr) return static_cast<int>(GetLastError());

    ShowWindow(window, show_command);
    UpdateWindow(window);

    MSG message{};
    while (GetMessageW(&message, nullptr, 0, 0) > 0) {
        TranslateMessage(&message);
        DispatchMessageW(&message);
    }
    return static_cast<int>(message.wParam);
}
