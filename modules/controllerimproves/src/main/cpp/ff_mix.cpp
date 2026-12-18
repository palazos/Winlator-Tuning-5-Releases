#include "ff_mix.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <thread>
#include <tuple>
#include <unordered_map>
#include <vector>

#include <time.h>

/* The app plays a 1500 ms one-shot and needs a refresh before it ends. */
static const uint16_t kDurationMs = 1500;
static const uint64_t kTickMs = 10;
static const uint64_t kSlowPeriodMs = 80;
static const uint64_t kGuardHoldMs = 2000;
static const uint64_t kGuardFadeMs = 500;
static const int kGuardBand = 1311;
static const int kSendStep = 2048;
static const uint64_t kSendGapMs = 40;
static const uint64_t kRefreshMs = 1000;
static const int kFull = 65535;
static const int kLevelMax = 32767;

extern "C" void fakeinput_send_vibration(int strong, int weak, uint16_t duration_ms, uint16_t slot);

struct Key {
    int slot;
    int id;
    bool operator==(const Key &o) const { return slot == o.slot && id == o.id; }
};

struct KeyHash {
    size_t operator()(const Key &k) const {
        return (static_cast<size_t>(k.slot) << 16) ^ static_cast<size_t>(k.id);
    }
};

struct Run {
    struct ff_effect fx{};
    bool playing = false;
    /* -1: replay length 0, runs until stopped. Otherwise iterations left. */
    int left = 0;
    bool delaying = false;
    uint64_t phase_start = 0;
};

struct SlotOut {
    int strong = 0;
    int weak = 0;
    bool sent = false;
    uint64_t sent_at = 0;
    int pend_strong = 0;
    int pend_weak = 0;
    bool pending = false;
    int guard_anchor = 0;
    uint64_t guard_since = 0;
    bool guard_fading = false;
};

static std::mutex g_mu;
static std::condition_variable g_cv;
static std::unordered_map<Key, Run, KeyHash> g_runs;
static std::unordered_map<int, int> g_next_id;
static std::unordered_map<int, int> g_gain;
static std::unordered_map<int, SlotOut> g_out;
static std::atomic<bool> g_started{false};

static uint64_t now_ms() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<uint64_t>(ts.tv_sec) * 1000ull + static_cast<uint64_t>(ts.tv_nsec) / 1000000ull;
}

static int clamp_motor(int v) {
    return std::max(0, std::min(kFull, v));
}

static int share_of(int level) {
    int a = level < 0 ? -level : level;
    if (a > kLevelMax) a = kLevelMax;
    return a * kFull / kLevelMax;
}

static int enveloped(int level, const struct ff_envelope &env, uint64_t t, uint16_t length) {
    int shaped = level;
    if (env.attack_length && t < env.attack_length) {
        int from = static_cast<int>(env.attack_level);
        if (level < 0) from = -from;
        shaped = from + (level - from) * static_cast<int>(t) / env.attack_length;
    }
    if (length && env.fade_length && t + env.fade_length >= length) {
        int into = static_cast<int>(t + env.fade_length - length);
        int fade = env.fade_length;
        if (into > fade) into = fade;
        int to = static_cast<int>(env.fade_level);
        if (level < 0) to = -to;
        shaped = shaped + (to - shaped) * into / fade;
    }
    return shaped;
}

static float wave(uint16_t waveform, float p) {
    const float pi = 3.14159265f;
    if (waveform == FF_SQUARE) return p < 0.5f ? 1.f : -1.f;
    if (waveform == FF_TRIANGLE) {
        if (p < 0.25f) return p / 0.25f;
        if (p < 0.75f) return 1.f - (p - 0.25f) / 0.25f;
        return -1.f + (p - 0.75f) / 0.25f;
    }
    if (waveform == FF_SAW_UP) return -1.f + 2.f * p;
    if (waveform == FF_SAW_DOWN) return 1.f - 2.f * p;
    return sinf(2.f * pi * p);
}

struct Mix {
    int strong;
    int weak;
    int guarded;
};

