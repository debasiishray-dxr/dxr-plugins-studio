#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>

#include "wasapi_audio_backend.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <array>
#include <string>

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
};

enum class View { Arrangement, Mixer, PianoRoll };

struct AppState {
    View view = View::Arrangement;
    bool playing = false;
    int selected_track = 0;
    int track_count = 4;
    std::array<MidiNote, 128> midi_notes{};
    int midi_note_count = 0;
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

class TestToneEngine final : public dxr::core::MixerEngine {
public:
    void set_enabled(bool enabled) noexcept { enabled_.store(enabled, std::memory_order_relaxed); }
    void configure_output_format(std::uint32_t sample_rate, std::uint16_t) noexcept override {
        sample_rate_.store(sample_rate == 0 ? 48000 : sample_rate, std::memory_order_relaxed);
    }
    void process(float* output, std::size_t frame_count, std::uint16_t channels) noexcept override {
        if (output == nullptr || channels == 0) return;
        const bool enabled = enabled_.load(std::memory_order_relaxed);
        const std::uint32_t rate = sample_rate_.load(std::memory_order_relaxed);
        const float increment = 6.28318530718f * 440.0f / static_cast<float>(rate);
        for (std::size_t frame = 0; frame < frame_count; ++frame) {
            const float sample = enabled ? std::sin(phase_) * 0.12f : 0.0f;
            phase_ += increment;
            if (phase_ >= 6.28318530718f) phase_ -= 6.28318530718f;
            for (std::uint16_t channel = 0; channel < channels; ++channel)
                output[frame * channels + channel] = sample;
        }
    }
private:
    std::atomic<bool> enabled_{false};
    std::atomic<std::uint32_t> sample_rate_{48000};
    float phase_ = 0.0f;
};

TestToneEngine g_test_tone;
dxr::windows::WasapiAudioBackend g_audio_backend(&g_test_tone);
bool g_audio_ready = false;

COLORREF C(int r, int g, int b) { return RGB(r, g, b); }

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
    Panel(dc, x, y, w, h, active ? C(43, 112, 104) : C(48, 54, 65));
    Text(dc, label, x + 10, y + 6, active ? C(235, 255, 250) : C(205, 211, 220), 12, true);
}

void DrawHeader(HDC dc, int width) {
    Panel(dc, 0, 0, width, 48, C(25, 29, 36));
    Panel(dc, 0, 47, width, 1, C(53, 60, 72));
    Text(dc, L"DXR", 20, 12, C(91, 211, 178), 21, true);
    Text(dc, L"PLUGIN STUDIO", 67, 17, C(232, 236, 242), 12, true);
    Text(dc, L"FILE     EDIT     VIEW     TRACK     TOOLS     HELP", 250, 18, C(154, 163, 176), 11);
    Text(dc, L"WINDOWS x86  |  LOCAL PROJECT", width - 260, 18, C(116, 130, 147), 10, true);
}

void DrawTransport(HDC dc, int width) {
    Panel(dc, 0, 48, width, 54, C(32, 37, 46));
    Button(dc, 18, 60, 64, 30, g_state.playing ? L"PAUSE" : L"PLAY", g_state.playing);
    Button(dc, 90, 60, 58, 30, L"STOP");
    Button(dc, 156, 60, 58, 30, L"REC");
    Text(dc, L"00:00:00", 244, 65, C(237, 241, 247), 18, true);
    Text(dc, L"120.00 BPM", 390, 68, C(188, 198, 211), 12, true);
    Text(dc, L"4/4", 500, 68, C(188, 198, 211), 12, true);
    Text(dc, L"48 kHz  |  32-bit float", width - 235, 68, C(130, 146, 163), 11);
}

