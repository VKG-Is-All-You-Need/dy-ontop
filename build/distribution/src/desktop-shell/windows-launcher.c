#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <wchar.h>

static int show_error(const wchar_t *message)
{
    MessageBoxW(NULL, message, L"Dynamic Ontop Studio", MB_OK | MB_ICONERROR);
    return 1;
}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE previous, PWSTR arguments, int show)
{
    wchar_t folder[32768];
    DWORD length = GetModuleFileNameW(NULL, folder, ARRAYSIZE(folder));
    if (!length || length >= ARRAYSIZE(folder))
        return show_error(L"Could not locate the Dynamic Ontop Studio folder.");
    wchar_t *separator = wcsrchr(folder, L'\\');
    if (!separator)
        return show_error(L"Could not locate the Dynamic Ontop Studio folder.");
    *separator = L'\0';

    wchar_t runtime[32768];
    wchar_t command[32768];
    if (swprintf_s(runtime, ARRAYSIZE(runtime), L"%ls\\runtime\\Dynamic Ontop Studio.exe", folder) < 0 ||
        swprintf_s(command, ARRAYSIZE(command), L"\"%ls\" %ls", runtime, arguments) < 0)
        return show_error(L"The Dynamic Ontop Studio launch path is too long.");

    STARTUPINFOW startup = { sizeof(startup) };
    PROCESS_INFORMATION process = { 0 };
    if (!CreateProcessW(runtime, command, NULL, NULL, FALSE, 0, NULL, NULL, &startup, &process))
        return show_error(L"Could not start Dynamic Ontop Studio. Extract the entire ZIP to the same folder.");

    CloseHandle(process.hThread);
    DWORD exit_code = 1;
    if (WaitForSingleObject(process.hProcess, INFINITE) == WAIT_OBJECT_0)
        GetExitCodeProcess(process.hProcess, &exit_code);
    CloseHandle(process.hProcess);
    return (int)exit_code;
}