static Mix sample_run(const Run &run, uint64_t now) {
    Mix m{0, 0, 0};
    if (!run.playing) return m;
    uint64_t elapsed = now - run.phase_start;
    const uint16_t delay = run.fx.replay.delay;
    const uint16_t length = run.fx.replay.length;
    if (run.delaying) {
        if (elapsed < delay) return m;
        elapsed -= delay;
    }
    if (length && elapsed >= length) return m;

    if (run.fx.type == FF_RUMBLE) {
        m.strong = run.fx.u.rumble.strong_magnitude;
        m.weak = run.fx.u.rumble.weak_magnitude;
        return m;
    }
    if (run.fx.type == FF_CONSTANT) {
        int level = enveloped(run.fx.u.constant.level, run.fx.u.constant.envelope, elapsed, length);
        m.strong = share_of(level);
        m.guarded = m.strong;
        return m;
    }
    if (run.fx.type == FF_RAMP) {
        int start = run.fx.u.ramp.start_level;
        int end = run.fx.u.ramp.end_level;
        int level = start;
        if (length) level = start + (end - start) * static_cast<int>(elapsed) / length;
        level = enveloped(level, run.fx.u.ramp.envelope, elapsed, length);
        m.strong = share_of(level);
        m.guarded = m.strong;
        return m;
    }
    if (run.fx.type == FF_PERIODIC) {
        const auto &p = run.fx.u.periodic;
        if (p.period == 0 || p.period >= kSlowPeriodMs) {
            float cyc = 0.f;
            if (p.period) {
                float phase = std::min(p.phase, static_cast<uint16_t>(36000)) / 36000.f;
                cyc = fmodf(static_cast<float>(elapsed) / p.period + phase, 1.f);
            }
            float w = wave(p.waveform, cyc);
            int level = p.offset + static_cast<int>(p.magnitude * w);
            level = enveloped(level, p.envelope, elapsed, length);
            m.strong = share_of(level);
            return m;
        }
        int buzz = share_of(p.offset) + static_cast<int>(0.7f * share_of(p.magnitude));
        m.weak = clamp_motor(buzz);
        return m;
    }
    return m;
}

static void advance(Run &run, uint64_t now) {
    if (!run.playing) return;
    uint64_t elapsed = now - run.phase_start;
    const uint16_t delay = run.fx.replay.delay;
    const uint16_t length = run.fx.replay.length;
    if (run.delaying) {
        if (elapsed < delay) return;
        run.delaying = false;
        run.phase_start = now;
        elapsed = 0;
    }
    if (length == 0) return;
    if (elapsed < length) return;
    if (run.left > 1) {
        run.left -= 1;
        run.delaying = delay > 0;
        run.phase_start = now;
        return;
    }
    run.playing = false;
    run.left = 0;
}

static bool moved(int a, int b) {
    int d = a - b;
    if (d < 0) d = -d;
    if ((a == 0) != (b == 0)) return true;
    return d >= kSendStep;
}

static void queue_send(std::vector<std::tuple<int, int, int>> &out, int slot, int strong, int weak) {
    out.emplace_back(slot, strong, weak);
}

/* Under the lock. Fills packets to send after the lock is dropped. */
static bool tick(uint64_t now, std::vector<std::tuple<int, int, int>> &packets) {
    bool any = false;
    std::vector<int> slots;
    for (auto &kv : g_runs) {
        advance(kv.second, now);
        if (kv.second.playing) {
            any = true;
            if (std::find(slots.begin(), slots.end(), kv.first.slot) == slots.end())
                slots.push_back(kv.first.slot);
        }
    }
    for (auto &kv : g_out) {
        if (std::find(slots.begin(), slots.end(), kv.first) == slots.end())
            slots.push_back(kv.first);
    }

    for (int slot : slots) {
        int strong = 0;
        int weak = 0;
        int guarded = 0;
        bool playing = false;
        for (auto &kv : g_runs) {
            if (kv.first.slot != slot || !kv.second.playing) continue;
            playing = true;
            Mix m = sample_run(kv.second, now);
            strong += m.strong;
            weak += m.weak;
            guarded += m.guarded;
        }
        int gain = kFull;
        auto git = g_gain.find(slot);
        if (git != g_gain.end()) gain = git->second;
        strong = clamp_motor(strong * gain / kFull);
        weak = clamp_motor(weak * gain / kFull);
        guarded = clamp_motor(guarded * gain / kFull);

        SlotOut &o = g_out[slot];
        int gdelta = guarded - o.guard_anchor;
        if (gdelta < 0) gdelta = -gdelta;
        if (!o.guard_since || gdelta > kGuardBand) {
            o.guard_anchor = guarded;
            o.guard_since = now;
            o.guard_fading = false;
        } else if (now - o.guard_since > kGuardHoldMs) {
            o.guard_fading = true;
            uint64_t into = now - o.guard_since - kGuardHoldMs;
            if (into >= kGuardFadeMs) {
                strong = clamp_motor(strong - guarded);
            } else {
                int faded = static_cast<int>(guarded * (kGuardFadeMs - into) / kGuardFadeMs);
                strong = clamp_motor(strong - guarded + faded);
            }
        }

        bool live = playing && (strong || weak);
        if (!live) {
            if (o.sent && (o.strong || o.weak)) {
                o.strong = 0;
                o.weak = 0;
                o.pending = false;
                o.sent_at = now;
                queue_send(packets, slot, 0, 0);
            }
            continue;
        }
        any = true;
        bool due = !o.sent || moved(strong, o.strong) || moved(weak, o.weak);
        bool refresh = o.sent && !due && now - o.sent_at >= kRefreshMs;
        if (due && o.sent && (o.strong || o.weak) && now - o.sent_at < kSendGapMs) {
            o.pend_strong = strong;
            o.pend_weak = weak;
            o.pending = true;
            continue;
        }
        if (o.pending && now - o.sent_at >= kSendGapMs) {
            strong = o.pend_strong;
            weak = o.pend_weak;
            o.pending = false;
            due = true;
        }
        if (!due && !refresh) continue;
        o.strong = strong;
        o.weak = weak;
        o.sent = true;
        o.sent_at = now;
        queue_send(packets, slot, strong, weak);
    }
    return any;
}

