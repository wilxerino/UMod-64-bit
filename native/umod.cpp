// libumod.so: lets the shell (umod.engine.NativeBackend) drive the Piano Tiles 2 3.1.0.1132 arm64 engine.
//
// The engine keeps its own logic. We start songs through its battle entry point, watch its state, answer the UI it
// tries to open, and serve skin files in place of its assets. Offsets are for one library build, checked at start.
// Everything except the asset functions, install() and poll() runs on the engine's GL thread.
#include <GLES2/gl2.h>
#include <android/asset_manager.h>
#include <dirent.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <sys/stat.h>

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <cstdio>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#include "hook.h"

namespace {

constexpr uint8_t kBuildId[20] = {0x8d, 0xe1, 0xce, 0x78, 0x23, 0xe8, 0x0b, 0x30, 0x97, 0x38,
                                  0xdc, 0xe8, 0x48, 0x18, 0x56, 0x33, 0x6c, 0x47, 0x68, 0x37};
uintptr_t base = 0;

template <class T> T& at(void* p, size_t off) { return *(T*)((char*)p + off); }
template <class R, class... A> R call(uintptr_t addr, A... a) { return ((R(*)(A...))(base + addr))(a...); }
template <class R, class... A> R vcall(void* o, size_t off, A... a) {
    return ((R(*)(void*, A...))at<void*>(*(void**)o, off))(o, a...);
}
void* global(uintptr_t addr) { return *(void**)(base + addr); }

// ---- engine facts ----

namespace fn {
constexpr uintptr_t kDirector = 0x1092498;      // Director::getInstance()
constexpr uintptr_t kWinSize = 0x109362C;       // Director::getWinSize()
constexpr uintptr_t kAudio = 0x1008468;         // SimpleAudioEngine::getInstance()
constexpr uintptr_t kNotifications = 0x10CE944; // __NotificationCenter::getInstance()
constexpr uintptr_t kPost = 0x10CEFC4;          // postNotification(const std::string&, Ref*)
constexpr uintptr_t kToNodeSpace = 0x104A798;   // Node::convertToNodeSpace(const Vec2&)
constexpr uintptr_t kFindSong = 0x82B798;       // song store: record for a mid
constexpr uintptr_t kFindChart = 0x776E10;     // chart store: (song id); +0xB8 is set once the file was read
constexpr uintptr_t kGotoBattle = 0x784B98;     // logic manager: (song id, 1, 0 normal or 1 for crowns, 0)
constexpr uintptr_t kGotoHome = 0x785968;       // logic manager: (UI id to open)
constexpr uintptr_t kGameState = 0x73BC00;      // state of the current run; special-theme flags at +0x90
constexpr uintptr_t kFileUtils = 0xF014B0;      // FileUtils::getInstance()
constexpr uintptr_t kResetGl = 0x10C9054;       // GL::invalidateStateCache()
constexpr uintptr_t kTextureCache = 0x1092AB4;  // Director::getTextureCache()
constexpr uintptr_t kReloadTexture = 0x10C8D6C; // TextureCache::reloadTexture(const std::string&)
constexpr uintptr_t kStateMachine = 0x4E9590;   // its instance; the current state is at +0x20
constexpr uintptr_t kDrawSolidRect = 0x103175C; // DrawNode: (const Vec2&, const Vec2&, const Color4F&)
constexpr uintptr_t kRelease = 0x10A1910;       // Ref::release()
constexpr uintptr_t kFindUi = 0xD27BC4;         // UI manager: open UI by id
constexpr uintptr_t kTouchBegin = 0xF05094, kTouchEnd = 0xF05110;  // JNI nativeTouchesBegin/End
}  // namespace fn
constexpr uintptr_t kCharts = 0x1935550;  // store of parsed charts
constexpr uintptr_t kDataManager = 0x19353E0, kBattleField = 0x1936CA8;
constexpr uintptr_t kHomeState = 0x17CB078;     // CGameHomeState vtable
constexpr uintptr_t kDeviceClass = 0x193AE68;  // cached low-end device test: 1 low-end (fewer effects), 2 normal
const char* const kEndRun = "observer_exitgame";  // notification that settles the run; ends in battleOver
const char* const kKeepRun = "observer_keepgame";  // what a revive posts: the board goes back to the missed tile and waits
constexpr int kRunning = 1, kRevived = 4;          // of the battle field's state at +0x48; 0 before the first tap
constexpr int kUiBattle = 0x102, kUiRevive = 0x101C, kUiIntro = 0x105, kUiHome = 0x201;

// ---- state shared with Java ----

enum Phase { kBooting = -1, kIdle, kLoading, kWaiting, kPlaying, kPaused, kOver, kMissed };  // kMissed: may be revived
std::atomic<int> phase{kBooting}, mid{0}, score{0}, tiles{0}, level{0}, serial{0};
std::atomic<float> tps{0}, maxTps{0}, progress{-1}, rate{1}, tileSpeed{1};
std::atomic<bool> hideHud{true}, noEffects{true}, autoplay{false}, endless{false}, revive{false};
float sinceLastTile = -1;  // seconds since a normal run hit its last tile; negative before that
bool skipIntro = false;
// A switch to a new board must finish before the next one starts, or the engine leaves the old state twice.
// A song of the game, or an imported chart that the engine plays in place of the host song's own: the engine only
// starts songs from its tables, but reads the chart from a file. It does so once per song and keeps both the text and
// the rows built from it, so both are marked as outdated whenever the host changes.
struct Request { int id = 0; std::string chart; std::vector<float> tempo; };
Request queued;          // to start after the one now loading (id 0: none)
std::vector<float> tempo;  // of the imported chart for every kTempoRows rows, relative to the host song's fixed speed
constexpr int kTempoRows = 4;
float rowsShown = 4;       // on the screen at once; fewer are taller and pass faster at the same song time
constexpr float kTiles = 4;  // tap tiles on top of each other that fill the screen, whatever the height of a row
float rowsDone = 0;        // how far the board has scrolled
float tempoNow() {
    if (tempo.empty()) return 1;
    size_t i = (size_t)(rowsDone / kTempoRows);
    return tempo[endless ? i % tempo.size() : std::min(i, tempo.size() - 1)];
}
constexpr int kHost = 120396;
constexpr const char* kHostChart = "res/song/iL.json";
std::string hostChart;   // file that replaces kHostChart; guarded by assetLock
bool cancelled = false;  // quit while loading

// ---- asset overrides ----

struct FakeAsset { std::string data; size_t pos = 0; };
std::mutex assetLock;
std::string overrideRoot;                    // files under it replace assets of the same path
std::unordered_set<std::string> overrides;
std::unordered_set<void*> fakes;
AAsset* (*o_open)(AAssetManager*, const char*, int);
int (*o_read)(AAsset*, void*, size_t);
void (*o_close)(AAsset*);
off_t (*o_length)(AAsset*);

void scan(const std::string& dir, const std::string& prefix) {
    DIR* d = opendir(dir.c_str());
    if (!d) return;
    while (dirent* e = readdir(d)) {
        std::string name = e->d_name;
        if (name == "." || name == "..") continue;
        struct stat st;
        std::string path = dir + "/" + name;
        if (stat(path.c_str(), &st)) continue;
        if (S_ISDIR(st.st_mode)) scan(path, prefix + name + "/");
        else overrides.insert(prefix + name);
    }
    closedir(d);
}

AAsset* h_open(AAssetManager* m, const char* name, int mode) {
    if (name) {
        std::lock_guard<std::mutex> g(assetLock);
        bool host = !hostChart.empty() && !strcmp(name, kHostChart);
        if (host || overrides.count(name)) {
            if (FILE* f = fopen(host ? hostChart.c_str() : (overrideRoot + "/" + name).c_str(), "rb")) {
                auto* a = new FakeAsset;
                char buf[16384];
                while (size_t n = fread(buf, 1, sizeof buf, f)) a->data.append(buf, n);
                bool ok = !ferror(f) && !a->data.empty();
                fclose(f);
                if (ok) { fakes.insert(a); return (AAsset*)a; }
                delete a;
            }
        }
    }
    return o_open(m, name, mode);
}
FakeAsset* fake(void* a) {
    std::lock_guard<std::mutex> g(assetLock);
    return fakes.count(a) ? (FakeAsset*)a : nullptr;
}
int h_read(AAsset* a, void* to, size_t n) {
    FakeAsset* f = fake(a);
    if (!f) return o_read(a, to, n);
    n = std::min(n, f->data.size() - f->pos);
    memcpy(to, f->data.data() + f->pos, n);
    f->pos += n;
    return (int)n;
}
off_t h_length(AAsset* a) {
    FakeAsset* f = fake(a);
    return f ? (off_t)f->data.size() : o_length(a);
}
void h_close(AAsset* a) {
    {
        std::lock_guard<std::mutex> g(assetLock);
        if (fakes.erase(a)) { delete (FakeAsset*)a; return; }
    }
    o_close(a);
}

// ---- driving the engine ----

bool& directorPaused() { return at<bool>(call<void*>(fn::kDirector), 0x1B8); }

void* logic() {
    void* data = global(kDataManager);
    return data ? at<void*>(data, 0x30) : nullptr;
}

void audio(size_t slot) { vcall<void>(call<void*>(fn::kAudio), slot); }
void pauseAudio() { audio(0x28); audio(0x98); }
void resumeAudio() { audio(0x30); audio(0xA8); }

// A std::string for the engine. gnustl's are copy-on-write: a pointer to characters preceded by {length, capacity,
// reference count}; a negative count makes the engine copy the characters instead of sharing ours.
struct EngineString {
    std::vector<int64_t> rep;
    const char* text;
    explicit EngineString(const std::string& s) : rep(3 + s.size() / 8 + 1) {
        rep[0] = rep[1] = (int64_t)s.size();
        rep[2] = -1;
        memcpy(&rep[3], s.data(), s.size());
        text = (const char*)&rep[3];
    }
};

void post(const char* name) {
    EngineString s(name);
    call<void>(fn::kPost, call<void*>(fn::kNotifications), &s.text, (void*)nullptr);
}

void setVisible(void* node, bool on) { if (node) vcall<void>(node, 0x160, on); }

void finish() {
    if (phase == kOver || phase == kIdle) return;
    directorPaused() = true;  // the board stays on screen, frozen, behind the results
    phase = kOver;
}

bool boardOpen = false;  // the loading that `queued` waits for is over
void (*o_uiOpen)(void*, int);
void h_uiOpen(void* manager, int id) {
    if (phase == kBooting && id == kUiIntro) {
        skipIntro = true;  // first launch only: an animation, then a tutorial. Everything is loaded by now
    } else if (id == kUiBattle) {
        o_uiOpen(manager, id);
        void* ui = call<void*>(fn::kFindUi, manager, id);
        if (hideHud) setVisible(ui, false);  // hidden widgets take no touches
        if (!queued.id) phase = cancelled ? kIdle : kWaiting;
        else boardOpen = true;
        cancelled = false;
    } else if (id == kUiRevive) {
        post(kEndRun);  // as its close button does
    }
    // Everything else (home, results, shop, rewards, tips, ...) is the shell's business.
}

// Called a moment after a miss, when the board has shown it. The engine's own version opens its revive dialog if its
// server settings and prices allow one, or settles the run.
void h_missed(void*) {
    if (phase != kPlaying && phase != kWaiting) return;
    if (!revive || autoplay || sinceLastTile >= 0 || !tiles) { post(kEndRun); return; }
    directorPaused() = true;
    phase = kMissed;
}

void (*o_battleOver)(void*);
void h_battleOver(void* settlement) {
    score = at<int>(settlement, 0x4C);
    o_battleOver(settlement);
    finish();
}

struct ScoreEvent { int type, a, points; bool over, atSpeed; int row, column; void* judge; float speed; };
static_assert(offsetof(ScoreEvent, judge) == 0x18 && offsetof(ScoreEvent, speed) == 0x20);
// Tiles in one pass through the song: the sum over its parts
int songTiles() {
    void* field = global(kBattleField);
    int n = 0;
    if (field) for (void **p = at<void**>(field, 0x268), **end = at<void**>(field, 0x270); p != end; p++) n += at<int>(*p, 0xF8);
    return n;
}

void (*o_addScore)(void*, ScoreEvent*);
void h_addScore(void* settlement, ScoreEvent* e) {
    o_addScore(settlement, e);
    score = at<int>(settlement, 0x4C);
    int total = songTiles();
    // Type 0: the empty row after the song's last tile. The engine goes on with a round of bonus tiles worth in-game
    // money unless it plays for crowns, where the song starts over.
    if (!endless && sinceLastTile < 0 && level >= 3 && !e->type) sinceLastTile = 0;
    if (e->over || !e->type || sinceLastTile > 0) return;
    tiles++;  // rows with several taps count more than once
    if (total) progress = endless ? (float)((tiles - 1) % total + 1) / total : std::min(1.f, (float)tiles / total);
}

// UIBattleMaster::refresh, called after every score change with what the engine's HUD shows
void (*o_hud)(void*, void*);
void h_hud(void* ui, void* info) {
    if (info) level = at<int>(info, 0x18);  // 0..3 stars, 4..6 crowns
    o_hud(ui, info);
}

// The engine offers a free power-up after some misses, with a tutorial that stops the song until it is tapped.
constexpr uintptr_t kSetTrialPowerUp = 0x73D514;
void h_powerUpTutorial(void*) { call<void>(kSetTrialPowerUp, call<void*>(fn::kGameState), -1); }

// Plays one note. The game's low piano samples are the loudest, and in an import they lie under a tune: umod.song.Preview
// has the same numbers. Names: C-1 (capital, below c), c, c1 (middle c) and up.
int (*o_note)(const char*, bool, float, float, float, float);
int h_note(const char* path, bool loop, float pitch, float pan, float gain, float extra) {
    const char* name = path ? strrchr(path, '/') : nullptr;
    if (name && !tempo.empty()) {
        if (*++name == '#') name++;
        if (*name >= 'A' && *name <= 'G' && name[1] == '-') gain *= 0.6f;
        else if (*name >= 'a' && *name <= 'g' && name[1] == '.') gain *= 0.75f;
    }
    return o_note(path, loop, pitch, pan, gain, extra);
}

bool h_spendEnergy(void*, int) { return true; }

struct Vec { float x, y; };
Vec winSize() { return *call<Vec*>(fn::kWinSize, call<void*>(fn::kDirector)); }
Vec toNode(void* node, Vec world) {
    struct Out { float x, y; ~Out() {} } o = ((Out(*)(void*, const Vec*))(base + fn::kToNodeSpace))(node, &world);
    return {o.x, o.y};
}

// Tiles per second: how far the board scrolled in the engine's own song time, which advances by an average frame time.
void measureSpeed(void* layer) {
    static void* lastBoard;
    static float lastY, lastTime;
    void* board = at<void*>(layer, 0x320);
    float y = toNode(board, {0, 0}).y, time = at<float>(layer, 0x384);
    float moved = (y - lastY) / (winSize().y / rowsShown), took = time - lastTime;
    void* field = global(kBattleField);
    if (field && at<int>(field, 0x48) > kRunning) {  // back to the missed tile, and the tempo with it
        if (board == lastBoard && std::abs(moved) < 8) rowsDone = std::max(0.f, rowsDone + moved);
        tps = 0;
    } else if (board == lastBoard && took > 0 && moved > 0 && moved < 8) {
        rowsDone += moved;
        tps = moved / took * rate * tempoNow();
        if (tps > maxTps) maxTps = tps.load();
    }
    lastBoard = board;
    lastY = y;
    lastTime = time;
}

// ---- autoplay ----

namespace autoplayer {
struct Finger { bool down; bool hold; void* row; int frames; float x, y; };
Finger fingers[4];

void send(uintptr_t what, int id, Vec world) {
    GLint view[4];
    glGetIntegerv(GL_VIEWPORT, view);
    Vec win = winSize();
    call<void>(what, (JNIEnv*)nullptr, (jobject) nullptr, 20 + id, world.x * view[2] / win.x,
               (win.y - world.y) * view[3] / win.y);
}

void release(int lane) {
    if (fingers[lane].down) send(fn::kTouchEnd, lane, {fingers[lane].x, fingers[lane].y});
    fingers[lane] = {};
}

void step(void* board) {  // a BattleTableLayer
    Vec win = winSize();
    Vec origin = toNode(board, {0, 0});
    void** row = at<void**>(board, 0x420);
    void** end = at<void**>(board, 0x428);
    float y = 0, lane = win.x / 4, tile = win.y / kTiles, rowHeight = win.y / rowsShown;
    bool present[4] = {};
    for (int n = 0; row != end && n < 12; row++, n++) {
        void* data = at<void*>(*row, 0x310);
        float height = at<float>(*row, 0x318), bottom = y - origin.y, top = bottom + height;
        y += height;
        for (int i = 0; i < 4; i++)
            if (fingers[i].down && fingers[i].row == *row) present[i] = !fingers[i].hold || fingers[i].y < top;
        int mask = vcall<int>(data, 0x50), type = vcall<int>(data, 0x60);
        if (vcall<bool>(data, 0x70) || mask <= 0 || mask > 15) continue;
        float press = std::max(bottom + tile * 0.286f, win.y * 0.12f);
        if (press > (phase == kWaiting ? std::max(tile, rowHeight) : tile) * 1.8f || press > bottom + std::max(height, tile)) continue;
        for (int i = 0; i < 4; i++) {
            if (!(mask >> i & 1) || fingers[i].down) continue;
            fingers[i] = {true, height > rowHeight * 1.2f, *row, 0, (i + 0.5f) * lane, press};
            present[i] = true;
            send(fn::kTouchBegin, i, {fingers[i].x, press});
        }
        break;  // one row per frame, bottom first
    }
    for (int i = 0; i < 4; i++)
        if (fingers[i].down && (!present[i] || (!fingers[i].hold && ++fingers[i].frames > 2))) release(i);
}

void reset() {
    for (int i = 0; i < 4; i++) release(i);
}
}  // namespace autoplayer

// Lane lines: the engine draws them as one-pixel white lines
struct Color { float r, g, b, a; } lineColor{1, 1, 1, 1};
float lineWidth = 0.002f;  // of the screen's width
bool boardIniting = false;
void (*o_drawLine)(void*, Vec*, Vec*, Color*);
void h_drawLine(void* node, Vec* from, Vec* to, Color* color) {
    if (!boardIniting) return o_drawLine(node, from, to, color);
    float half = winSize().x * lineWidth / 2;
    if (half <= 0) return;
    Vec a = {from->x - half, from->y}, b = {to->x + half, to->y};
    call<void>(fn::kDrawSolidRect, node, &a, &b, &lineColor);
}

// The "+N" label of a hold row, made with the row. The engine later sets its opacity and scale, not its colour or y.
uint32_t holdLabel = 0xFF009CEE;  // ARGB; hidden when alpha is 0
void tintHoldLabel(void* row) {
    void* label = at<void*>(row, 0x3E8);
    if (!label) return;
    uint8_t rgb[3] = {(uint8_t)(holdLabel >> 16), (uint8_t)(holdLabel >> 8), (uint8_t)holdLabel};
    vcall<void>(label, 0x4A0, rgb);                              // setColor(const Color3B&)
    if (!(holdLabel >> 24)) vcall<void>(label, 0xB8, 0.f, -1e4f);  // setPosition(x, y)
}
void *(*o_holdRow)(void*), *(*o_duetRow)(void*);
void* h_holdRow(void* row) { void* r = o_holdRow(row); tintHoldLabel(row); return r; }
void* h_duetRow(void* row) { void* r = o_duetRow(row); tintHoldLabel(row); return r; }

bool (*o_boardInit)(void*);
bool h_boardInit(void* layer) {  // BattleMainLayer::init
    if (noEffects) {  // no special theme for the songs that have one
        memset((char*)layer + 0x354, 0, 4);
        at<uint32_t>(layer, 0x358) = 1;
        memset((char*)call<void*>(fn::kGameState) + 0x90, 0, 5);
    }
    boardIniting = true;
    bool ok = o_boardInit(layer);
    boardIniting = false;
    if (ok && noEffects) {
        setVisible(at<void*>(layer, 0x340), false);  // overlay effects
        setVisible(at<void*>(layer, 0x348), false);  // theme particles
    }
    return ok;
}

void (*o_update)(void*, float);
void h_update(void* layer, float dt) {  // BattleMainLayer::update
    if (phase == kLoading) return;  // the last run's board, still there after its HUD is gone
    measureSpeed(layer);
    if (noEffects) at<int>(layer, 0x4AC) = 2;  // lap counter: the next lap is then one that keeps its background
    // The engine cuts steps above 1/30 s, so a fast song takes several
    for (float left = std::min(dt, 1 / 30.f) * rate * tempoNow(); left > 1e-6f; left -= 1 / 30.f) o_update(layer, std::min(left, 1 / 30.f));
    if (autoplay && (phase == kWaiting || phase == kPlaying)) autoplayer::step(at<void*>(layer, 0x320));
    if (sinceLastTile >= 0 && phase == kPlaying && (sinceLastTile += dt) > 1.2f) post(kEndRun);
    if (!hideHud) return;
    setVisible(at<void*>(layer, 0x410), false);  // START label
    setVisible(at<void*>(layer, 0x3B0), false);  // loading spinner
    for (void **n = at<void**>(layer, 0x3B8), **end = at<void**>(layer, 0x3C0); n != end; n++) setVisible(*n, false);
}

bool startSong(const Request& r);
void (*o_mainLoop)(void*);
void h_mainLoop(void* director) {
    if (phase == kWaiting || phase == kPlaying) {
        void* field = global(kBattleField);
        if (field && phase == kWaiting && at<int>(field, 0x48) == kRunning) { phase = kPlaying; if (progress < 0) progress = 0; }
    }
    // Coming back to the app resumes the director
    if (phase == kIdle || phase == kPaused || phase == kOver || phase == kMissed) directorPaused() = true;
    o_mainLoop(director);
    if (boardOpen) {
        boardOpen = false;
        Request next;
        std::swap(next, queued);
        if (next.id && !startSong(next)) {  // reported as a run without a single tile
            mid = next.id; score = 0; tiles = 0; level = 0; maxTps = 0;
            serial++;
            finish();
        }
    }
    if (skipIntro) {
        skipIntro = false;
        call<void>(fn::kGotoHome, logic(), kUiHome);
    }
    if (phase == kBooting) {
        void* machine = call<void*>(fn::kStateMachine);
        void* state = at<void*>(machine, 0x20);
        if (state && *(uintptr_t*)state == base + kHomeState) phase = kIdle;  // everything is loaded
    }
    if (phase == kIdle) directorPaused() = true;
}

bool findEngine() {
    dl_iterate_phdr([](dl_phdr_info* info, size_t, void*) {
        if (!info->dlpi_name || !strstr(info->dlpi_name, "libcocos2dcpp.so")) return 0;
        for (int i = 0; i < info->dlpi_phnum; i++) {
            auto& p = info->dlpi_phdr[i];
            if (p.p_type != PT_NOTE) continue;
            auto* note = (const uint32_t*)(info->dlpi_addr + p.p_vaddr);
            if (note[0] == 4 && note[1] == sizeof kBuildId && note[2] == NT_GNU_BUILD_ID &&
                !memcmp(note + 4, kBuildId, sizeof kBuildId)) base = info->dlpi_addr;
        }
        return 1;
    }, nullptr);
    return base != 0;
}

int rebuild = 0;  // song whose rows are outdated
void* (*o_songRows)(void*, int, bool);
void* h_songRows(void* store, int song, bool fresh) {  // asked for when the new board is set up
    if (song == rebuild) { fresh = true; rebuild = 0; }
    return o_songRows(store, song, fresh);
}

template <class F> bool hookCode(uintptr_t addr, F replacement, F* original) {
    void* o = hook::install((void*)(base + addr), (void*)replacement);
    if (original) *original = (F)o;
    return o;
}
template <class F> bool hookSlot(uintptr_t addr, F replacement, F* original) {
    *original = (F)hook::slot((void*)(base + addr), (void*)replacement);
    return *original;
}

// ---- row and tile height ----

// The battle field holds the rows on a screen as a whole number, 4, at +0x200. All the engine does with it is turn it
// into a float and divide the screen's height by that (or take it from a number of rows). With these conversions
// (scvtf sD, wN) made plain moves (fmov sD, wN) the field holds a float.
constexpr uintptr_t kRowsUses[] = {
    0x500768, 0x556fe8, 0x557118, 0x560e20, 0x5656e0, 0x565b94, 0x567de8, 0x56857c, 0x569064, 0x5692fc, 0x570918, 0x572ba0,
    0x576628, 0x576cac, 0x577518, 0x577dd8, 0x5785c4, 0x578a5c, 0x57af08, 0x57b4b8, 0x57babc, 0x57ccd4, 0x57d1ac, 0x57d7f4,
    0x57db68, 0x580b60, 0x5811bc, 0x583d00, 0x583dc4, 0x585cd4, 0x58905c, 0x589584, 0x58a3fc, 0x58a710, 0x58b120, 0x58b5ac,
    0x58bc4c, 0x58c4d4, 0x58d564, 0x58df7c, 0x58f880, 0x592624, 0x593d24, 0x594fc4, 0x5962b4, 0x597334, 0x59a30c, 0x59ac8c,
    0x59af3c, 0x59c450, 0x59c904, 0x59e6a4, 0x59ea08, 0x59eaf0, 0x59ee70, 0x5a02a0, 0x5a0f8c, 0x5a261c, 0x5a2a18, 0x5a3b2c,
};
// Tap tiles keep their height, a quarter of the screen: where they are made the engine gets that number instead. In
// order: plain tiles, doubles, accompaniment, tiles of a row that has several, and the place of the last.
constexpr uintptr_t kTileUses[] = {0x576cac, 0x58df7c, 0x57babc, 0x578a5c, 0x597334};
// A tap a bit above a tile still counts for it. How far is a share of the screen's height, times the song's speed; a
// row has to stay the same share of it, or on short tiles it covers the next one. Constants in the touch code.
constexpr uintptr_t kTapSlack[] = {0x580F0C, 0x586A30};
void setTapSlack() {
    float slack = 0.125f / rowsShown;  // 1/32 with four rows
    uint32_t bits;
    memcpy(&bits, &slack, 4);
    for (uintptr_t a : kTapSlack) if (at<uint32_t>((void*)base, a) != bits) hook::word((uint32_t*)(base + a), bits);
}
void showRows(void* field) { at<float>(field, 0x200) = rowsShown; }
void (*o_fieldReset)(void*), *(*o_fieldNew)(void*);
void h_fieldReset(void* field) { o_fieldReset(field); showRows(field); }
void* h_fieldNew(void* field) { void* r = o_fieldNew(field); showRows(field); return r; }
// Boards hand their rows to the next one through a cache, and a row sizes its tiles only when it is made. So a row
// from a board with another height is deleted and a new one is made. The cache holds the only reference to each.
void dropRow(void* row) {
    // The engine never deletes rows, and it would crash: the destructor releases three nodes that only the plain
    // init (vtable +0x688) makes. In other kinds of rows the fields were never set.
    static struct { void* type; int references; } nobody{nullptr, 1 << 30};
    if (at<uintptr_t>(at<void*>(row, 0), 0x688) != base + 0x576C58)
        for (size_t node : {0x390, 0x398, 0x3A0}) at<void*>(row, node) = &nobody;
    call<void>(fn::kRelease, row);
}
struct Made { float rows; int asked, kind; };  // rows on a screen then; the shelf it came from; its own kind
std::unordered_map<void*, Made> made;
void* (*o_takeRow)(int);
void* h_takeRow(int type) {
    for (;;) {
        void* row = o_takeRow(type);
        if (!row) return row;
        auto known = made.emplace(row, Made{rowsShown, type, at<int>(row, 0x338)}).first;
        if (known->second.rows == rowsShown) {
            at<int>(row, 0x338) = known->second.kind;
            return row;
        }
        made.erase(known);
        dropRow(row);
    }
}
// The cache files a row under its own kind, but boards ask for one kind of hold under two numbers. The engine made new
// ones for the second number on every board, 4 MB of them, and never used them again.
void (*o_putRow)(void*);
void h_putRow(void* row) {
    auto known = made.find(row);
    if (known != made.end()) at<int>(row, 0x338) = known->second.asked;
    o_putRow(row);
}
// These the engine neither keeps nor frees. The board that is closing holds them until it is gone.
void (*o_putTiltRow)(void*);
void h_putTiltRow(void* row) {
    made.erase(row);
    dropRow(row);
}
// The engine centres a tap tile in its row and drops a row that has left the screen. A tile must start where its row
// starts, or taps and holds would be out of step. A tile taller than its row (below 1x) would then vanish, or be missed,
// while its top can still be seen, so the whole board hangs lower by the difference.
constexpr uintptr_t kPlainInit = 0x576C58, kDoubleInit = 0x58DF28, kAccompanyInit = 0x57BA64;
float hang = 1;  // share of that difference; after a revive the board comes back with the missed tile in full view
void (*o_boardStep)(void*, float);
void h_boardStep(void* board, float time) {  // BattleTableLayer: puts the rows in place for this moment
    o_boardStep(board, time);
    float tile = winSize().y / kTiles, rowHeight = winSize().y / rowsShown;
    for (void **row = at<void**>(board, 0x420), **end = at<void**>(board, 0x428); row != end; row++) {
        uintptr_t init = at<uintptr_t>(at<void*>(*row, 0), 0x688) - base;
        if (init != kPlainInit && init != kDoubleInit && init != kAccompanyInit) continue;
        for (size_t node : {0x350, init == kDoubleInit ? 0x3B0 : init == kAccompanyInit ? 0x3D8 : 0x350})
            if (void* n = at<void*>(*row, node)) vcall<void>(n, 0xD8, tile / 2);  // setPositionY
    }
    if (tile <= rowHeight) return;
    void* field = global(kBattleField);
    hang = field && at<int>(field, 0x48) == kRevived ? 0 : hang + (1 - hang) * 0.15f;
    vcall<void>(board, 0xD8, vcall<float>(board, 0xE0) - hang * (tile - rowHeight));
}
// The engine looks up a touch by row. On a tile taller than its row, the touch is moved to the same share of the row.
void (*o_touchTile)(void*, void*, int);
void h_touchTile(void* board, void* touch, int moved) {
    Vec win = winSize();
    float tile = win.y / kTiles, rowHeight = win.y / rowsShown;
    if (moved || tile <= rowHeight) return o_touchTile(board, touch, moved);
    float& touchY = at<float>(touch, 0x34);  // from the top
    float before = touchY, y = 0;
    Vec p = toNode(board, {at<float>(touch, 0x30), win.y - touchY});
    int lane = (int)(p.x / (win.x / 4));
    for (void **row = at<void**>(board, 0x420), **end = at<void**>(board, 0x428); row != end && y <= p.y; row++) {
        void* data = at<void*>(*row, 0x310);
        float up = p.y - y;
        y += at<float>(*row, 0x318);
        int mask = vcall<int>(data, 0x50);
        if (up > tile * 1.15f || mask <= 0 || mask > 15 || !(mask >> lane & 1) || vcall<bool>(data, 0x70)) continue;
        touchY += up * (1 - rowHeight / tile);
        break;
    }
    o_touchTile(board, touch, moved);
    touchY = before;
}
void h_fillRows() {}  // the cache starts empty: rows are made when a board asks for them
bool freeRows() {
    for (uintptr_t a : kRowsUses) if ((at<uint32_t>((void*)base, a) & 0xFFFFFC00) != 0x1E220000) { LOGE("no row height at %zx", (size_t)a); return false; }
    for (uintptr_t a : kRowsUses) if (!hook::word((uint32_t*)(base + a), at<uint32_t>((void*)base, a) | 0x50000)) return false;
    for (uintptr_t a : kTileUses) if (!hook::word((uint32_t*)(base + a), 0x1E221000 | (at<uint32_t>((void*)base, a) & 31))) return false;  // fmov sD, #4.0
    for (uintptr_t a : kTapSlack) if (at<uint32_t>((void*)base, a) != 0x3D000000) return false;
    // The one place that counts with it: how many empty rows come before the first tile
    if (at<uint32_t>((void*)base, 0x50063C) != 0xB9420015 || !hook::word((uint32_t*)(base + 0x50063C), 0x52800095)) return false;  // mov w21, #4
    return hookCode(0x4EF12C, h_fieldReset, &o_fieldReset) && hookCode(0x4F0D7C, h_fieldNew, &o_fieldNew) &&
           hookCode(0x57AA00, h_takeRow, &o_takeRow) && hookCode(0x57A928, h_putRow, &o_putRow) &&
           hookSlot(0x17F4DA0 + 0x640, h_putTiltRow, &o_putTiltRow) &&  // TiltAccompnyRowLayer vtable
           hookSlot(0x17EFCC8 + 0x630, h_boardStep, &o_boardStep) &&  // BattleTableLayer vtable
           hookCode(0x585B2C, h_touchTile, &o_touchTile) &&
           hookCode(0x579A90, h_fillRows, (void (**)())nullptr);
}

// The app may use the internet for its own song search, the engine may not: it gets what a missing permission gives.
// Families 2 and 10 are IPv4 and IPv6.
int (*o_socket)(int, int, int);
int h_socket(int family, int type, int protocol) {
    if (family != 2 && family != 10) return o_socket(family, type, protocol);
    errno = EACCES;
    return -1;
}
int h_getaddrinfo(const char*, const char*, const void*, void**) { return 7; }  // EAI_NODATA
void* h_gethostbyname(const char*) { return nullptr; }

bool goOffline() {
    decltype(&h_getaddrinfo) o_getaddrinfo;
    decltype(&h_gethostbyname) o_gethostbyname;
    return hookSlot(0x190F020, h_socket, &o_socket) && hookSlot(0x1912B58, h_getaddrinfo, &o_getaddrinfo) &&  // imports
           hookSlot(0x1910508, h_gethostbyname, &o_gethostbyname);
}

bool install() {
    return goOffline() && freeRows() &&
           hookCode(0xD28B94, h_uiOpen, &o_uiOpen) && hookCode(0x6E4FF0, h_battleOver, &o_battleOver) &&
           hookCode(0x6E3E08, h_addScore, &o_addScore) &&
           hookCode(0x581C70, h_missed, (void (**)(void*)) nullptr) &&
           hookCode(0x52EC0C, h_songRows, &o_songRows) && hookCode(0x52D9D8, h_note, &o_note) &&
           hookCode(0x102F160, h_drawLine, &o_drawLine) &&  // DrawNode::drawLine
           hookCode(0x838020, h_spendEnergy, (bool (**)(void*, int)) nullptr) &&
           hookCode(0xBC1324, h_powerUpTutorial, (void (**)(void*)) nullptr) &&
           hookSlot(0x186BAA0 + 0x630, h_hud, &o_hud) &&          // UIBattleMaster vtable
           hookSlot(0x17F3308, h_holdRow, &o_holdRow) && hookSlot(0x17EBDD0, h_holdRow, &o_holdRow) &&  // rows' init
           hookSlot(0x17EB700, h_duetRow, &o_duetRow) &&
           hookSlot(0x17ECB88 + 0x4D8, h_boardInit, &o_boardInit) &&  // BattleMainLayer vtable
           hookSlot(0x17ECB88 + 0x3C0, h_update, &o_update) &&
           hookSlot(0x17DB168 + 0x30, h_mainLoop, &o_mainLoop) &&  // DisplayLinkDirector vtable
           hookSlot(0x19125B0, h_open, &o_open) && hookSlot(0x19126E8, h_read, &o_read) &&  // imports
           hookSlot(0x190DEB0, h_close, &o_close) && hookSlot(0x190D5B0, h_length, &o_length);
}

bool startSong(const Request& r) {
    void* manager = logic();
    if (!manager || phase == kBooting) return false;
    void* record = call<void*>(fn::kFindSong, at<void*>(manager, 0x20), r.chart.empty() ? r.id : kHost);
    if (!record) { LOGE("no song %d", r.id); return false; }
    struct stat st;  // without its chart the host's own song would play
    if (!r.chart.empty() && (stat(r.chart.c_str(), &st) || !S_ISREG(st.st_mode) || !st.st_size)) { LOGE("no chart for %d", r.id); return false; }
    {
        std::lock_guard<std::mutex> g(assetLock);
        hostChart = r.chart;
    }
    static bool replaced = false;  // the host's parsed chart is an imported one
    if (!r.chart.empty() || (replaced && r.id == kHost)) {
        void* store = global(kCharts);
        void* chart = store ? call<void*>(fn::kFindChart, store, *(int*)record) : nullptr;
        if (chart) at<bool>(chart, 0xB8) = false;  // reading again overwrites every field
        replaced = !r.chart.empty();
        rebuild = *(int*)record;
    }
    tempo = r.tempo;
    rowsDone = 0;
    rowsShown = 4 / tileSpeed;
    hang = 1;
    setTapSlack();
    if (void* field = global(kBattleField)) showRows(field);
    autoplayer::reset();
    audio(0xB8);  // stop effects still ringing from the last run
    vcall<void>(call<void*>(fn::kAudio), 0x20, true);  // and its backing track
    directorPaused() = false;
    mid = r.id; score = 0; tiles = 0; level = 0; tps = 0; maxTps = 0; progress = -1;
    sinceLastTile = -1;
    serial++;
    phase = kLoading;
    // The switch to the new run waits for a timer, and the engine skips those while a board is playing
    at<bool>(at<void*>(call<void*>(fn::kDirector), 0x118), 0x68) = false;
    call<void>(fn::kGotoBattle, manager, *(int*)record, 1, endless ? 1 : 0, 0);
    return true;
}

}  // namespace

