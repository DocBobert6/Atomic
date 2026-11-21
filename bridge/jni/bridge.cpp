// Atomic — JNI bridge: a real libretro binding over the mGBA core.
//
// Thin, honest layer between app.atomic.Bridge (Kotlin) and the
// libretro API, a public standard defined in mgba's own tree
// (src/platform/libretro/libretro.h). Atomic talks to the core only
// through that API: retro_set_environment / retro_init /
// retro_load_game / retro_run / retro_serialize / retro_get_memory_*.
//
// Per-layer framebuffers (Phase 2.1): the pinned core also exports an
// Atomic-only atomic_* API (src/platform/libretro/libretro-atomic.h)
// that captures pre-blend RGB565 layer planes (BG0-3, OBJ) + flag
// planes + per-scanline metadata from the software renderer.
// nativeSetLayersEnabled / nativeLayersAvailable / nativeGetLayers
// expose it. nativeGetLayers fills five direct ByteBuffers with
// RGBA8888 pixels (colour converted from RGB565, the flag byte packed
// into the alpha channel) plus one ByteBuffer with the 160 metadata
// structs. The flag byte is the core's flag format (bit7 covered,
// bits0-1 OBJ priority, bit2 target1, bit3 target2, bit4
// semi-transparent, bit5 reblend). The bridge writes the four bytes
// explicitly as R, G, B, flags in memory order, so the GL upload
// (GL_RGBA / GL_UNSIGNED_BYTE) reads them correctly on any
// little-endian target without depending on integer byte order.
// Capture is off by default and costs nothing while off; enabling it
// before a game is loaded is safe (the core remembers the request
// until the renderer exists). When layers are unavailable the bridge
// reports false and the app falls back to the composited frame.
//
// Tile dedup (Phase 2.2): the same header also exports the tile-key
// grids (4 BG layers x 160 rows x 32 cols of u32 keys) + the
// invalidation state (palette generations, VRAM-slot generations,
// epoch, flags). nativeTilesAvailable / nativeGetTiles expose it,
// copying both straight into the caller's direct ByteBuffers with no
// conversion. When tiles are unavailable the bridge reports false and
// the app falls back to the full-screen MMPX pass for the frame.
//
// Affine supersampling (Phase 2.5): the header also exports the
// game's VRAM (96 KB), the per-scanline palette history (160 rows x
// 512 mColor entries) and the invalidation state (VRAM version,
// epoch, 32 palette generations). nativeAffineAvailable /
// nativeGetAffine expose it: VRAM and versions copy straight into
// the caller's direct ByteBuffers, the palette history is converted
// mColor -> RGBA8888 like the layer colours (colour-corrected when
// the core's correction is on, same LUT as the layer planes). When
// affine data is unavailable the bridge reports false and the app
// falls back to the full-screen MMPX pass for the frame.
//
// Rules this file lives by:
//   * Every libretro call runs under g_coreMutex, so UI-thread calls
//     (save states, battery saves, options) can never race the
//     emulation thread's retro_run. No JNI function here ever blocks
//     the UI thread on emulation work beyond one frame.
//   * The video callback copies the frame out of the core's buffer
//     immediately (the core reuses it) and converts it to ARGB_8888.
//     The audio batch callback pushes into a ring buffer; the audio
//     thread drains it. Neither callback calls back into libretro.
//   * Every failure sets a useful nativeLastError() string and never
//     crashes: a bad ROM path, a missing file, or a non-GBA file just
//     returns false with an explanation.
//
// Colour correction (Phase 1 of the plan): it happens IN THE CORE,
// before any upscaling, in float/linear light — mgba builds a
// 16-bit LUT from its GBA/GBC matrix + gamma curve and applies it to
// the frame before the video callback. Atomic only selects the core
// option mgba_color_correction through nativeSetOption. The core's
// option is discrete (OFF / GBA / GBC / Auto); Atomic's per-game
// strength is a float 0.0-1.0, mapped as follows:
//     strength <= 0.0  -> "OFF"   (no correction)
//     strength >  0.0  -> "GBA"   (the full GBA curve, in-core)
//   There is no partial-strength curve in the core, so the float is
//   effectively a per-game on/off with its threshold at 0 — the
//   strength dial is kept for a future core-side curve parameter and
//   is NOT faked with a bridge-side blend (that would run after the
//   core, against the plan). The literal core values "OFF", "GBA",
//   "GBC" and "Auto" are also accepted verbatim. ("Auto" resolves to
//   the GBA curve for GBA content; "GBC" is the Game Boy Color
//   curve, offered for completeness.)
//
// Interframe blending: OFF, always. nativeSetOption rejects any
// non-"OFF" value for mgba_interframe_blending. The plan is explicit
// — blending smears motion, the opposite of a clean remaster — and
// no caller may turn it back on through this bridge.
//
// Input mask bit order (matches PlayerSession.GbaInput, which is
// libretro RETRO_DEVICE_ID_JOYPAD order): bit 0 = B, 1 = Y,
// 2 = Select, 3 = Start, 4 = Up, 5 = Down, 6 = Left, 7 = Right,
// 8 = A, 9 = X, 10 = L, 11 = R. The core is told we support
// bitmasks (GET_INPUT_BITMASKS) and is handed the mask verbatim.
//
// Audio: the core delivers stereo 16-bit samples at a fixed
// 65536 Hz for GBA (GBA_OUTPUT_RATE). nativeGetAvInfo reports that
// rate; PlayerSession builds its AudioTrack from it.
//
// RTC: the core reports a zero-size RTC region for GBA (its RTC, if
// any, lives inside the save state / savedata), so nativeRtcSize()
// returns 0 and the RTC read/write calls return false for GBA games.
// PlayerSession already skips the RTC file when the size is 0.
//
// SPDX-License-Identifier: GPL-3.0-or-later

#include <jni.h>
#include <libretro.h>
#include <libretro-atomic.h>

#include <android/log.h>
#include <atomic>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <vector>

