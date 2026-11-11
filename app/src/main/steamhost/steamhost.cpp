// Small stand-in for steam.exe. It loads the pinned steamclient.dll, signs in
// with the session the app already stored, and starts the game. It never starts
// steamwebhelper.
//
// Rebuild from this directory:
//   i686-w64-mingw32-g++ -O2 -s -static -mwindows -o steamhost.exe steamhost.cpp

#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

struct CallbackMsg {
    int user;
    int id;
    void* param;
    int size;
};

typedef void* (__cdecl* CreateInterfaceFn)(const char* name, int* code);
typedef int (__cdecl* CreateGlobalUserFn)(int* pipe);
typedef void (__cdecl* LogOnFn)(int user, int pipe, uint32_t idLo, uint32_t idHi);
typedef int (__cdecl* LoggedOnFn)(int user, int pipe);
typedef int (__cdecl* GetCallbackFn)(int pipe, CallbackMsg* msg);
typedef void (__cdecl* FreeCallbackFn)(int pipe);
typedef void* (__attribute__((thiscall)) *GetUserFn)(void* self, int user, int pipe);
typedef void (__attribute__((thiscall)) *SetTokenFn)(void* self, const char* token, const char* account);

static char gAccount[256];
static char gToken[8192];
static char gSteamId[32];
static char gAppId[32];
static char gClient[MAX_PATH];
static char gGameDir[MAX_PATH];
static char gCommand[2048];
static char gFiles[16];
static char gLogPath[MAX_PATH];
static char gStatusPath[MAX_PATH];
static FILE* gLog;

static void logLine(const char* text) {
    if (!gLog) return;
    fputs(text, gLog);
    fputc('\n', gLog);
    fflush(gLog);
}

