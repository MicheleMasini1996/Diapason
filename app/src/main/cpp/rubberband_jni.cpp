// JNI bridge between the Kotlin audio processor and the Rubber Band time-stretcher.
//
// The Kotlin side works with interleaved 16-bit PCM in direct ByteBuffers; Rubber Band works
// with one float array per channel. This file converts between the two and hides Rubber Band's
// real-time "start pad / start delay" handling, so Kotlin sees output that is aligned in time
// with its input.

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

#include "rubberband/RubberBandStretcher.h"

using RubberBand::RubberBandStretcher;

namespace {

constexpr const char *kTag = "DiapasonRB";
// Rubber Band never receives more than this many frames in one process() call.
constexpr size_t kMaxBlock = 1024;

struct Stretcher {
    RubberBandStretcher *rb = nullptr;
    int channels = 0;
    // One float buffer per channel, used for both input and output.
    std::vector<std::vector<float>> planar;
    std::vector<float *> planarPtrs;
    // Output frames still to throw away after a reset (Rubber Band's start delay).
    size_t discardRemaining = 0;

    void prime() {
        // Feed the preferred amount of silence and remember how much output to drop, so that the
        // first real output frame lines up with the first real input frame.
        size_t pad = rb->getPreferredStartPad();
        discardRemaining = rb->getStartDelay();
        for (auto &ch : planar) std::fill(ch.begin(), ch.end(), 0.0f);
        while (pad > 0) {
            size_t n = std::min(pad, kMaxBlock);
            rb->process(planarPtrs.data(), n, false);
            pad -= n;
        }
    }