static void loop() {
    std::unique_lock<std::mutex> lock(g_mu);
    while (true) {
        std::vector<std::tuple<int, int, int>> packets;
        bool any = tick(now_ms(), packets);
        lock.unlock();
        for (auto &p : packets) {
            int slot, strong, weak;
            std::tie(slot, strong, weak) = p;
            uint16_t duration = (strong || weak) ? kDurationMs : 0;
            fakeinput_send_vibration(strong, weak, duration, static_cast<uint16_t>(slot));
        }
        lock.lock();
        if (any) {
            lock.unlock();
            std::this_thread::sleep_for(std::chrono::milliseconds(kTickMs));
            lock.lock();
        } else {
            g_cv.wait_for(lock, std::chrono::milliseconds(200));
        }
    }
}

static void ensure_thread() {
    bool expected = false;
    if (g_started.compare_exchange_strong(expected, true)) {
        std::thread(loop).detach();
    }
    g_cv.notify_one();
}

static void start_run(Run &run, int value, uint64_t now) {
    run.playing = true;
    run.left = run.fx.replay.length == 0 ? -1 : std::max(1, value);
    run.delaying = run.fx.replay.delay > 0;
    run.phase_start = now;
}

static bool effect_level(const struct ff_effect *effect) {
    if (effect->type == FF_RUMBLE)
        return effect->u.rumble.strong_magnitude || effect->u.rumble.weak_magnitude;
    if (effect->type == FF_PERIODIC)
        return effect->u.periodic.magnitude || effect->u.periodic.offset;
    if (effect->type == FF_CONSTANT)
        return effect->u.constant.level != 0;
    if (effect->type == FF_RAMP)
        return effect->u.ramp.start_level || effect->u.ramp.end_level;
    return false;
}

void ff_upload(int slot, struct ff_effect *effect) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (effect->id < 0) {
        int &next = g_next_id[slot];
        effect->id = next++;
    }
    Key key{slot, effect->id};
    auto it = g_runs.find(key);
    bool level = effect_level(effect);
    if (it == g_runs.end()) {
        Run run;
        run.fx = *effect;
        if (level) start_run(run, 1, now_ms());
        g_runs.emplace(key, run);
    } else {
        bool playing = it->second.playing;
        int left = it->second.left;
        bool delaying = it->second.delaying;
        uint64_t phase = it->second.phase_start;
        it->second.fx = *effect;
        it->second.playing = playing;
        it->second.left = left;
        it->second.delaying = delaying;
        it->second.phase_start = phase;
        if (!level) it->second.playing = false;
        else if (!playing) start_run(it->second, 1, now_ms());
    }
    ensure_thread();
}

void ff_erase(int slot, int id) {
    std::lock_guard<std::mutex> lock(g_mu);
    g_runs.erase(Key{slot, id});
    ensure_thread();
}

void ff_event(int slot, int code, int value) {
    std::lock_guard<std::mutex> lock(g_mu);
    if (code == FF_GAIN) {
        g_gain[slot] = std::max(0, std::min(kFull, value));
        ensure_thread();
        return;
    }
    if (code == FF_AUTOCENTER) return;
    auto it = g_runs.find(Key{slot, code});
    if (it == g_runs.end()) return;
    if (value > 0) {
        if (it->second.playing && it->second.fx.replay.length == 0) return;
        start_run(it->second, value, now_ms());
    } else {
        it->second.playing = false;
    }
    ensure_thread();
}