// The game's steamclient only learns the app id from its own environment or
// from steam_appid.txt in the working directory. winhandler starts the game
// from a process that does not have SteamAppId, so the file has to be there.
static void writeAppIdFile() {
    if (!gAppId[0] || !gGameDir[0]) return;
    char path[MAX_PATH + 32];
    snprintf(path, sizeof(path), "%s\\steam_appid.txt", gGameDir);
    HANDLE file = CreateFileA(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (file == INVALID_HANDLE_VALUE) {
        logLine("appid file not written");
        return;
    }
    DWORD written = 0;
    WriteFile(file, gAppId, (DWORD)strlen(gAppId), &written, NULL);
    WriteFile(file, "\r\n", 2, &written, NULL);
    CloseHandle(file);
    logLine("appid file written");
}

// Workshop content is not downloaded while this client has no install record.
// Age of Empires II HD then stays on Validating Subscriptions: it is waiting
// for the subscribed "hostsetting" mod, and that job never starts.
// These are the public depots already stored next to the client, so Steam
// fetches the mod instead of downloading the game again.
static void writeInstallRecord() {
    if (strcmp(gAppId, "221380") != 0 || !gClient[0]) return;
    char path[MAX_PATH];
    snprintf(path, sizeof(path), "%s\\steamapps\\appmanifest_221380.acf", gClient);
    // The launcher writes the current build before the game starts. Do not
    // replace that record with this pinned Age of Empires snapshot.
    if (GetFileAttributesA(path) != INVALID_FILE_ATTRIBUTES) return;
    FILE* file = fopen(path, "wb");
    if (!file) {
        logLine("install record not written");
        return;
    }
    fputs(
        "\"AppState\"\n"
        "{\n"
        "\t\"appid\"\t\t\"221380\"\n"
        "\t\"Universe\"\t\t\"1\"\n"
        "\t\"name\"\t\t\"Age of Empires II: HD Edition\"\n"
        "\t\"StateFlags\"\t\t\"4\"\n"
        "\t\"installdir\"\t\t\"Age2HD\"\n"
        "\t\"LastUpdated\"\t\t\"1793801877\"\n"
        "\t\"SizeOnDisk\"\t\t\"4800854554\"\n"
        "\t\"buildid\"\t\t\"3062235\"\n"
        "\t\"LastOwner\"\t\t\"165937358\"\n"
        "\t\"UpdateResult\"\t\t\"0\"\n"
        "\t\"BytesToDownload\"\t\t\"0\"\n"
        "\t\"BytesDownloaded\"\t\t\"0\"\n"
        "\t\"BytesToStage\"\t\t\"0\"\n"
        "\t\"BytesStaged\"\t\t\"0\"\n"
        "\t\"AutoUpdateBehavior\"\t\t\"1\"\n"
        "\t\"InstalledDepots\"\n"
        "\t{\n"
        "\t\t\"221381\"\n"
        "\t\t{\n"
        "\t\t\t\"manifest\"\t\t\"1823527930179156287\"\n"
        "\t\t\t\"size\"\t\t\"3426235571\"\n"
        "\t\t}\n"
        "\t\t\"221382\"\n"
        "\t\t{\n"
        "\t\t\t\"manifest\"\t\t\"8783723155641077818\"\n"
        "\t\t\t\"size\"\t\t\"6922925\"\n"
        "\t\t}\n"
        "\t\t\"221385\"\n"
        "\t\t{\n"
        "\t\t\t\"manifest\"\t\t\"4586626103938331242\"\n"
        "\t\t\t\"size\"\t\t\"708893400\"\n"
        "\t\t}\n"
        "\t\t\"221389\"\n"
        "\t\t{\n"
        "\t\t\t\"manifest\"\t\t\"3733794809018747474\"\n"
        "\t\t\t\"size\"\t\t\"383564545\"\n"
        "\t\t}\n"
        "\t\t\"221395\"\n"
        "\t\t{\n"
        "\t\t\t\"manifest\"\t\t\"8605037657018259986\"\n"
        "\t\t\t\"size\"\t\t\"275238113\"\n"
        "\t\t}\n"
        "\t}\n"
        "\t\"MountedDepots\"\n"
        "\t{\n"
        "\t\t\"221381\"\t\t\"1823527930179156287\"\n"
        "\t\t\"221382\"\t\t\"8783723155641077818\"\n"
        "\t\t\"221385\"\t\t\"4586626103938331242\"\n"
        "\t\t\"221389\"\t\t\"3733794809018747474\"\n"
        "\t\t\"221395\"\t\t\"8605037657018259986\"\n"
        "\t}\n"
        "\t\"UserConfig\"\n"
        "\t{\n"
        "\t\t\"language\"\t\t\"english\"\n"
        "\t}\n"
        "\t\"MountedConfig\"\n"
        "\t{\n"
        "\t\t\"language\"\t\t\"english\"\n"
        "\t}\n"
        "}\n",
        file);
    fclose(file);
    logLine("install record written");
}

static void setStatus(const char* word) {
    FILE* file = fopen(gStatusPath, "wb");
    if (!file) return;
    fputs(word, file);
    fclose(file);
}

static void trim(char* text) {
    size_t length = strlen(text);
    while (length && (text[length - 1] == '\r' || text[length - 1] == '\n' || text[length - 1] == ' ')) {
        text[--length] = 0;
    }
}

static int loadConfig(const char* path) {
    FILE* file = fopen(path, "rb");
    if (!file) return 0;
    char line[9000];
    while (fgets(line, sizeof(line), file)) {
        char* eq = strchr(line, '=');
        if (!eq) continue;
        *eq = 0;
        char* value = eq + 1;
        trim(line);
        trim(value);
        if (strcmp(line, "account") == 0) strncpy(gAccount, value, sizeof(gAccount) - 1);
        else if (strcmp(line, "token") == 0) strncpy(gToken, value, sizeof(gToken) - 1);
        else if (strcmp(line, "steamid") == 0) strncpy(gSteamId, value, sizeof(gSteamId) - 1);
        else if (strcmp(line, "appid") == 0) strncpy(gAppId, value, sizeof(gAppId) - 1);
        else if (strcmp(line, "client") == 0) strncpy(gClient, value, sizeof(gClient) - 1);
        else if (strcmp(line, "gamedir") == 0) strncpy(gGameDir, value, sizeof(gGameDir) - 1);
        else if (strcmp(line, "command") == 0) strncpy(gCommand, value, sizeof(gCommand) - 1);
        else if (strcmp(line, "files") == 0) strncpy(gFiles, value, sizeof(gFiles) - 1);
    }
    fclose(file);
    return gAccount[0] && gToken[0] && gClient[0] && gCommand[0];
}

// The token is only needed to sign in. Drop that line before steamclient loads.
static void dropTokenLine(const char* path) {
    FILE* in = fopen(path, "rb");
    if (!in) return;
    char kept[65536];
    size_t used = 0;
    char line[9000];
    int skipping = 0;
    while (fgets(line, sizeof(line), in)) {
        size_t n = strlen(line);
        int complete = n > 0 && line[n - 1] == '\n';
        if (!skipping && strncmp(line, "token=", 6) == 0) {
            skipping = !complete;
            continue;
        }
        if (skipping) {
            skipping = !complete;
            continue;
        }
        if (used + n >= sizeof(kept)) break;
        memcpy(kept + used, line, n);
        used += n;
    }
    fclose(in);
    FILE* out = fopen(path, "wb");
    if (!out) return;
    if (used > 0) fwrite(kept, 1, used, out);
    fclose(out);
}

// The login method is not exported. steamclient's own call site for SetLoginToken
// loads a vtable slot and calls it. That slot moves when the client build changes,
// so it is read from the loaded library instead of being hardcoded.
static int findSetLoginTokenSlot(HMODULE module) {
    auto base = (const uint8_t*)module;
    auto dos = (const IMAGE_DOS_HEADER*)base;
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return -1;
    auto nt = (const IMAGE_NT_HEADERS32*)(base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return -1;
    auto section = IMAGE_FIRST_SECTION(nt);
    const uint8_t* name = nullptr;
    for (unsigned i = 0; i < nt->FileHeader.NumberOfSections && !name; i++) {
        const uint8_t* start = base + section[i].VirtualAddress;
        size_t size = section[i].Misc.VirtualSize;
        const char needle[] = "SetLoginToken";
        if (size < sizeof(needle)) continue;
        for (size_t offset = 0; offset + sizeof(needle) <= size; offset++) {
            if (memcmp(start + offset, needle, sizeof(needle)) == 0) {
                name = start + offset;
                break;
            }
        }
    }
    if (!name) return -1;
    uint32_t address = (uint32_t)(uintptr_t)name;
    for (unsigned i = 0; i < nt->FileHeader.NumberOfSections; i++) {
        if ((section[i].Characteristics & IMAGE_SCN_MEM_EXECUTE) == 0) continue;
        const uint8_t* start = base + section[i].VirtualAddress;
        size_t size = section[i].Misc.VirtualSize;
        for (size_t offset = 0; offset + 4 < size; offset++) {
            uint32_t value;
            memcpy(&value, start + offset, 4);
            if (value != address) continue;
            size_t end = offset + 0x100;
            if (end > size) end = size;
            for (size_t cursor = offset; cursor + 8 < end; cursor++) {
                if (start[cursor] != 0x8B || start[cursor + 1] != 0x80) continue;
                if (start[cursor + 5] != 0x00 || start[cursor + 6] != 0xFF || start[cursor + 7] != 0xD0) continue;
                uint32_t slot;
                memcpy(&slot, start + cursor + 2, 4);
                if (slot == 0 || (slot % 4) != 0 || slot >= 0x2000) continue;
                return (int)(slot / 4);
            }
        }
    }
    return -1;
}

static void rememberInstallPath() {
    HKEY key;
    if (RegCreateKeyExA(HKEY_CURRENT_USER, "Software\\Valve\\Steam", 0, NULL, 0,
            KEY_SET_VALUE, NULL, &key, NULL) == ERROR_SUCCESS) {
        RegSetValueExA(key, "SteamPath", 0, REG_SZ, (const BYTE*)gClient, (DWORD)strlen(gClient) + 1);
        RegCloseKey(key);
    }
    if (RegCreateKeyExA(HKEY_CURRENT_USER, "Software\\Valve\\Steam\\ActiveProcess", 0, NULL, 0,
            KEY_SET_VALUE, NULL, &key, NULL) == ERROR_SUCCESS) {
        DWORD pid = GetCurrentProcessId();
        RegSetValueExA(key, "pid", 0, REG_DWORD, (const BYTE*)&pid, sizeof(pid));
        RegCloseKey(key);
    }
}

static void splitSteamId(uint32_t* lo, uint32_t* hi) {
    unsigned long long id = _strtoui64(gSteamId[0] ? gSteamId : "0", NULL, 10);
    *lo = (uint32_t)id;
    *hi = (uint32_t)(id >> 32);
}

static void pumpMessages() {
    for (int i = 0; i < 32; i++) {
        MSG message;
        if (!PeekMessageA(&message, NULL, 0, 0, PM_REMOVE)) break;
        TranslateMessage(&message);
        DispatchMessageA(&message);
    }
}

static bool pump(int pipe, GetCallbackFn getCallback, FreeCallbackFn freeCallback) {
    // A callback that arrives as fast as it is freed would keep the wait loop from
    // ever noticing that sign-in finished, or that it failed.
    pumpMessages();
    bool any = false;
    for (int i = 0; i < 32; i++) {
        CallbackMsg callback;
        if (!getCallback(pipe, &callback)) break;
        freeCallback(pipe);
        any = true;
    }
    return any;
}

static void fail(const char* reason) {
    logLine(reason);
    setStatus("failed");
    MessageBoxA(NULL, "Steam could not sign in. The game was not started.", "Steam", MB_OK | MB_ICONWARNING);
}

int WINAPI WinMain(HINSTANCE, HINSTANCE, LPSTR commandLine, int) {
    char configPath[MAX_PATH];
    strncpy(configPath, commandLine && commandLine[0] ? commandLine : "C:\\shost.dat", sizeof(configPath) - 1);
    configPath[sizeof(configPath) - 1] = 0;
    trim(configPath);
    if (configPath[0] == '"') {
        memmove(configPath, configPath + 1, strlen(configPath));
        char* quote = strchr(configPath, '"');
        if (quote) *quote = 0;
    }

    strncpy(gLogPath, "C:\\steam-host.log", sizeof(gLogPath) - 1);
    strncpy(gStatusPath, "C:\\steam-host.status", sizeof(gStatusPath) - 1);
    gLog = fopen(gLogPath, "wb");
    setStatus("entering");
    if (!loadConfig(configPath)) {
        fail("The launch file is missing an account, token, client path, or game.");
        return 1;
    }
    dropTokenLine(configPath);
    logLine(gAccount);
    logLine(gAppId);
    writeInstallRecord();
    if (strcmp(gFiles, "bad") == 0) {
        logLine("game files incomplete");
        setStatus("failed");
        MessageBoxA(NULL, "This game's download is incomplete. Open Steam and install it again.", "Steam", MB_OK | MB_ICONWARNING);
        if (gLog) fclose(gLog);
        return 1;
    }

    rememberInstallPath();
    SetDllDirectoryA(gClient);
    char libraryPath[MAX_PATH];
    snprintf(libraryPath, sizeof(libraryPath), "%s\\steamclient.dll", gClient);
    HMODULE library = LoadLibraryA(libraryPath);
    if (!library) {
        fail("steamclient.dll did not load.");
        return 1;
    }

    int slot = findSetLoginTokenSlot(library);
    char slotText[64];
    snprintf(slotText, sizeof(slotText), "login slot %d", slot);
    logLine(slotText);
    if (slot < 0) {
        fail("This Steam client build has no usable sign-in method.");
        return 1;
    }

    auto createInterface = (CreateInterfaceFn)GetProcAddress(library, "CreateInterface");
    auto createGlobalUser = (CreateGlobalUserFn)GetProcAddress(library, "Steam_CreateGlobalUser");
    auto logOn = (LogOnFn)GetProcAddress(library, "Steam_LogOn");
    auto loggedOn = (LoggedOnFn)GetProcAddress(library, "Steam_BLoggedOn");
    auto getCallback = (GetCallbackFn)GetProcAddress(library, "Steam_BGetCallback");
    auto freeCallback = (FreeCallbackFn)GetProcAddress(library, "Steam_FreeLastCallback");
    if (!createInterface || !createGlobalUser || !logOn || !loggedOn || !getCallback || !freeCallback) {
        fail("steamclient.dll is missing the session exports.");
        return 1;
    }

    void* engine = createInterface("CLIENTENGINE_INTERFACE_VERSION005", NULL);
    if (!engine) {
        fail("The Steam engine interface is missing.");
        return 1;
    }

    int pipe = 0;
    int user = createGlobalUser(&pipe);
    snprintf(slotText, sizeof(slotText), "user %d pipe %d", user, pipe);
    logLine(slotText);
    if (!user || !pipe) {
        fail("The Steam session pipe was not created.");
        return 1;
    }

    void** engineTable = *(void***)engine;
    // Steam_LogOn in this client reaches the user object through engine slot 8.
    auto getUser = (GetUserFn)engineTable[8];
    void* clientUser = getUser(engine, user, pipe);
    if (!clientUser) {
        fail("The Steam user interface is missing.");
        return 1;
    }

    setStatus("connecting");
    void** userTable = *(void***)clientUser;
    auto setToken = (SetTokenFn)userTable[slot];
    // The first argument is the refresh token. Passing the account there makes
    // Steam try an empty JWT and reject the password.
    setToken(clientUser, gToken, gAccount);
    SecureZeroMemory(gToken, sizeof(gToken));
    uint32_t idLo = 0;
    uint32_t idHi = 0;
    splitSteamId(&idLo, &idHi);
    logOn(user, pipe, idLo, idHi);

    int signedIn = 0;
    for (int attempt = 0; attempt < 2000; attempt++) {
        pump(pipe, getCallback, freeCallback);
        if (loggedOn(user, pipe)) {
            signedIn = 1;
            break;
        }
        Sleep(10);
    }
    logLine(signedIn ? "signed in" : "not signed in");
    if (!signedIn) {
        fail("The session did not sign in.");
        return 1;
    }

    if (gAppId[0]) {
        SetEnvironmentVariableA("SteamAppId", gAppId);
        SetEnvironmentVariableA("SteamGameId", gAppId);
    }
    writeAppIdFile();
    // Install and ticket jobs arrive after logon. Starting the game in that
    // window makes it see an unfinished update and exit. The next launch then
    // works, because those jobs finished while the first one was open.
    logLine("settling");
    int quiet = 0;
    for (int i = 0; i < 80 && quiet < 10; i++) {
        if (pump(pipe, getCallback, freeCallback)) quiet = 0;
        else quiet++;
        Sleep(100);
    }
    logLine("settled");
    setStatus("launching");
    STARTUPINFOA startup;
    PROCESS_INFORMATION process;
    memset(&startup, 0, sizeof(startup));
    startup.cb = sizeof(startup);
    memset(&process, 0, sizeof(process));
    char* mutableCommand = _strdup(gCommand);
    if (!CreateProcessA(NULL, mutableCommand, NULL, NULL, FALSE, 0, NULL, NULL, &startup, &process)) {
        fail("The game did not start.");
        free(mutableCommand);
        return 1;
    }
    free(mutableCommand);
    logLine("game started");

    // The game reads its own pipe. This one still has to be drained or the
    // client's workshop jobs stop short of posting the game's result.
    for (;;) {
        pump(pipe, getCallback, freeCallback);
        if (WaitForSingleObject(process.hProcess, 10) != WAIT_TIMEOUT) break;
    }
    DWORD code = 0;
    GetExitCodeProcess(process.hProcess, &code);
    CloseHandle(process.hThread);
    CloseHandle(process.hProcess);
    char exitText[64];
    snprintf(exitText, sizeof(exitText), "game exited %lu", (unsigned long)code);
    logLine(exitText);
    if (gLog) fclose(gLog);
    return 0;
}
