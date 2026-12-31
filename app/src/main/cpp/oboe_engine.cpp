// Oboe / AAudio exclusive output engine for LocalAudioPlayer.
// All formats are normalized to our own codes:
//   0 = PCM I16, 1 = PCM Float, 2 = PCM I24 packed, 3 = PCM I32
#include <jni.h>
#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

namespace {

struct Engine {
    std::shared_ptr<oboe::AudioStream> stream;
    std::atomic<int64_t> framesWritten{0};
    std::atomic<bool> running{false};
    int sampleRate = 0;
    int channelCount = 0;
    int formatCode = 0;
};

std::atomic<int> gLastOpenResult{0};

oboe::AudioFormat toOboeFormat(int code) {
    switch (code) {
        case 1: return oboe::AudioFormat::Float;
        case 2: return oboe::AudioFormat::I24;
        case 3: return oboe::AudioFormat::I32;
        case 0: return oboe::AudioFormat::I16;
        default: return oboe::AudioFormat::Unspecified;
    }
}

int fromOboeFormat(oboe::AudioFormat f) {
    switch (f) {
        case oboe::AudioFormat::Float: return 1;
        case oboe::AudioFormat::I24: return 2;
        case oboe::AudioFormat::I32: return 3;
        case oboe::AudioFormat::I16: return 0;
        default: return -1;
    }
}

int bytesPerSample(int formatCode) {
    switch (formatCode) {
        case 1: return 4;
        case 2: return 3;
        case 3: return 4;
        case 0: return 2;
        default: return 0;
    }
}

Engine *fromHandle(jlong handle) {
    return reinterpret_cast<Engine *>(static_cast<intptr_t>(handle));
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeLastError(JNIEnv *, jobject) {
    return gLastOpenResult.load();
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeOpen(
        JNIEnv *, jobject,
        jint sampleRate, jint channelCount, jint formatCode,
        jint deviceId, jint performanceMode, jint sharingMode, jint bufferFrames) {
    gLastOpenResult.store(0);
    if (formatCode < 0 || formatCode > 3 || channelCount < 1 || channelCount > 2 ||
        sampleRate < 8000 || sampleRate > 384000) {
        gLastOpenResult.store(static_cast<int>(oboe::Result::ErrorInvalidFormat));
        return 0;
    }
    auto *engine = new Engine();
    engine->sampleRate = sampleRate;
    engine->channelCount = channelCount;
    engine->formatCode = formatCode;

    oboe::AudioStreamBuilder builder;
    const int32_t resolvedDeviceId = deviceId < 0 ? 0 : deviceId;
    builder.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(performanceMode == 1 ? oboe::PerformanceMode::LowLatency
                                                       : oboe::PerformanceMode::None)
            ->setSharingMode(sharingMode == 0 ? oboe::SharingMode::Exclusive
                                              : oboe::SharingMode::Shared)
            ->setFormat(toOboeFormat(formatCode))
            ->setSampleRate(sampleRate)
            ->setChannelCount(channelCount)
            ->setDeviceId(resolvedDeviceId)
            ->setChannelConversionAllowed(false)
            ->setFormatConversionAllowed(false)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::None);
    if (bufferFrames > 0) {
        builder.setBufferCapacityInFrames(bufferFrames);
    }

    std::shared_ptr<oboe::AudioStream> stream;
    oboe::Result result = builder.openStream(stream);
    if (result != oboe::Result::OK || stream == nullptr) {
        gLastOpenResult.store(static_cast<int>(result));
        delete engine;
        return 0;
    }
    engine->stream = stream;
    return static_cast<jlong>(reinterpret_cast<intptr_t>(engine));
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeStart(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    oboe::Result r = e->stream->requestStart();
    if (r == oboe::Result::OK) e->running.store(true);
    return static_cast<jint>(r);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativePause(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    oboe::Result r = e->stream->requestPause();
    if (r == oboe::Result::OK) e->running.store(false);
    return static_cast<jint>(r);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeStop(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    oboe::Result r = e->stream->requestStop();
    e->running.store(false);
    return static_cast<jint>(r);
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeFlush(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    oboe::Result r = e->stream->requestFlush();
    e->framesWritten.store(0);
    return static_cast<jint>(r);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeClose(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e) return;
    if (e->stream) {
        e->stream->stop();
        e->stream->close();
        e->stream.reset();
    }
    delete e;
}

// Returns frames written (>= 0) or negative Oboe error code.
extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeWrite(
        JNIEnv *env, jobject, jlong handle, jobject buffer, jint offset, jint size, jint timeoutNanos) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    auto *base = static_cast<uint8_t *>(env->GetDirectBufferAddress(buffer));
    if (base == nullptr) return -2;
    const int bpf = bytesPerSample(e->formatCode) * e->channelCount;
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (bpf <= 0 || offset < 0 || size < 0 || size % bpf != 0 ||
        static_cast<jlong>(offset) + size > capacity || timeoutNanos < 0) return -3;
    if (size == 0) return 0;
    // One native operation per acknowledgement: never hide a consumed prefix behind
    // an error from a subsequent call. Media3 owns retries for the remaining suffix.
    const int32_t requested = size / bpf;
    auto r = e->stream->write(base + offset, requested, timeoutNanos);
    if (!r) return static_cast<jint>(r.error());
    const int32_t written = r.value();
    if (written < 0 || written > requested) return -3;
    e->framesWritten.fetch_add(written);
    return written;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetSharingMode(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    return e->stream->getSharingMode() == oboe::SharingMode::Exclusive ? 0 : 1;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetSampleRate(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return 0;
    return e->stream->getSampleRate();
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetFormat(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    return fromOboeFormat(e->stream->getFormat());
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetChannelCount(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return 0;
    return e->stream->getChannelCount();
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetDeviceId(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    return e->stream->getDeviceId();
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetBufferSizeInFrames(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    return e->stream->getBufferSizeInFrames();
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetBufferCapacityInFrames(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    return e->stream->getBufferCapacityInFrames();
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetXRunCount(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return -1;
    oboe::ResultWithValue<int32_t> r = e->stream->getXRunCount();
    return r ? static_cast<jint>(r.value()) : static_cast<jint>(r.error());
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetPositionUs(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e || !e->stream) return 0;
    int64_t framePosition = 0;
    int64_t timeNanoseconds = 0;
    oboe::Result r = e->stream->getTimestamp(CLOCK_MONOTONIC, &framePosition, &timeNanoseconds);
    int64_t frames = (r == oboe::Result::OK && framePosition > 0)
                         ? framePosition
                         : e->framesWritten.load();
    int sr = e->stream->getSampleRate();
    if (sr <= 0) sr = e->sampleRate;
    if (sr <= 0) return 0;
    return static_cast<jlong>((frames * 1000000LL) / sr);
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_localaudio_player_audio_OboeNative_nativeGetFramesWritten(JNIEnv *, jobject, jlong handle) {
    Engine *e = fromHandle(handle);
    if (!e) return 0;
    return e->framesWritten.load();
}