namespace {

// ------------------------------------------------------------------
// Constants
// ------------------------------------------------------------------

constexpr int kFrameWidth = 240;   // GBA native width
constexpr int kFrameHeight = 160;  // GBA native height
constexpr int kFramePixels = kFrameWidth * kFrameHeight;

// Per-layer capture (Phase 2.1): 5 layers (BG0-3, OBJ), each
// 240x160. Temp buffers for atomic_layers_get_pixels, filled under
// g_coreMutex by nativeGetLayers and converted into the caller's
// direct ByteBuffers. Static (BSS) so a 576 KB frame never sits on
// the stack.
constexpr int kLayerCount = ATOMIC_LAYERS_COUNT;
constexpr int kMetaStructSize = 144;  // AtomicScanlineMeta, bytes
uint16_t g_layerColors[kLayerCount][kFramePixels];
uint8_t g_layerFlags[kLayerCount][kFramePixels];

// Tile dedup (Phase 2.2): the core's tile-key grids (4 BG layers x
// 160 rows x 32 cols of u32 keys, 81920 bytes) plus the invalidation
// state (32 palette generations + 3072 VRAM-slot generations + epoch
// + flags, 12424 bytes). nativeGetTiles copies both straight into
// the caller's direct ByteBuffers — no conversion, no temp buffers.
constexpr int kTileGridBytes = 81920;
constexpr int kTileVersionsBytes =
    (ATOMIC_TILES_PALETTE_GENS + ATOMIC_TILES_VRAM_SLOTS) * 4 + 4 + 4;

// Affine supersampling (Phase 2.5): the game's VRAM (98304 bytes),
// the per-scanline palette history (160 rows x 512 mColor entries,
// converted to RGBA8888 like the layer colours), and the
// invalidation state (VRAM version + epoch + 32 palette
// generations, 136 bytes). The palette history needs a temp buffer
// for the core's mColor values (BSS, like the layer colours, so a
// 160 KB frame never sits on the stack); VRAM and versions copy
// straight into the caller's direct ByteBuffers.
constexpr int kAffineVramBytes = ATOMIC_AFFINE_VRAM_SIZE;
constexpr int kAffinePaletteEntries =
    ATOMIC_AFFINE_PALETTE_ROWS * ATOMIC_AFFINE_PALETTE_COLS;
constexpr int kAffineVersionsBytes = ATOMIC_AFFINE_VERSIONS_COUNT * 4;
uint16_t g_affinePaletteHistory[kAffinePaletteEntries];

// Affine sprites (alpha.63, item 17). The OAM export needs no temp
// buffer: the snapshot, the sprite-index plane and the generations
// copy straight into the caller's direct ByteBuffers.
constexpr int kOamBytes = ATOMIC_OAM_SIZE;
constexpr int kOamSpriteIndexBytes = ATOMIC_OAM_INDEX_SIZE;
constexpr int kOamGenerationsBytes = ATOMIC_OAM_GENERATIONS_COUNT * 4;

// Audio ring: 65536 stereo frames (~1 s at the core's 65536 Hz).
// Written by the core's audio callback (emu thread), drained by
// nativeReadAudio (audio thread).
constexpr size_t kAudioRingFrames = 65536;

// ------------------------------------------------------------------
// Last-error reporting
// ------------------------------------------------------------------

std::mutex g_errorMutex;
std::string g_lastError;

void setError(const std::string& message) {
    std::lock_guard<std::mutex> lock(g_errorMutex);
    g_lastError = message;
}

void clearError() {
    std::lock_guard<std::mutex> lock(g_errorMutex);
    g_lastError.clear();
}

// ------------------------------------------------------------------
// Core state. g_coreMutex serializes every retro_* call (see the
// header comment): the emu thread's retro_run and any UI-thread
// retro call (serialize, save RAM, options, unload) take it.
// Callbacks never take it — they are invoked from inside retro_run
// while it is already held.
// ------------------------------------------------------------------

std::mutex g_coreMutex;
bool g_initialized = false;
bool g_gameLoaded = false;

// Directories handed to nativeInit, kept in fixed buffers: the core
// is given pointers to these from the environment callback, so they
// must never move or be freed while the core is alive.
char g_systemDir[1024] = "";
char g_saveDir[1024] = "";

// ------------------------------------------------------------------
// Core options.
//
// The 17 mgba_* options the pinned core exposes, seeded with the
// core's own defaults, plus one bridge-seeded key below
// (mgba_gb_color_profile) that is NOT a core option: the fork reads
// it directly through GET_VARIABLE, and declaring it in
// libretro_core_options.h would make 18 options and fail CI's
// audit. The core reads them through the environment
// callback (GET_VARIABLE); nativeSetOption writes them and raises
// g_optionsDirty so the core re-reads them on its next retro_run
// (GET_VARIABLE_UPDATE). Values live in fixed char arrays inside
// stable map nodes, so a pointer handed to the core can never dangle;
// writes and reads are both serialized by g_coreMutex.
// ------------------------------------------------------------------

struct OptionSlot {
    char value[128];
};

std::map<std::string, OptionSlot> g_options;
std::mutex g_optionsMutex;
bool g_optionsDirty = false;

void seedDefaultOptions() {
    static const char* kDefaults[][2] = {
        {"mgba_gb_model", "Autodetect"},
        {"mgba_use_bios", "ON"},
        {"mgba_skip_bios", "OFF"},
        {"mgba_gb_colors", "Grayscale"},
        {"mgba_gb_colors_preset", "0"},
        {"mgba_sgb_borders", "ON"},
        {"mgba_color_correction", "OFF"},
        {"mgba_gb_color_profile", "2019"},
        {"mgba_interframe_blending", "OFF"},
        {"mgba_audio_low_pass_filter", "disabled"},
        {"mgba_audio_low_pass_range", "60"},
        {"mgba_allow_opposing_directions", "no"},
        {"mgba_solar_sensor_level", "0"},
        {"mgba_force_gbp", "OFF"},
        {"mgba_idle_optimization", "Remove Known"},
        {"mgba_frameskip", "disabled"},
        {"mgba_frameskip_threshold", "33"},
        {"mgba_frameskip_interval", "0"},
    };
    std::lock_guard<std::mutex> lock(g_optionsMutex);
    g_options.clear();
    for (const auto& entry : kDefaults) {
        OptionSlot slot;
        std::strncpy(slot.value, entry[1], sizeof(slot.value) - 1);
        slot.value[sizeof(slot.value) - 1] = '\0';
        g_options[entry[0]] = slot;
    }
    g_optionsDirty = false;
}

// ------------------------------------------------------------------
// Input: the held-buttons mask, written by nativeSetInput (any
// thread) and read by the core's input callback (emu thread).
// ------------------------------------------------------------------

std::atomic<int32_t> g_inputMask{0};

// ------------------------------------------------------------------
// Frame: latest ARGB_8888 frame, converted in the video callback.
// g_frameMutex guards the buffer; nativeGetFrame copies from it.
// ------------------------------------------------------------------

std::mutex g_frameMutex;
uint32_t g_frame[kFramePixels];
bool g_haveFrame = false;

// Pixel format the core asked for in SET_PIXEL_FORMAT. The pinned
// core build defines COLOR_16_BIT + COLOR_5_6_5, so it asks for
// RGB565; XRGB8888 and 0RGB1555 are handled too, defensively.
enum retro_pixel_format g_pixelFormat = RETRO_PIXEL_FORMAT_RGB565;

// ------------------------------------------------------------------
// Audio ring buffer (see kAudioRingFrames).
// ------------------------------------------------------------------

std::mutex g_audioMutex;
int16_t g_audioRing[kAudioRingFrames * 2];  // stereo interleaved
size_t g_audioHead = 0;  // next frame to write, in frames
size_t g_audioTail = 0;  // next frame to read, in frames
bool g_audioDiscard = false;

size_t audioRingCountLocked() {
    return (g_audioHead - g_audioTail + kAudioRingFrames) % kAudioRingFrames;
}

void audioRingClearLocked() {
    g_audioHead = 0;
    g_audioTail = 0;
}

// ------------------------------------------------------------------
// Cached AV info, filled at load time from retro_get_system_av_info
// (and refreshed if the core ever reports new AV info).
// ------------------------------------------------------------------

int g_avWidth = 0;
int g_avHeight = 0;
int g_avFpsMilli = 0;  // frames per second * 1000
int g_avSampleRate = 0;

void cacheAvInfo() {
    retro_system_av_info info;
    std::memset(&info, 0, sizeof(info));
    retro_get_system_av_info(&info);
    g_avWidth = static_cast<int>(info.geometry.base_width);
    g_avHeight = static_cast<int>(info.geometry.base_height);
    g_avFpsMilli = static_cast<int>(info.timing.fps * 1000.0 + 0.5);
    g_avSampleRate = static_cast<int>(info.timing.sample_rate + 0.5);
}

// ------------------------------------------------------------------
// JNI helpers
// ------------------------------------------------------------------

std::string jstringToStd(JNIEnv* env, jstring value) {
    if (value == nullptr) return std::string();
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return std::string();
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

// ------------------------------------------------------------------
// libretro callbacks
// ------------------------------------------------------------------

void logCallback(enum retro_log_level level, const char* fmt, ...) {
    char message[512];
    va_list args;
    va_start(args, fmt);
    std::vsnprintf(message, sizeof(message), fmt, args);
    va_end(args);
    android_LogPriority priority = ANDROID_LOG_INFO;
    switch (level) {
        case RETRO_LOG_DEBUG: priority = ANDROID_LOG_DEBUG; break;
        case RETRO_LOG_INFO: priority = ANDROID_LOG_INFO; break;
        case RETRO_LOG_WARN: priority = ANDROID_LOG_WARN; break;
        case RETRO_LOG_ERROR: priority = ANDROID_LOG_ERROR; break;
        default: break;
    }
    __android_log_print(priority, "AtomicCore", "%s", message);
}

bool environmentCallback(unsigned cmd, void* data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION: {
            if (data == nullptr) return false;
            *static_cast<unsigned*>(data) = 2;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL:
            // The core registers its 17 options through these; we
            // accept them and drive values via GET_VARIABLE.
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            if (data == nullptr) return false;
            retro_variable* var = static_cast<retro_variable*>(data);
            if (var->key == nullptr) return false;
            std::lock_guard<std::mutex> lock(g_optionsMutex);
            auto it = g_options.find(var->key);
            if (it == g_options.end()) return false;
            var->value = it->second.value;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: {
            if (data == nullptr) return false;
            std::lock_guard<std::mutex> lock(g_optionsMutex);
            *static_cast<bool*>(data) = g_optionsDirty;
            g_optionsDirty = false;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: {
            if (data == nullptr) return false;
            g_pixelFormat = *static_cast<retro_pixel_format*>(data);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY: {
            if (data == nullptr) return false;
            *static_cast<const char**>(data) = g_systemDir;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY: {
            if (data == nullptr) return false;
            *static_cast<const char**>(data) = g_saveDir;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE: {
            if (data == nullptr) return false;
            static_cast<retro_log_callback*>(data)->log = logCallback;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_LANGUAGE: {
            if (data == nullptr) return false;
            *static_cast<unsigned*>(data) = RETRO_LANGUAGE_ENGLISH;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
        case RETRO_ENVIRONMENT_SET_GEOMETRY:
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
        case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
        case RETRO_ENVIRONMENT_SET_MINIMUM_AUDIO_LATENCY:
        case RETRO_ENVIRONMENT_SET_FRAME_TIME_CALLBACK:
            // Accepted; Atomic needs none of these behaviours.
            // (Frame-time callback: stored nowhere, never invoked.
            //  The emu thread paces itself from the AV-info fps.)
            return true;
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: {
            if (data != nullptr) {
                const retro_system_av_info* info =
                    static_cast<const retro_system_av_info*>(data);
                g_avWidth = static_cast<int>(info->geometry.base_width);
                g_avHeight = static_cast<int>(info->geometry.base_height);
                g_avFpsMilli = static_cast<int>(info->timing.fps * 1000.0 + 0.5);
                g_avSampleRate = static_cast<int>(info->timing.sample_rate + 0.5);
            }
            return true;
        }
        case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
            // Yes: the input callback answers RETRO_DEVICE_ID_JOYPAD_MASK.
            return true;
        case RETRO_ENVIRONMENT_GET_SENSOR_INTERFACE:
        case RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE:
        case RETRO_ENVIRONMENT_GET_CAMERA_INTERFACE:
        case RETRO_ENVIRONMENT_SET_AUDIO_BUFFER_STATUS_CALLBACK:
            // Not supported. The core handles a "no" here cleanly
            // (sensors/rumble stay off; frameskip stays disabled).
            return false;
        default:
            return false;
    }
}

void inputPollCallback() {
    // Nothing to poll: the mask is pushed by Kotlin via
    // nativeSetInput whenever the touch overlay changes.
}

int16_t inputStateCallback(unsigned port, unsigned device, unsigned /* index */,
                           unsigned id) {
    if (port != 0 || device != RETRO_DEVICE_JOYPAD) return 0;
    const int32_t mask = g_inputMask.load(std::memory_order_relaxed);
    if (id == RETRO_DEVICE_ID_JOYPAD_MASK) {
        return static_cast<int16_t>(mask & 0x0FFF);
    }
    if (id >= 16) return 0;
    return static_cast<int16_t>((mask >> id) & 1);
}

uint32_t convertRgb565(uint16_t px) {
    const uint32_t r5 = (px >> 11) & 0x1F;
    const uint32_t g6 = (px >> 5) & 0x3F;
    const uint32_t b5 = px & 0x1F;
    const uint32_t r8 = (r5 << 3) | (r5 >> 2);
    const uint32_t g8 = (g6 << 2) | (g6 >> 4);
    const uint32_t b8 = (b5 << 3) | (b5 >> 2);
    return 0xFF000000u | (r8 << 16) | (g8 << 8) | b8;
}

uint32_t convertRgb1555(uint16_t px) {
    const uint32_t r5 = (px >> 10) & 0x1F;
    const uint32_t g5 = (px >> 5) & 0x1F;
    const uint32_t b5 = px & 0x1F;
    const uint32_t r8 = (r5 << 3) | (r5 >> 2);
    const uint32_t g8 = (g5 << 3) | (g5 >> 2);
    const uint32_t b8 = (b5 << 3) | (b5 >> 2);
    return 0xFF000000u | (r8 << 16) | (g8 << 8) | b8;
}

void videoRefreshCallback(const void* data, unsigned width, unsigned height,
                          size_t pitch) {
    if (data == nullptr) {
        // Frame skipped by the core (frameskip is off, so this
        // should not happen); keep the last good frame.
        return;
    }
    if (width != static_cast<unsigned>(kFrameWidth) ||
        height != static_cast<unsigned>(kFrameHeight)) {
        // GBA is always 240x160. Anything else is not a frame this
        // bridge knows how to hand to the Bitmap path.
        setError("Unexpected frame size from the core");
        return;
    }
    const uint8_t* src = static_cast<const uint8_t*>(data);
    std::lock_guard<std::mutex> lock(g_frameMutex);
    for (unsigned y = 0; y < height; ++y) {
        const uint8_t* row = src + y * pitch;
        uint32_t* dst = &g_frame[y * kFrameWidth];
        switch (g_pixelFormat) {
            case RETRO_PIXEL_FORMAT_XRGB8888: {
                const uint32_t* row32 = reinterpret_cast<const uint32_t*>(row);
                for (unsigned x = 0; x < width; ++x) {
                    dst[x] = 0xFF000000u | (row32[x] & 0x00FFFFFFu);
                }
                break;
            }
            case RETRO_PIXEL_FORMAT_0RGB1555: {
                const uint16_t* row16 = reinterpret_cast<const uint16_t*>(row);
                for (unsigned x = 0; x < width; ++x) {
                    dst[x] = convertRgb1555(row16[x]);
                }
                break;
            }
            case RETRO_PIXEL_FORMAT_RGB565:
            default: {
                const uint16_t* row16 = reinterpret_cast<const uint16_t*>(row);
                for (unsigned x = 0; x < width; ++x) {
                    dst[x] = convertRgb565(row16[x]);
                }
                break;
            }
        }
    }
    g_haveFrame = true;
}

size_t audioSampleBatchCallback(const int16_t* data, size_t frames) {
    if (data == nullptr || frames == 0) return 0;
    std::lock_guard<std::mutex> lock(g_audioMutex);
    if (g_audioDiscard) return frames;  // pretend consumed; drop it
    size_t pushed = 0;
    for (size_t i = 0; i < frames; ++i) {
        // Ring full: drop the OLDEST frame so the stream stays live
        // instead of going silent behind a stale buffer.
        if (audioRingCountLocked() == kAudioRingFrames - 1) {
            g_audioTail = (g_audioTail + 1) % kAudioRingFrames;
        }
        g_audioRing[g_audioHead * 2] = data[i * 2];
        g_audioRing[g_audioHead * 2 + 1] = data[i * 2 + 1];
        g_audioHead = (g_audioHead + 1) % kAudioRingFrames;
        ++pushed;
    }
    return pushed;
}

// Colour-correction value mapping (see the header comment):
// the core option is discrete, the per-game strength is a float.
//   "OFF" / "GBA" / "GBC" / "Auto"  -> passed through verbatim
//   float <= 0.0                    -> "OFF"
//   float >  0.0                    -> "GBA" (full GBA curve)
// Returns false (with lastError set) when the value is neither a
// known literal nor a parseable number.
bool mapColorCorrectionValue(const std::string& value, std::string& mapped) {
    if (value == "OFF" || value == "GBA" || value == "GBC" || value == "Auto") {
        mapped = value;
        return true;
    }
    char* end = nullptr;
    const float strength = std::strtof(value.c_str(), &end);
    if (end == value.c_str() || *end != '\0') {
        setError("Bad colour-correction value: '" + value +
                 "' (expected 0.0-1.0, or OFF / GBA / GBC / Auto)");
        return false;
    }
    if (strength <= 0.0f) {
        mapped = "OFF";
    } else {
        mapped = "GBA";
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeInit(JNIEnv* env, jobject /* thiz */,
                                  jstring systemDir, jstring saveDir) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();

    const std::string sysDir = jstringToStd(env, systemDir);
    const std::string savDir = jstringToStd(env, saveDir);
    if (sysDir.empty() || savDir.empty()) {
        setError("System and save directories must not be empty.");
        return JNI_FALSE;
    }

    // Re-init is a clean restart: unload any game, deinit, start over.
    if (g_gameLoaded) {
        retro_unload_game();
        g_gameLoaded = false;
    }
    if (g_initialized) {
        retro_deinit();
        g_initialized = false;
    }

    std::strncpy(g_systemDir, sysDir.c_str(), sizeof(g_systemDir) - 1);
    g_systemDir[sizeof(g_systemDir) - 1] = '\0';
    std::strncpy(g_saveDir, savDir.c_str(), sizeof(g_saveDir) - 1);
    g_saveDir[sizeof(g_saveDir) - 1] = '\0';

    seedDefaultOptions();
    g_inputMask.store(0, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> frameLock(g_frameMutex);
        g_haveFrame = false;
    }
    {
        std::lock_guard<std::mutex> audioLock(g_audioMutex);
        audioRingClearLocked();
        g_audioDiscard = false;
    }
    g_avWidth = 0;
    g_avHeight = 0;
    g_avFpsMilli = 0;
    g_avSampleRate = 0;

    // Order matters: environment first, then the callbacks, then init.
    retro_set_environment(environmentCallback);
    retro_set_video_refresh(videoRefreshCallback);
    retro_set_audio_sample_batch(audioSampleBatchCallback);
    retro_set_input_poll(inputPollCallback);
    retro_set_input_state(inputStateCallback);
    retro_init();
    g_initialized = true;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeLoadGame(JNIEnv* env, jobject /* thiz */,
                                      jstring path) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    if (!g_initialized) {
        setError("Core is not initialised.");
        return JNI_FALSE;
    }
    const std::string romPath = jstringToStd(env, path);
    if (romPath.empty()) {
        setError("ROM path is empty.");
        return JNI_FALSE;
    }

    // Fail fast with a useful message instead of letting the core
    // report a bare VFS failure.
    FILE* probe = std::fopen(romPath.c_str(), "rb");
    if (probe == nullptr) {
        setError("ROM file not found: " + romPath);
        return JNI_FALSE;
    }
    std::fclose(probe);

    if (g_gameLoaded) {
        retro_unload_game();
        g_gameLoaded = false;
    }

    retro_game_info game;
    std::memset(&game, 0, sizeof(game));
    game.path = romPath.c_str();
    game.data = nullptr;
    game.size = 0;
    game.meta = nullptr;
    if (!retro_load_game(&game)) {
        setError("Could not load that game (not a recognised GBA ROM?).");
        return JNI_FALSE;
    }
    g_gameLoaded = true;
    cacheAvInfo();
    return JNI_TRUE;
}

JNIEXPORT jintArray JNICALL
Java_app_atomic_Bridge_nativeGetAvInfo(JNIEnv* env, jobject /* thiz */) {
    jintArray info = env->NewIntArray(4);
    if (info == nullptr) return nullptr;
    jint values[4] = {g_avWidth, g_avHeight, g_avFpsMilli, g_avSampleRate};
    env->SetIntArrayRegion(info, 0, 4, values);
    return info;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeRunFrame(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    if (!g_gameLoaded) return;
    retro_run();
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeGetFrame(JNIEnv* env, jobject /* thiz */,
                                      jintArray pixels, jintArray dims) {
    if (pixels == nullptr || dims == nullptr) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(g_frameMutex);
    if (!g_haveFrame) return JNI_FALSE;
    if (env->GetArrayLength(pixels) < kFramePixels ||
        env->GetArrayLength(dims) < 2) {
        return JNI_FALSE;
    }
    env->SetIntArrayRegion(pixels, 0, kFramePixels,
                           reinterpret_cast<const jint*>(g_frame));
    jint size[2] = {kFrameWidth, kFrameHeight};
    env->SetIntArrayRegion(dims, 0, 2, size);
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeReadAudio(JNIEnv* env, jobject /* thiz */,
                                       jshortArray samples, jint maxFrames) {
    if (samples == nullptr || maxFrames <= 0) return 0;
    const jsize capacity = env->GetArrayLength(samples) / 2;
    if (capacity <= 0) return 0;
    const jint framesWanted =
        maxFrames < capacity ? maxFrames : static_cast<jint>(capacity);

    std::vector<int16_t> drained;
    {
        std::lock_guard<std::mutex> lock(g_audioMutex);
        const size_t available = audioRingCountLocked();
        const size_t frames =
            available < static_cast<size_t>(framesWanted)
                ? available
                : static_cast<size_t>(framesWanted);
        if (frames == 0) return 0;
        drained.resize(frames * 2);
        for (size_t i = 0; i < frames; ++i) {
            drained[i * 2] = g_audioRing[g_audioTail * 2];
            drained[i * 2 + 1] = g_audioRing[g_audioTail * 2 + 1];
            g_audioTail = (g_audioTail + 1) % kAudioRingFrames;
        }
        env->SetShortArrayRegion(samples, 0, static_cast<jsize>(frames * 2),
                                 drained.data());
        return static_cast<jint>(frames);
    }
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeSetAudioDiscard(JNIEnv* /* env */, jobject /* thiz */,
                                             jboolean discard) {
    std::lock_guard<std::mutex> lock(g_audioMutex);
    g_audioDiscard = (discard == JNI_TRUE);
    if (g_audioDiscard) audioRingClearLocked();
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeSetInput(JNIEnv* /* env */, jobject /* thiz */,
                                      jint mask) {
    // No libretro call: just publish the mask for the input callback.
    g_inputMask.store(mask, std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeSetOption(JNIEnv* env, jobject /* thiz */,
                                       jstring key, jstring value) {
    // Takes g_coreMutex so an option write can never interleave with
    // the core's synchronous GET_VARIABLE reads inside retro_run.
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    const std::string optionKey = jstringToStd(env, key);
    const std::string optionValue = jstringToStd(env, value);
    if (optionKey.empty()) {
        setError("Option key is empty.");
        return JNI_FALSE;
    }

    std::string stored = optionValue;
    if (optionKey == "mgba_color_correction") {
        if (!mapColorCorrectionValue(optionValue, stored)) return JNI_FALSE;
    } else if (optionKey == "mgba_interframe_blending") {
        // Forced OFF by design (see the header comment). Any other
        // value is a caller error, not something to honour.
        if (optionValue != "OFF") {
            setError("Interframe blending is always OFF in Atomic.");
            return JNI_FALSE;
        }
        stored = "OFF";
    }

    {
        std::lock_guard<std::mutex> optionsLock(g_optionsMutex);
        auto it = g_options.find(optionKey);
        if (it == g_options.end()) {
            setError("Unknown core option: " + optionKey);
            return JNI_FALSE;
        }
        if (std::strcmp(it->second.value, stored.c_str()) == 0) {
            return JNI_TRUE;  // unchanged; no need to poke the core
        }
        std::strncpy(it->second.value, stored.c_str(),
                     sizeof(it->second.value) - 1);
        it->second.value[sizeof(it->second.value) - 1] = '\0';
        g_optionsDirty = true;
    }
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeSerializeSize(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    if (!g_gameLoaded) return 0;
    const size_t size = retro_serialize_size();
    if (size == 0 || size > 0x7FFFFFFFu) return 0;
    return static_cast<jint>(size);
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeSerialize(JNIEnv* env, jobject /* thiz */,
                                       jbyteArray data) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    if (!g_gameLoaded) {
        setError("No game is loaded.");
        return JNI_FALSE;
    }
    if (data == nullptr) {
        setError("Save-state buffer is null.");
        return JNI_FALSE;
    }
    const size_t size = retro_serialize_size();
    if (size == 0) {
        setError("The core reports a zero-size save state.");
        return JNI_FALSE;
    }
    if (static_cast<size_t>(env->GetArrayLength(data)) < size) {
        setError("Save-state buffer is too small.");
        return JNI_FALSE;
    }
    std::vector<uint8_t> buffer(size);
    if (!retro_serialize(buffer.data(), size)) {
        setError("The core could not write a save state.");
        return JNI_FALSE;
    }
    env->SetByteArrayRegion(data, 0, static_cast<jsize>(size),
                            reinterpret_cast<const jbyte*>(buffer.data()));
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeUnserialize(JNIEnv* env, jobject /* thiz */,
                                         jbyteArray data) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    if (!g_gameLoaded) {
        setError("No game is loaded.");
        return JNI_FALSE;
    }
    if (data == nullptr) {
        setError("Save-state buffer is null.");
        return JNI_FALSE;
    }
    const jsize length = env->GetArrayLength(data);
    if (length <= 0) {
        setError("Save-state buffer is empty.");
        return JNI_FALSE;
    }
    std::vector<uint8_t> buffer(static_cast<size_t>(length));
    env->GetByteArrayRegion(data, 0, length,
                            reinterpret_cast<jbyte*>(buffer.data()));
    if (!retro_unserialize(buffer.data(), buffer.size())) {
        setError("Could not load that save state.");
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeSaveRamSize(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    if (!g_gameLoaded) return 0;
    const size_t size = retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    if (size > 0x7FFFFFFFu) return 0;
    return static_cast<jint>(size);
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeReadSaveRam(JNIEnv* env, jobject /* thiz */,
                                         jbyteArray data) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    if (!g_gameLoaded) {
        setError("No game is loaded.");
        return JNI_FALSE;
    }
    if (data == nullptr) {
        setError("Save-RAM buffer is null.");
        return JNI_FALSE;
    }
    const size_t size = retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    void* ptr = retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    if (ptr == nullptr || size == 0) {
        setError("This game has no battery save RAM.");
        return JNI_FALSE;
    }
    const size_t toCopy =
        size < static_cast<size_t>(env->GetArrayLength(data))
            ? size
            : static_cast<size_t>(env->GetArrayLength(data));
    env->SetByteArrayRegion(data, 0, static_cast<jsize>(toCopy),
                            static_cast<const jbyte*>(ptr));
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeWriteSaveRam(JNIEnv* env, jobject /* thiz */,
                                          jbyteArray data) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    if (!g_gameLoaded) {
        setError("No game is loaded.");
        return JNI_FALSE;
    }
    if (data == nullptr) {
        setError("Save-RAM buffer is null.");
        return JNI_FALSE;
    }
    const size_t size = retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    void* ptr = retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    if (ptr == nullptr || size == 0) {
        setError("This game has no battery save RAM.");
        return JNI_FALSE;
    }
    const jsize length = env->GetArrayLength(data);
    const size_t toCopy =
        size < static_cast<size_t>(length) ? size : static_cast<size_t>(length);
    std::vector<uint8_t> buffer(toCopy);
    env->GetByteArrayRegion(data, 0, static_cast<jsize>(toCopy),
                            reinterpret_cast<jbyte*>(buffer.data()));
    std::memcpy(ptr, buffer.data(), toCopy);
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_app_atomic_Bridge_nativeRtcSize(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    if (!g_gameLoaded) return 0;
    // For GBA the core reports 0: its RTC lives inside the save
    // state / savedata, not in a separate region.
    const size_t size = retro_get_memory_size(RETRO_MEMORY_RTC);
    if (size > 0x7FFFFFFFu) return 0;
    return static_cast<jint>(size);
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeReadRtc(JNIEnv* env, jobject /* thiz */,
                                     jbyteArray data) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    if (!g_gameLoaded) {
        setError("No game is loaded.");
        return JNI_FALSE;
    }
    if (data == nullptr) {
        setError("RTC buffer is null.");
        return JNI_FALSE;
    }
    const size_t size = retro_get_memory_size(RETRO_MEMORY_RTC);
    void* ptr = retro_get_memory_data(RETRO_MEMORY_RTC);
    if (ptr == nullptr || size == 0) {
        setError("This game has no separate RTC region.");
        return JNI_FALSE;
    }
    const size_t toCopy =
        size < static_cast<size_t>(env->GetArrayLength(data))
            ? size
            : static_cast<size_t>(env->GetArrayLength(data));
    env->SetByteArrayRegion(data, 0, static_cast<jsize>(toCopy),
                            static_cast<const jbyte*>(ptr));
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeWriteRtc(JNIEnv* env, jobject /* thiz */,
                                      jbyteArray data) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    if (!g_gameLoaded) {
        setError("No game is loaded.");
        return JNI_FALSE;
    }
    if (data == nullptr) {
        setError("RTC buffer is null.");
        return JNI_FALSE;
    }
    const size_t size = retro_get_memory_size(RETRO_MEMORY_RTC);
    void* ptr = retro_get_memory_data(RETRO_MEMORY_RTC);
    if (ptr == nullptr || size == 0) {
        setError("This game has no separate RTC region.");
        return JNI_FALSE;
    }
    const jsize length = env->GetArrayLength(data);
    const size_t toCopy =
        size < static_cast<size_t>(length) ? size : static_cast<size_t>(length);
    std::vector<uint8_t> buffer(toCopy);
    env->GetByteArrayRegion(data, 0, static_cast<jsize>(toCopy),
                            reinterpret_cast<jbyte*>(buffer.data()));
    std::memcpy(ptr, buffer.data(), toCopy);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeUnloadGame(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    if (g_gameLoaded) {
        retro_unload_game();
        g_gameLoaded = false;
    }
    {
        std::lock_guard<std::mutex> frameLock(g_frameMutex);
        g_haveFrame = false;
    }
    {
        std::lock_guard<std::mutex> audioLock(g_audioMutex);
        audioRingClearLocked();
    }
    g_avWidth = 0;
    g_avHeight = 0;
    g_avFpsMilli = 0;
    g_avSampleRate = 0;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeDeinit(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    if (g_gameLoaded) {
        retro_unload_game();
        g_gameLoaded = false;
    }
    if (g_initialized) {
        retro_deinit();
        g_initialized = false;
    }
}

// ------------------------------------------------------------------
// Per-layer framebuffers (Phase 2.1).
// ------------------------------------------------------------------

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeSetLayersEnabled(JNIEnv* /* env */, jobject /* thiz */,
                                              jboolean enabled) {
    // No game-loaded check: the core remembers the request until the
    // renderer exists (its deferred setup applies a pending enable
    // when the renderer is associated), so an early call is safe and
    // survives a later load. Takes g_coreMutex like every core call.
    std::lock_guard<std::mutex> lock(g_coreMutex);
    atomic_layers_set_enabled(enabled == JNI_TRUE ? 1 : 0);
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeLayersAvailable(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    return atomic_layers_available() ? JNI_TRUE : JNI_FALSE;
}

// ------------------------------------------------------------------
// MP2K HLE (alpha.55).
// ------------------------------------------------------------------
// The fork exports atomic_mp2k_* (libretro-atomic.h). Available
// reports 1 when the core has the API; the hook is the NBA-style
// r15 value, 0xFFFFFFFF disables; enabled flips the per-game
// opt-in live — the HLE engages on the next SoundMainRAM call.
// All three take g_coreMutex like every core call. No reset
// wrapper: the fork resets the HLE state itself on load, on
// retro_reset, and on a successful state load.

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeMp2kAvailable(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    return atomic_mp2k_available() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeSetMp2kHook(JNIEnv* /* env */, jobject /* thiz */,
                                         jlong address) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    atomic_mp2k_set_hook(static_cast<uint32_t>(address));
}

JNIEXPORT void JNICALL
Java_app_atomic_Bridge_nativeSetMp2kEnabled(JNIEnv* /* env */, jobject /* thiz */,
                                            jboolean enabled) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    atomic_mp2k_set_enabled(enabled == JNI_TRUE ? 1 : 0);
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeGetLayers(JNIEnv* env, jobject /* thiz */,
                                       jobject layer0, jobject layer1,
                                       jobject layer2, jobject layer3,
                                       jobject layer4, jobject meta) {
    // Five direct ByteBuffers (one per layer, BG0-3 then OBJ), each
    // 240*160 RGBA8888 bytes, plus one direct ByteBuffer holding the
    // 160 per-scanline metadata structs. Fills them from the core's
    // layer planes for the frame retro_run just produced. Returns
    // false when layers are unavailable (caller falls back to the
    // composited frame) or the buffers are too small / not direct.
    if (layer0 == nullptr || layer1 == nullptr || layer2 == nullptr ||
        layer3 == nullptr || layer4 == nullptr || meta == nullptr) {
        return JNI_FALSE;
    }
    jobject layers[kLayerCount] = {layer0, layer1, layer2, layer3, layer4};
    uint8_t* dst[kLayerCount] = {nullptr, nullptr, nullptr, nullptr, nullptr};
    for (int i = 0; i < kLayerCount; ++i) {
        dst[i] = static_cast<uint8_t*>(env->GetDirectBufferAddress(layers[i]));
        if (dst[i] == nullptr) return JNI_FALSE;
        if (env->GetDirectBufferCapacity(layers[i]) <
            static_cast<jlong>(kFramePixels * 4)) {
            return JNI_FALSE;
        }
    }
    uint8_t* metaDst = static_cast<uint8_t*>(env->GetDirectBufferAddress(meta));
    if (metaDst == nullptr) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    // The metadata layout is a core contract: if the core ever
    // changes its size, refuse rather than write a mismatched layout
    // into the caller's buffer.
    const size_t metaSize = atomic_layers_metadata_size();
    if (metaSize != static_cast<size_t>(kMetaStructSize)) {
        setError("Layer metadata size changed in the core.");
        return JNI_FALSE;
    }
    if (env->GetDirectBufferCapacity(meta) <
        static_cast<jlong>(ATOMIC_LAYERS_HEIGHT * metaSize)) {
        return JNI_FALSE;
    }
    uint16_t* colors[kLayerCount];
    uint8_t* flags[kLayerCount];
    for (int i = 0; i < kLayerCount; ++i) {
        colors[i] = g_layerColors[i];
        flags[i] = g_layerFlags[i];
    }
    if (!atomic_layers_get_pixels(colors, flags)) return JNI_FALSE;
    if (!atomic_layers_get_metadata(
            reinterpret_cast<AtomicScanlineMeta*>(metaDst))) {
        return JNI_FALSE;
    }
    // Convert RGB565 -> RGBA8888, flag byte in the alpha channel.
    // Bytes are written explicitly as R, G, B, flags in memory order
    // (see the header comment): the GL upload reads GL_RGBA /
    // GL_UNSIGNED_BYTE, so the in-memory order is the channel order.
    for (int i = 0; i < kLayerCount; ++i) {
        uint8_t* out = dst[i];
        for (int p = 0; p < kFramePixels; ++p) {
            const uint32_t argb = convertRgb565(g_layerColors[i][p]);
            out[p * 4 + 0] = static_cast<uint8_t>((argb >> 16) & 0xFF);
            out[p * 4 + 1] = static_cast<uint8_t>((argb >> 8) & 0xFF);
            out[p * 4 + 2] = static_cast<uint8_t>(argb & 0xFF);
            out[p * 4 + 3] = g_layerFlags[i][p];
        }
    }
    return JNI_TRUE;
}

// ------------------------------------------------------------------
// Tile dedup (Phase 2.2).
// ------------------------------------------------------------------

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeTilesAvailable(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    return atomic_tiles_available() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeGetTiles(JNIEnv* env, jobject /* thiz */,
                                      jobject grid, jobject versions) {
    // One direct ByteBuffer with the 4 BG tile-key grids (81920
    // bytes) plus one with the invalidation state (32 palette
    // generations, 3072 VRAM-slot generations, epoch, flags).
    // Fills them from the core for the frame retro_run just
    // produced. Returns false when tiles are unavailable (caller
    // falls back to the full-screen MMPX pass for the frame) or the
    // buffers are too small / not direct. The flags word is cleared
    // on read by the core, so a second read in the same frame would
    // see it clear — call once per frame, after nativeGetLayers.
    if (grid == nullptr || versions == nullptr) {
        return JNI_FALSE;
    }
    uint8_t* gridDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(grid));
    if (gridDst == nullptr) return JNI_FALSE;
    uint8_t* versionsDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(versions));
    if (versionsDst == nullptr) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    // The grid layout is a core contract: if the core ever changes
    // its size, refuse rather than write a mismatched layout into
    // the caller's buffer.
    const size_t gridSize = atomic_tiles_grid_size();
    if (gridSize != static_cast<size_t>(kTileGridBytes)) {
        setError("Tile grid size changed in the core.");
        return JNI_FALSE;
    }
    if (env->GetDirectBufferCapacity(grid) <
        static_cast<jlong>(gridSize)) {
        return JNI_FALSE;
    }
    if (env->GetDirectBufferCapacity(versions) <
        static_cast<jlong>(kTileVersionsBytes)) {
        return JNI_FALSE;
    }
    if (!atomic_tiles_get_grid(
            reinterpret_cast<uint32_t*>(gridDst))) {
        return JNI_FALSE;
    }
    uint32_t* palGen = reinterpret_cast<uint32_t*>(versionsDst);
    uint32_t* vramGen = palGen + ATOMIC_TILES_PALETTE_GENS;
    uint32_t* epoch = vramGen + ATOMIC_TILES_VRAM_SLOTS;
    uint32_t* flags = epoch + 1;
    if (!atomic_tiles_get_versions(palGen, vramGen, epoch, flags)) {
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

// ------------------------------------------------------------------
// Affine supersampling (Phase 2.5).
// ------------------------------------------------------------------

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeAffineAvailable(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    return atomic_affine_available() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeOamAvailable(JNIEnv* /* env */, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_coreMutex);
    return atomic_oam_available() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeGetOam(JNIEnv* env, jobject /* thiz */,
                                    jobject oam, jobject spriteIndex,
                                    jobject generations) {
    // One direct ByteBuffer with the raw OAM snapshot (1024 bytes),
    // one with the per-pixel winning sprite index plane (240*160
    // bytes), one with the per-scanline OAM generations (160 u32s,
    // 640 bytes). Fills them from the core for the frame retro_run
    // just produced. Returns false when OAM data is unavailable
    // (caller falls back to the ScaleFX pass for the frame) or the
    // buffers are too small / not direct.
    if (oam == nullptr || spriteIndex == nullptr ||
        generations == nullptr) {
        return JNI_FALSE;
    }
    uint8_t* oamDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(oam));
    if (oamDst == nullptr) return JNI_FALSE;
    uint8_t* indexDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(spriteIndex));
    if (indexDst == nullptr) return JNI_FALSE;
    uint8_t* generationsDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(generations));
    if (generationsDst == nullptr) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    // The sizes are a core contract: if the core ever changes one,
    // refuse rather than write a mismatched layout into the caller's
    // buffer.
    if (atomic_oam_snapshot_size() != static_cast<size_t>(kOamBytes) ||
        atomic_oam_sprite_index_size() !=
            static_cast<size_t>(kOamSpriteIndexBytes) ||
        atomic_oam_generations_size() !=
            static_cast<size_t>(kOamGenerationsBytes)) {
        setError("OAM data size changed in the core.");
        return JNI_FALSE;
    }
    if (env->GetDirectBufferCapacity(oam) <
            static_cast<jlong>(kOamBytes) ||
        env->GetDirectBufferCapacity(spriteIndex) <
            static_cast<jlong>(kOamSpriteIndexBytes) ||
        env->GetDirectBufferCapacity(generations) <
            static_cast<jlong>(kOamGenerationsBytes)) {
        return JNI_FALSE;
    }
    if (!atomic_oam_get_snapshot(oamDst)) return JNI_FALSE;
    if (!atomic_oam_get_sprite_index(indexDst)) return JNI_FALSE;
    if (!atomic_oam_get_generations(
            reinterpret_cast<uint32_t*>(generationsDst))) {
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_app_atomic_Bridge_nativeGetAffine(JNIEnv* env, jobject /* thiz */,
                                       jobject vram, jobject paletteHistory,
                                       jobject versions) {
    // One direct ByteBuffer with the game's VRAM (98304 bytes), one
    // with the per-scanline palette history (160*512 RGBA8888
    // bytes), one with the invalidation state (136 bytes: VRAM
    // version, epoch, 32 palette generations). Fills them from the
    // core for the frame retro_run just produced. Returns false when
    // affine data is unavailable (caller falls back to the
    // full-screen MMPX pass for the frame) or the buffers are too
    // small / not direct.
    if (vram == nullptr || paletteHistory == nullptr ||
        versions == nullptr) {
        return JNI_FALSE;
    }
    uint8_t* vramDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(vram));
    if (vramDst == nullptr) return JNI_FALSE;
    uint8_t* palDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(paletteHistory));
    if (palDst == nullptr) return JNI_FALSE;
    uint8_t* versionsDst =
        static_cast<uint8_t*>(env->GetDirectBufferAddress(versions));
    if (versionsDst == nullptr) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_coreMutex);
    clearError();
    // The sizes are a core contract: if the core ever changes one,
    // refuse rather than write a mismatched layout into the caller's
    // buffer.
    if (atomic_affine_vram_size() !=
            static_cast<size_t>(kAffineVramBytes) ||
        atomic_affine_palette_history_size() !=
            static_cast<size_t>(kAffinePaletteEntries * 2) ||
        atomic_affine_versions_size() !=
            static_cast<size_t>(kAffineVersionsBytes)) {
        setError("Affine data size changed in the core.");
        return JNI_FALSE;
    }
    if (env->GetDirectBufferCapacity(vram) <
            static_cast<jlong>(kAffineVramBytes) ||
        env->GetDirectBufferCapacity(paletteHistory) <
            static_cast<jlong>(kAffinePaletteEntries * 4) ||
        env->GetDirectBufferCapacity(versions) <
            static_cast<jlong>(kAffineVersionsBytes)) {
        return JNI_FALSE;
    }
    uint32_t vramVersion = 0;
    if (!atomic_affine_get_vram(vramDst, &vramVersion)) return JNI_FALSE;
    if (!atomic_layers_get_palette_history(g_affinePaletteHistory)) {
        return JNI_FALSE;
    }
    if (!atomic_affine_get_versions(
            reinterpret_cast<uint32_t*>(versionsDst))) {
        return JNI_FALSE;
    }
    // Convert mColor (RGB565 layout) -> RGBA8888, the same expansion
    // as the layer conversion. The palette texture is colour-only,
    // so the alpha is opaque.
    for (int p = 0; p < kAffinePaletteEntries; ++p) {
        const uint32_t argb = convertRgb565(g_affinePaletteHistory[p]);
        palDst[p * 4 + 0] = static_cast<uint8_t>((argb >> 16) & 0xFF);
        palDst[p * 4 + 1] = static_cast<uint8_t>((argb >> 8) & 0xFF);
        palDst[p * 4 + 2] = static_cast<uint8_t>(argb & 0xFF);
        palDst[p * 4 + 3] = 0xFF;
    }
    return JNI_TRUE;
}

JNIEXPORT jstring JNICALL
Java_app_atomic_Bridge_nativeLastError(JNIEnv* env, jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(g_errorMutex);
    return env->NewStringUTF(g_lastError.c_str());
}

}  // extern "C"