#define JNI(ret, name, ...) \
    extern "C" JNIEXPORT ret JNICALL Java_umod_engine_NativeBackend_##name(JNIEnv* env, jclass, ##__VA_ARGS__)

// Must run after libcocos2dcpp.so is loaded and before the GL thread starts.
JNI(jboolean, nInstall, jstring overrideDir) {
    if (base) return true;
    const char* dir = env->GetStringUTFChars(overrideDir, nullptr);
    overrideRoot = dir;
    env->ReleaseStringUTFChars(overrideDir, dir);
    scan(overrideRoot, "");
    if (!findEngine()) { LOGE("unknown engine build"); return false; }
    at<int>((void*)base, kDeviceClass) = 1;
    return install();
}

// The remaining functions run on the GL thread.
// `chart` is null for a song of the game
JNI(jboolean, nPlay, jint id, jstring chart, jfloatArray tempo) {
    Request r;
    r.id = id;
    if (chart) {
        const char* s = env->GetStringUTFChars(chart, nullptr);
        r.chart = s;
        env->ReleaseStringUTFChars(chart, s);
        if (tempo) {
            r.tempo.resize(env->GetArrayLength(tempo));
            env->GetFloatArrayRegion(tempo, 0, (jsize)r.tempo.size(), r.tempo.data());
        }
    }
    if (phase == kLoading) { queued = r; cancelled = false; return true; }
    return startSong(r);
}

