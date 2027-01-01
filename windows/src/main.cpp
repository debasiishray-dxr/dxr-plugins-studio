#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>

#include "dxr/core/core_version.h"

namespace {

constexpr wchar_t kWindowClass[] = L"DXRPluginStudioWindow";
constexpr wchar_t kWindowTitle[] = L"DXR Plugin Studio";

LRESULT CALLBACK WindowProcedure(HWND window,
                                 UINT message,
                                 WPARAM w_param,
                                 LPARAM l_param) {
    switch (message) {
    case WM_PAINT: {
        PAINTSTRUCT paint{};
        HDC device_context = BeginPaint(window, &paint);

        RECT client{};
        GetClientRect(window, &client);
        SetBkMode(device_context, TRANSPARENT);

        const wchar_t heading[] = L"DXR Plugin Studio";
        const wchar_t description[] =
            L"Windows native foundation - audio engine integration is the next phase.";

        RECT heading_rect = client;
        heading_rect.top += 48;
        heading_rect.left += 40;
        DrawTextW(device_context, heading, -1, &heading_rect,
                  DT_LEFT | DT_TOP | DT_SINGLELINE);

        RECT description_rect = client;
        description_rect.top += 92;
        description_rect.left += 40;
        DrawTextW(device_context, description, -1, &description_rect,
                  DT_LEFT | DT_TOP | DT_WORDBREAK);

        EndPaint(window, &paint);
        return 0;
    }
    case WM_DESTROY:
        PostQuitMessage(0);
        return 0;
    default:
        return DefWindowProcW(window, message, w_param, l_param);
    }
}

}  // namespace

int WINAPI wWinMain(HINSTANCE instance,
                    HINSTANCE,
                    PWSTR,
                    int show_command) {
    static_assert(sizeof(void*) == 4,
                  "DXR Plugin Studio Windows build must be x86.");

    WNDCLASSEXW window_class{};
    window_class.cbSize = sizeof(window_class);
    window_class.lpfnWndProc = WindowProcedure;
    window_class.hInstance = instance;
    window_class.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    window_class.hbrBackground = GetSysColorBrush(COLOR_WINDOW);
    window_class.lpszClassName = kWindowClass;

    if (!RegisterClassExW(&window_class)) {
        return static_cast<int>(GetLastError());
    }

    HWND window = CreateWindowExW(
        0,
        kWindowClass,
        kWindowTitle,
        WS_OVERLAPPEDWINDOW,
        CW_USEDEFAULT,
        CW_USEDEFAULT,
        960,
        640,
        nullptr,
        nullptr,
        instance,
        nullptr
    );

    if (window == nullptr) {
        return static_cast<int>(GetLastError());
    }

    ShowWindow(window, show_command);
    UpdateWindow(window);

    MSG message{};
    while (GetMessageW(&message, nullptr, 0, 0) > 0) {
        TranslateMessage(&message);
        DispatchMessageW(&message);
    }

    return static_cast<int>(message.wParam);
}