    // Drops the start-delay frames as soon as Rubber Band makes them available.
    void dropDelay() {
        while (discardRemaining > 0) {
            int avail = rb->available();
            if (avail <= 0) return;
            size_t n = std::min({discardRemaining, (size_t) avail, kMaxBlock});
            rb->retrieve(planarPtrs.data(), n);
            discardRemaining -= n;
        }
    }
};

Stretcher *fromHandle(jlong handle) { return reinterpret_cast<Stretcher *>(handle); }

int buildOptions(jboolean finer, jboolean formantPreserved) {
    int options = RubberBandStretcher::OptionProcessRealTime
                  | RubberBandStretcher::OptionThreadingNever
                  | RubberBandStretcher::OptionChannelsTogether
                  | RubberBandStretcher::OptionPitchHighConsistency;
    options |= finer ? RubberBandStretcher::OptionEngineFiner : RubberBandStretcher::OptionEngineFaster;
    if (formantPreserved) options |= RubberBandStretcher::OptionFormantPreserved;
    return options;
}

inline float s16ToFloat(int16_t v) { return (float) v * (1.0f / 32768.0f); }

inline int16_t floatToS16(float v) {
    float scaled = v * 32767.0f;
    if (scaled > 32767.0f) scaled = 32767.0f;
    if (scaled < -32768.0f) scaled = -32768.0f;
    return (int16_t) lrintf(scaled);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_create(
        JNIEnv *, jobject, jint sampleRate, jint channels, jboolean finer,
        jboolean formantPreserved, jdouble timeRatio, jdouble pitchScale) {
    auto *s = new Stretcher();
    s->channels = channels;
    s->rb = new RubberBandStretcher((size_t) sampleRate, (size_t) channels,
                                    buildOptions(finer, formantPreserved), timeRatio, pitchScale);
    s->rb->setMaxProcessSize(kMaxBlock);
    s->planar.assign(channels, std::vector<float>(kMaxBlock));
    for (auto &ch : s->planar) s->planarPtrs.push_back(ch.data());
    s->prime();
    __android_log_print(ANDROID_LOG_INFO, kTag, "created: %d Hz, %d ch, engine R%d", sampleRate,
                        channels, s->rb->getEngineVersion());
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_destroy(JNIEnv *, jobject, jlong handle) {
    Stretcher *s = fromHandle(handle);
    if (!s) return;
    delete s->rb;
    delete s;
}

JNIEXPORT void JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_reset(
        JNIEnv *, jobject, jlong handle, jdouble timeRatio, jdouble pitchScale) {
    Stretcher *s = fromHandle(handle);
    s->rb->reset();
    s->rb->setTimeRatio(timeRatio);
    s->rb->setPitchScale(pitchScale);
    s->prime();
}

JNIEXPORT void JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_setTimeRatio(
        JNIEnv *, jobject, jlong handle, jdouble ratio) {
    fromHandle(handle)->rb->setTimeRatio(ratio);
}

JNIEXPORT void JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_setPitchScale(
        JNIEnv *, jobject, jlong handle, jdouble scale) {
    fromHandle(handle)->rb->setPitchScale(scale);
}

JNIEXPORT void JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_setFormantPreserved(
        JNIEnv *, jobject, jlong handle, jboolean preserved) {
    fromHandle(handle)->rb->setFormantOption(
            preserved ? RubberBandStretcher::OptionFormantPreserved
                      : RubberBandStretcher::OptionFormantShifted);
}

JNIEXPORT jint JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_startDelay(JNIEnv *, jobject, jlong handle) {
    return (jint) fromHandle(handle)->rb->getStartDelay();
}

// Feeds `frames` interleaved 16-bit frames, read from `input` at `offsetBytes`.
// With isFinal=true (and usually frames=0) the stretcher flushes everything it still holds.
JNIEXPORT void JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_process(
        JNIEnv *env, jobject, jlong handle, jobject input, jint offsetBytes, jint frames,
        jboolean isFinal) {
    Stretcher *s = fromHandle(handle);
    const int16_t *src = nullptr;
    if (frames > 0) {
        auto *base = static_cast<uint8_t *>(env->GetDirectBufferAddress(input));
        src = reinterpret_cast<const int16_t *>(base + offsetBytes);
    }
    const int ch = s->channels;
    int remaining = frames;
    do {
        size_t n = std::min((size_t) remaining, kMaxBlock);
        for (size_t i = 0; i < n; ++i) {
            for (int c = 0; c < ch; ++c) s->planar[c][i] = s16ToFloat(src[i * ch + c]);
        }
        remaining -= (int) n;
        s->rb->process(s->planarPtrs.data(), n, isFinal && remaining == 0);
        if (src) src += n * ch;
    } while (remaining > 0);
}

// Frames ready to be retrieved, or -1 when the stream has ended and everything was retrieved.
JNIEXPORT jint JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_available(JNIEnv *, jobject, jlong handle) {
    Stretcher *s = fromHandle(handle);
    s->dropDelay();
    if (s->discardRemaining > 0) {
        int avail = s->rb->available();
        return avail < 0 ? -1 : 0;
    }
    return s->rb->available();
}

// Writes up to maxFrames interleaved 16-bit frames into `output` at `offsetBytes`.
// Returns the number of frames written.
JNIEXPORT jint JNICALL
Java_it_michele_diapason_audio_player_RubberBandNative_retrieve(
        JNIEnv *env, jobject, jlong handle, jobject output, jint offsetBytes, jint maxFrames) {
    Stretcher *s = fromHandle(handle);
    s->dropDelay();
    if (s->discardRemaining > 0) return 0;
    auto *base = static_cast<uint8_t *>(env->GetDirectBufferAddress(output));
    auto *dst = reinterpret_cast<int16_t *>(base + offsetBytes);
    const int ch = s->channels;
    int written = 0;
    while (written < maxFrames) {
        int avail = s->rb->available();
        if (avail <= 0) break;
        size_t n = std::min({(size_t) avail, (size_t) (maxFrames - written), kMaxBlock});
        size_t got = s->rb->retrieve(s->planarPtrs.data(), n);
        if (got == 0) break;
        for (size_t i = 0; i < got; ++i) {
            for (int c = 0; c < ch; ++c) dst[i * ch + c] = floatToS16(s->planar[c][i]);
        }
        dst += got * ch;
        written += (int) got;
    }
    return written;
}

}  // extern "C"
