#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <bcrypt.h>
#include <msi.h>
#include <msiquery.h>
#include <shlobj.h>

#include <algorithm>
#include <array>
#include <string>
#include <string_view>

namespace {
HINSTANCE module;
constexpr wchar_t purgeProperty[] = L"DYONTOP_PURGE_DATA";
constexpr int cleanCheckbox = 1001;
constexpr int cleanAndUninstall = 3;

struct DriverCache {
    const wchar_t* file;
    const char* sha256;
    LONG size;
};

// Generated from the catalog that downloads and verifies these files in Studio.
#include "driver-cache.inc"

class FileHandle {
public:
    explicit FileHandle(HANDLE value) : value(value) {}
    ~FileHandle() { if (valid()) CloseHandle(value); }
    FileHandle(const FileHandle&) = delete;
    FileHandle& operator=(const FileHandle&) = delete;
    bool valid() const { return value != INVALID_HANDLE_VALUE; }
    HANDLE get() const { return value; }

private:
    HANDLE value;
};

INT_PTR CALLBACK removalDialog(HWND window, UINT message, WPARAM command, LPARAM) {
    if (message == WM_CLOSE) {
        EndDialog(window, IDCANCEL);
        return TRUE;
    }
    if (message != WM_COMMAND) return FALSE;
    switch (LOWORD(command)) {
    case IDOK:
        EndDialog(window, IsDlgButtonChecked(window, cleanCheckbox) == BST_CHECKED ? cleanAndUninstall : IDOK);
        return TRUE;
    case IDCANCEL:
        EndDialog(window, IDCANCEL);
        return TRUE;
    default:
        return FALSE;
    }
}

bool inChinese() { return PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_CHINESE; }

bool missing(DWORD code) { return code == ERROR_FILE_NOT_FOUND || code == ERROR_PATH_NOT_FOUND; }

FileHandle openDirectory(const std::wstring& path) {
    // Keep this handle open without sharing deletion while inspecting its contents.
    return FileHandle(CreateFileW(path.c_str(), DELETE | FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE,
        nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
}

bool regularDirectory(HANDLE directory) {
    BY_HANDLE_FILE_INFORMATION info{};
    constexpr DWORD attributes = FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT;
    return GetFileInformationByHandle(directory, &info) && (info.dwFileAttributes & attributes) == FILE_ATTRIBUTE_DIRECTORY;
}

bool removeFile(HANDLE file) {
    FILE_DISPOSITION_INFO disposition{TRUE};
    return SetFileInformationByHandle(file, FileDispositionInfo, &disposition, sizeof(disposition)) != FALSE;
}

template <typename IsOwned>
bool cleanFile(const std::wstring& path, IsOwned isOwned) {
    FileHandle file(CreateFileW(path.c_str(), GENERIC_READ | DELETE, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
        FILE_FLAG_OPEN_REPARSE_POINT, nullptr));
    if (!file.valid()) return missing(GetLastError());
    BY_HANDLE_FILE_INFORMATION info{};
    if (!GetFileInformationByHandle(file.get(), &info)) return false;
    if ((info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) || info.nNumberOfLinks != 1) {
        return true;
    }
    return !isOwned(file.get()) || removeFile(file.get());
}

std::string readSmallFile(HANDLE file, DWORD limit) {
    LARGE_INTEGER size{};
    if (!GetFileSizeEx(file, &size) || size.QuadPart <= 0 || size.QuadPart > limit) return {};
    std::string bytes(static_cast<size_t>(size.QuadPart), '\0');
    DWORD count = 0;
    if (!ReadFile(file, bytes.data(), static_cast<DWORD>(bytes.size()), &count, nullptr) || count != bytes.size()) return {};
    return bytes;
}

bool hasZipEntry(const std::string& archive, std::string_view name) {
    // The entry names are uncompressed in the local ZIP headers.
    for (size_t pos = archive.find("PK\x03\x04"); pos != std::string::npos; pos = archive.find("PK\x03\x04", pos + 4)) {
        constexpr size_t header = 30;
        if (archive.size() - pos < header + name.size()) return false;
        unsigned int length = static_cast<unsigned char>(archive[pos + 26]) |
            (static_cast<unsigned char>(archive[pos + 27]) << 8);
        if (length == name.size() && archive.compare(pos + header, name.size(), name) == 0) return true;
    }
    return false;
}

bool savedWorkspace(HANDLE file) {
    const auto bytes = readSmallFile(file, 1024 * 1024);
    return bytes.compare(0, 4, "PK\x03\x04") == 0 && hasZipEntry(bytes, "business.json") &&
        hasZipEntry(bytes, "orders.properties") && (hasZipEntry(bytes, "orders.obda") || hasZipEntry(bytes, "orders.r2rml.ttl"));
}

bool workspaceCatalogue(HANDLE file) {
    const auto bytes = readSmallFile(file, 32 * 1024 * 1024);
    return bytes.compare(0, 4, "PK\x03\x04") == 0 && hasZipEntry(bytes, "studio-workspaces.json");
}

bool preferences(HANDLE file) {
    const auto bytes = readSmallFile(file, 4096);
    return bytes.find("\nstudio.preferences.version=1\n") != std::string::npos ||
        bytes.find("\nstudio.preferences.version=1\r\n") != std::string::npos;
}

bool cachedDriver(HANDLE file, const DriverCache& driver) {
    // A matching filename alone cannot establish that the file is Studio's downloaded JAR.
    LARGE_INTEGER size{};
    if (!GetFileSizeEx(file, &size) || size.QuadPart != driver.size) return false;
    BCRYPT_ALG_HANDLE algorithm = nullptr;
    if (BCryptOpenAlgorithmProvider(&algorithm, BCRYPT_SHA256_ALGORITHM, nullptr, 0) < 0) return false;
    BCRYPT_HASH_HANDLE hash = nullptr;
    bool ok = BCryptCreateHash(algorithm, &hash, nullptr, 0, nullptr, 0, 0) >= 0;
    std::array<UCHAR, 65536> buffer{};
    while (ok) {
        DWORD count = 0;
        ok = ReadFile(file, buffer.data(), static_cast<DWORD>(buffer.size()), &count, nullptr) != FALSE;
        if (!ok || count == 0) break;
        ok = BCryptHashData(hash, buffer.data(), count, 0) >= 0;
    }
    std::array<UCHAR, 32> digest{};
    if (ok) ok = BCryptFinishHash(hash, digest.data(), static_cast<ULONG>(digest.size()), 0) >= 0;
    if (hash) BCryptDestroyHash(hash);
    BCryptCloseAlgorithmProvider(algorithm, 0);
    if (!ok) return false;
    constexpr char hex[] = "0123456789abcdef";
    for (size_t index = 0; index < digest.size(); index++) {
        if (driver.sha256[index * 2] != hex[digest[index] >> 4] || driver.sha256[index * 2 + 1] != hex[digest[index] & 15]) return false;
    }
    return true;
}

bool cleanData() {
    PWSTR local = nullptr;
    HANDLE token = nullptr;
    // A commit custom action impersonates the uninstalling user, including an elevated MSI session.
    OpenThreadToken(GetCurrentThread(), TOKEN_QUERY | TOKEN_IMPERSONATE, TRUE, &token);
    const auto result = SHGetKnownFolderPath(FOLDERID_LocalAppData, 0, token, &local);
    if (token) CloseHandle(token);
    if (FAILED(result)) return false;
    const std::wstring data = std::wstring(local) + L"\\Dy-Ontop";
    CoTaskMemFree(local);
    const auto root = openDirectory(data);
    if (!root.valid()) return missing(GetLastError());
    if (!regularDirectory(root.get())) return false;

    bool complete = cleanFile(data + L"\\business-workspace.zip", savedWorkspace);
    complete = cleanFile(data + L"\\desktop-workspaces.zip", workspaceCatalogue) && complete;
    complete = cleanFile(data + L"\\desktop-preferences.properties", preferences) && complete;
    const auto drivers = data + L"\\drivers";
    {
        const auto directory = openDirectory(drivers);
        if (directory.valid() && regularDirectory(directory.get())) {
            for (const auto& driver : driverCache) {
                complete = cleanFile(drivers + L"\\" + driver.file, [&](HANDLE file) {
                    return cachedDriver(file, driver);
                }) && complete;
            }
            removeFile(directory.get()); // Only succeeds when it is empty.
        } else if (!directory.valid() && !missing(GetLastError())) {
            complete = false;
        }
    }
    {
        const auto samples = openDirectory(data + L"\\examples");
        if (samples.valid() && regularDirectory(samples.get())) removeFile(samples.get());
    }
    removeFile(root.get()); // Databases, exported ZIPs and any other files keep the folder in place.
    return complete;
}
}

BOOL WINAPI DllMain(HINSTANCE instance, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) module = instance;
    return TRUE;
}

extern "C" __declspec(dllexport) UINT __stdcall DyOntopRemovalOptions(MSIHANDLE installer) {
    const auto result = DialogBoxParamW(module, MAKEINTRESOURCEW(inChinese() ? 102 : 101), GetActiveWindow(), removalDialog, 0);
    if (result != IDOK && result != cleanAndUninstall) return ERROR_INSTALL_USEREXIT;
    return MsiSetPropertyW(installer, purgeProperty, result == cleanAndUninstall ? L"1" : L"");
}

extern "C" __declspec(dllexport) UINT __stdcall DyOntopCleanData(MSIHANDLE installer) {
    if (!cleanData()) {
        MSIHANDLE record = MsiCreateRecord(0);
        MsiRecordSetStringW(record, 0, inChinese() ? L"部分 Studio 本地数据无法清理，已保留。" :
            L"Some Studio local files could not be removed and were kept.");
        MsiProcessMessage(installer, INSTALLMESSAGE_WARNING, record);
        MsiCloseHandle(record);
    }
    return ERROR_SUCCESS;
}