void DrawSidebar(HDC dc, int y, int height) {
    Panel(dc, 0, y, 190, height, C(29, 34, 42));
    Text(dc, L"PROJECT", 18, y + 18, C(130, 145, 162), 10, true);
    Text(dc, L"Untitled Project", 18, y + 43, C(229, 234, 241), 13, true);
    Stroke(dc, 14, y + 70, 176, y + 70, C(54, 62, 74));
    Text(dc, L"BROWSER", 18, y + 88, C(130, 145, 162), 10, true);
    const wchar_t* items[] = {L"  Instruments", L"  Audio Files", L"  Samples", L"  Presets", L"  Projects"};
    for (int i = 0; i < 5; ++i) {
        if (i == 0) Panel(dc, 8, y + 111 + i * 34, 174, 29, C(48, 61, 69));
        Text(dc, items[i], 18, y + 118 + i * 34,
             i == 0 ? C(113, 211, 181) : C(178, 187, 199), 12);
    }
    Stroke(dc, 14, y + 300, 176, y + 300, C(54, 62, 74));
    Text(dc, L"MASTER", 18, y + 318, C(130, 145, 162), 10, true);
    Panel(dc, 18, y + 344, 150, 7, C(49, 57, 69));
    Panel(dc, 18, y + 344, 112, 7, C(69, 177, 142));
    Text(dc, L"OUTPUT  -6.0 dB", 18, y + 361, C(159, 171, 185), 10);
}

void DrawTabs(HDC dc, int x, int y) {
    Panel(dc, x, y, 700, 42, C(34, 40, 49));
    Button(dc, x + 12, y + 6, 116, 30, L"ARRANGEMENT", g_state.view == View::Arrangement);
    Button(dc, x + 136, y + 6, 76, 30, L"MIXER", g_state.view == View::Mixer);
    Button(dc, x + 220, y + 6, 104, 30, L"PIANO ROLL", g_state.view == View::PianoRoll);
    Button(dc, x + 344, y + 6, 96, 30, L"+ ADD TRACK");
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
    const int playhead_x = grid_x + 8;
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
        Button(dc, cx + 7, y + height - 25, 28, 20, L"M");
    }
}

void DrawPianoRoll(HDC dc, int x, int y, int width, int height) {
    Panel(dc, x, y, width, height, C(25, 30, 38));
    const int key_width = 54;
    const int row_height = 28;
    const int beat_width = 42;
    const int rows = (std::min)(14, (height - 34) / row_height);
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
    for (int i = 0; i < g_state.midi_note_count; ++i) {
        const MidiNote& note = g_state.midi_notes[i];
        const int nx = x + key_width + note.beat * beat_width + 2;
        const int ny = y + note.key * row_height + 4;
        const int nw = note.length * beat_width - 4;
        Panel(dc, nx, ny, nw, row_height - 8, C(151, 112, 218));
        Panel(dc, nx + 3, ny + 3, (std::max)(1, nw - 6), 2, C(220, 205, 245));
    }
    Text(dc, L"LEFT CLICK: ADD 1-BEAT NOTE    RIGHT CLICK: DELETE NOTE",
         x + key_width + 12, y + height - 17, C(137, 151, 169), 9, true);
    wchar_t count_label[48]{};
    wsprintfW(count_label, L"NOTES: %d", g_state.midi_note_count);
    Text(dc, count_label, x + 8, y + height - 17, C(137, 151, 169), 9, true);
}

void DrawFooter(HDC dc, int width, int height) {
    Panel(dc, 0, height - 28, width, 28, C(25, 30, 37));
    Stroke(dc, 0, height - 28, width, height - 28, C(53, 61, 73));
    Text(dc, L"READY", 16, height - 20, C(101, 207, 166), 10, true);
    Text(dc, g_audio_ready ? L"WASAPI READY  |  PLAY = 440 Hz TEST TONE" : L"AUDIO DEVICE UNAVAILABLE",
         90, height - 20, g_audio_ready ? C(125, 190, 160) : C(226, 145, 112), 10);
    Text(dc, L"DXR STUDIOS", width - 112, height - 20, C(108, 122, 140), 10, true);
}