JNI(void, nPause, jboolean on) {
    if (on ? phase != kPlaying && phase != kWaiting : phase != kPaused) return;
    directorPaused() = on;
    if (on) pauseAudio(); else resumeAudio();
    void* field = global(kBattleField);
    int state = field ? at<int>(field, 0x48) : 0;
    phase = on ? kPaused : state && state != kRevived ? kPlaying : kWaiting;
}

// Answers kMissed
JNI(void, nRevive, jboolean yes) {
    if (phase != kMissed) return;
    directorPaused() = false;
    if (yes) audio(0xA8);  // coming back to the app in between left effects paused
    phase = yes ? kWaiting : kPlaying;
    post(yes ? kKeepRun : kEndRun);
}

JNI(void, nQuit) {
    if (phase == kBooting) return;
    if (phase == kLoading) { cancelled = true; queued = {}; return; }
    autoplayer::reset();
    directorPaused() = true;
    audio(0xB8);
    vcall<void>(call<void*>(fn::kAudio), 0x20, true);
    phase = kIdle;
}

JNI(void, nReload) {
    std::unordered_set<std::string> changed;
    {
        std::lock_guard<std::mutex> g(assetLock);
        changed = overrides;  // files the new skin no longer has go back to the engine's own
        overrides.clear();
        scan(overrideRoot, "");
        changed.insert(overrides.begin(), overrides.end());
    }
    if (phase == kBooting) return;
    vcall<void>(call<void*>(fn::kFileUtils), 0x10);  // purgeCachedEntries
    call<void>(fn::kResetGl);
    void* textures = call<void*>(fn::kTextureCache, call<void*>(fn::kDirector));
    for (auto& name : changed) {  // refills the existing texture objects, so everything using them follows
        auto ends = [&](const char* e) { return name.size() > 4 && !name.compare(name.size() - 4, 4, e); };
        if (!ends(".png") && !ends(".jpg")) continue;
        EngineString s(name);
        call<bool>(fn::kReloadTexture, textures, &s.text);
    }
}

JNI(void, nFlag, jstring name, jboolean on) {
    const char* s = env->GetStringUTFChars(name, nullptr);
    if (!strcmp(s, "hideEngineHud")) hideHud = on;
    else if (!strcmp(s, "noEffects")) { noEffects = on; at<int>((void*)base, kDeviceClass) = on ? 1 : 2; }
    else if (!strcmp(s, "autoplay")) { autoplay = on; if (!on && phase != kBooting) autoplayer::reset(); }
    else if (!strcmp(s, "endless")) endless = on;  // from the next play
    else if (!strcmp(s, "revive")) revive = on;
    else LOGE("unknown flag %s", s);
    env->ReleaseStringUTFChars(name, s);
}

// The activity is back in front, which also resumed all sound
JNI(void, nForeground) { if (phase == kPaused || phase == kMissed) pauseAudio(); }

JNI(void, nSpeed, jfloat times) { rate = times; }

// From the next play
JNI(void, nTileSpeed, jfloat times) { tileSpeed = times < 0.5f ? 0.5f : times > 2 ? 2 : times; }

JNI(void, nHoldLabel, jint argb) { holdLabel = (uint32_t)argb; }

JNI(void, nLaneLines, jint argb, jfloat width) {  // from the next play
    lineColor = {(argb >> 16 & 255) / 255.f, (argb >> 8 & 255) / 255.f, (argb & 255) / 255.f, (argb >> 24 & 255) / 255.f};
    lineWidth = width;
}

// Any thread. {phase, mid, serial, score, tiles, level} and {tps, maxTps, progress}
JNI(void, nPoll, jintArray ints, jfloatArray floats) {
    jint i[] = {phase, mid, serial, score, tiles, level};
    jfloat f[] = {tps, maxTps, progress};
    env->SetIntArrayRegion(ints, 0, 6, i);
    env->SetFloatArrayRegion(floats, 0, 3, f);
}