void Paint(HWND window) {
    PAINTSTRUCT ps{};
    HDC dc = BeginPaint(window, &ps);
    RECT client{};
    GetClientRect(window, &client);
    const int width = client.right;
    const int height = client.bottom;
    Panel(dc, 0, 0, width, height, C(24, 29, 36));
    DrawHeader(dc, width);
    DrawTransport(dc, width);
    const int content_y = 102;
    const int content_h = (std::max)(180, height - content_y - 28);
    DrawSidebar(dc, content_y, content_h);
    const int main_x = 190;
    DrawTabs(dc, main_x, content_y);
    const int view_y = content_y + 42;
    const int view_h = (std::max)(120, height - view_y - 28);
    const int view_w = (std::max)(400, width - main_x);
    if (g_state.view == View::Arrangement)
        DrawArrangement(dc, main_x, view_y, view_w, view_h);
    else if (g_state.view == View::Mixer)
        DrawMixer(dc, main_x, view_y, view_w, view_h);
    else
        DrawPianoRoll(dc, main_x, view_y, view_w, view_h);
    DrawFooter(dc, width, height);
    EndPaint(window, &ps);
}

void Invalidate(HWND window) { InvalidateRect(window, nullptr, TRUE); }

LRESULT CALLBACK WindowProcedure(HWND window, UINT message, WPARAM w_param, LPARAM l_param) {
    switch (message) {
    case WM_CREATE: {
        dxr::core::AudioFormat format{};
        format.sample_rate = 48000;
        format.channels = 2;
        format.bits_per_sample = 32;
        g_audio_ready = g_audio_backend.initialize(format);
        return 0;
    }
    case WM_PAINT:
        Paint(window);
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
        if (y >= 48 && y < 102 && x >= 18 && x < 82) {
            if (g_audio_ready && !g_state.playing) {
                g_test_tone.set_enabled(true);
                g_state.playing = g_audio_backend.start();
                if (!g_state.playing) g_test_tone.set_enabled(false);
            } else if (g_state.playing) {
                g_test_tone.set_enabled(false);
                g_audio_backend.stop();
                g_state.playing = false;
            }
        } else if (y >= 48 && y < 102 && x >= 90 && x < 148) {
            g_test_tone.set_enabled(false);
            g_audio_backend.stop();
            g_state.playing = false;
        } else if (y >= 102 && y < 144) {
            if (x >= 202 && x < 330) g_state.view = View::Arrangement;
            else if (x >= 326 && x < 414) g_state.view = View::Mixer;
            else if (x >= 410 && x < 540) g_state.view = View::PianoRoll;
            else if (x >= 534 && x < 650 && g_state.track_count < 8) {
                ++g_state.track_count;
                g_state.selected_track = g_state.track_count - 1;
            }
        } else if (g_state.view == View::PianoRoll && x >= 244 && y >= 144) {
            const int beat = (x - 244) / 42;
            const int key = (y - 144) / 28;
            if (beat >= 0 && beat < 64 && key >= 0 && key < 14 &&
                g_state.midi_note_count < static_cast<int>(g_state.midi_notes.size())) {
                g_state.midi_notes[g_state.midi_note_count++] = MidiNote{beat, key, 1};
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
    case WM_RBUTTONDOWN: {
        if (g_state.view == View::PianoRoll) {
            const int x = LOWORD(l_param);
            const int y = HIWORD(l_param);
            if (x >= 244 && y >= 144) {
                const int beat = (x - 244) / 42;
                const int key = (y - 144) / 28;
                for (int i = g_state.midi_note_count - 1; i >= 0; --i) {
                    const MidiNote& note = g_state.midi_notes[i];
                    if (note.key == key && beat >= note.beat && beat < note.beat + note.length) {
                        for (int j = i; j + 1 < g_state.midi_note_count; ++j)
                            g_state.midi_notes[j] = g_state.midi_notes[j + 1];
                        --g_state.midi_note_count;
                        break;
                    }
                }
                Invalidate(window);
            }
        }
        return 0;
    }
    case WM_DESTROY:
        g_test_tone.set_enabled(false);
        g_audio_backend.shutdown();
        g_audio_ready = false;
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
