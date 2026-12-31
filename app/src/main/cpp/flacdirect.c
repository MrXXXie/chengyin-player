/*
 * JNI bridge for dr_flac (public domain / MIT-0, https://github.com/mackron/dr_libs).
 * Decodes FLAC directly from a file descriptor (with offset/length) to left-justified
 * 32-bit integer PCM so the Kotlin player can reconstruct the exact source bit depth
 * (16/24/32-bit) and send it straight to the USB DAC without Android's 16-bit FLAC path.
 */
#define DR_FLAC_IMPLEMENTATION
#define DR_FLAC_NO_OGG
#include "dr_flac.h"

#include <jni.h>
#include <errno.h>
#include <string.h>
#include <unistd.h>
#include <stdlib.h>
#include <stdint.h>
#include <sys/stat.h>

typedef struct {
    int fd;
    off_t base;
    uint64_t length;
    uint64_t pos;
    int failed;
} FdReader;

typedef struct {
    drflac* flac;
    FdReader reader;
    uint64_t verified;   /* contiguous prefix starting at frame zero */
    uint64_t windowStart, windowEnd; /* separately decoded interval after fast seek */
    int failure;
    jbyteArray block;
    jobject digest;
    jmethodID update;
    uint8_t expected[16];
    int finalized;
} FlacHandle;

static size_t fd_read(void* user, void* out, size_t bytes) {
    FdReader* r = (FdReader*)user;
    if (!r || !out || bytes == 0) return 0;
    if (r->pos >= r->length) return 0;
    if (bytes > r->length - r->pos) bytes = (size_t)(r->length - r->pos);
    uint8_t* p = (uint8_t*)out;
    size_t total = 0;
    while (total < bytes) {
        ssize_t n = pread(r->fd, p + total, bytes - total, r->base + (off_t)(r->pos + total));
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) { r->failed = 1; break; }
        total += (size_t)n;
    }
    r->pos += total;
    return total;
}

static drflac_bool32 fd_seek(void* user, int offset, drflac_seek_origin origin) {
    FdReader* r = (FdReader*)user;
    if (!r) return DRFLAC_FALSE;
    int64_t target;
    if (origin == DRFLAC_SEEK_SET) {
        target = (int64_t)offset;
    } else if (origin == DRFLAC_SEEK_CUR) {
        target = (int64_t)r->pos + (int64_t)offset;
    } else {
        target = (int64_t)r->length + (int64_t)offset;
    }
    if (target < 0 || (uint64_t)target > r->length) return DRFLAC_FALSE;
    r->pos = (uint64_t)target;
    return DRFLAC_TRUE;
}

static drflac_bool32 fd_tell(void* user, drflac_int64* cursor) {
    FdReader* r = (FdReader*)user;
    if (!r || !cursor) return DRFLAC_FALSE;
    *cursor = (drflac_int64)r->pos;
    return DRFLAC_TRUE;
}

JNIEXPORT jlong JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeOpen(
        JNIEnv* env, jclass cls, jint fd, jlong offset, jlong length) {
    (void)env; (void)cls;
    if (fd < 0) return 0;
    struct stat st;
    if (fstat(fd, &st) != 0) return 0;
    uint64_t fileLen = (uint64_t)st.st_size;
    if (offset < 0 || (uint64_t)offset > fileLen) return 0;
    uint64_t avail = fileLen - (uint64_t)offset;
    uint64_t len = (length > 0) ? (uint64_t)length : avail;
    if (len > avail) return 0;
    if (len == 0) return 0;

    int dupfd = dup(fd);
    if (dupfd < 0) return 0;

    FlacHandle* h = (FlacHandle*)calloc(1, sizeof(FlacHandle));
    if (!h) {
        close(dupfd);
        return 0;
    }
    h->reader.fd = dupfd;
    h->reader.base = (off_t)offset;
    h->reader.length = len;
    h->reader.pos = 0;
    h->flac = drflac_open(fd_read, fd_seek, fd_tell, &h->reader, NULL);
    if (!h->flac) {
        close(dupfd);
        free(h);
        return 0;
    }
    // A frame-aligned truncation has no broken CRC. For unknown totals use the
    // STREAMINFO PCM checksum, when supplied. Standard FLAC starts with STREAMINFO.
    if (!h->flac->totalPCMFrameCount) {
        uint8_t header[42];
        uint64_t saved = h->reader.pos;
        h->reader.pos = 0;
        size_t got = fd_read(&h->reader, header, sizeof(header));
        h->reader.pos = saved;
        if (got == sizeof(header) && !memcmp(header, "fLaC", 4) &&
            (header[4] & 127) == 0 && header[5] == 0 && header[6] == 0 && header[7] == 34)
            memcpy(h->expected, header + 26, 16);
        uint8_t any = 0;
        for (int i = 0; i < 16; ++i) any |= h->expected[i];
        if (any) {
            jclass md = (*env)->FindClass(env, "java/security/MessageDigest");
            if (!md) goto fail;
            jmethodID get = (*env)->GetStaticMethodID(env, md, "getInstance", "(Ljava/lang/String;)Ljava/security/MessageDigest;");
            if (!get) goto fail;
            h->update = (*env)->GetMethodID(env, md, "update", "([BII)V");
            if (!h->update) goto fail;
            jstring alg = (*env)->NewStringUTF(env, "MD5");
            if (!alg) goto fail;
            jobject digest = (*env)->CallStaticObjectMethod(env, md, get, alg);
            if ((*env)->ExceptionCheck(env) || !digest) goto fail;
            jbyteArray block = (*env)->NewByteArray(env, 8192);
            if (!block) goto fail;
            h->block = (jbyteArray)(*env)->NewGlobalRef(env, block);
            if (!h->block) goto fail;
            h->digest = (*env)->NewGlobalRef(env, digest);
            if (!h->digest) goto fail;
        }
    }
    return (jlong)(intptr_t)h;
fail:
    if (h->block) (*env)->DeleteGlobalRef(env, h->block);
    drflac_close(h->flac);
    close(dupfd);
    free(h);
    return 0;
}

JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeSampleRate(JNIEnv* env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    return (h && h->flac) ? (jint)h->flac->sampleRate : 0;
}

JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeChannels(JNIEnv* env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    return (h && h->flac) ? (jint)h->flac->channels : 0;
}

JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeBitsPerSample(JNIEnv* env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    return (h && h->flac) ? (jint)h->flac->bitsPerSample : 0;
}

JNIEXPORT jlong JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeTotalFrames(JNIEnv* env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    return (h && h->flac) ? (jlong)h->flac->totalPCMFrameCount : 0;
}

// Hash only the new suffix, in little-endian signed source precision.
static int hash_pcm(JNIEnv* env, FlacHandle* h, const drflac_int32* samples, size_t count) {
    uint8_t bytes[8192];
    const int width = (h->flac->bitsPerSample + 7) / 8;
    if (width < 1 || width > 4) return 0;
    while (count) {
        size_t n = sizeof(bytes) / width;
        if (n > count) n = count;
        for (size_t i = 0; i < n; i++) {
            int32_t s = samples[i] >> (32 - h->flac->bitsPerSample);
            for (int j = 0; j < width; ++j) bytes[i * width + j] = (uint8_t)((uint32_t)s >> (8*j));
        }
        (*env)->SetByteArrayRegion(env, h->block, 0, (jsize)(n * width), (const jbyte*)bytes);
        if ((*env)->ExceptionCheck(env)) return 0;
        (*env)->CallVoidMethod(env, h->digest, h->update, h->block, 0, (jint)(n * width));
        if ((*env)->ExceptionCheck(env)) return 0;
        count -= n;
        samples += n;
    }
    return 1;
}

static int checked_read(JNIEnv* env, FlacHandle* h, int frames, drflac_int32* out) {
    if (h->failure) return h->failure;
    drflac* f = h->flac;
    uint64_t start = f->currentPCMFrame;
    if ((start > h->verified && (start < h->windowStart || start > h->windowEnd)) ||
        f->bs.cyCorrupt) return h->failure = -3;
    f->bs.cyReading = DRFLAC_TRUE;
    uint64_t n = drflac_read_pcm_frames_s32(f, frames, out);
    f->bs.cyReading = DRFLAC_FALSE;
    if (h->reader.failed) return h->failure = -5;
    if (f->bs.cyCorrupt || f->currentPCMFrame != start + n) return h->failure = -3;
    if (f->totalPCMFrameCount && ((!n && start < f->totalPCMFrameCount) ||
        start + n > f->totalPCMFrameCount)) return h->failure = -4;
    if (start > h->verified) {
        if (start + n > h->windowEnd) h->windowEnd = start + n;
    } else if (start + n > h->verified) {
        if (h->digest && (h->finalized || !hash_pcm(env, h, out + (h->verified - start) * f->channels,
                (size_t)(start + n - h->verified) * f->channels))) return h->failure = -4;
        h->verified = start + n;
    }
    if (!n && h->digest && !h->finalized) {
        jclass md = (*env)->GetObjectClass(env, h->digest);
        if (!md) return h->failure = -4;
        jmethodID end = (*env)->GetMethodID(env, md, "digest", "()[B");
        if (!end) return h->failure = -4;
        jbyteArray sum = (jbyteArray)(*env)->CallObjectMethod(env, h->digest, end);
        if ((*env)->ExceptionCheck(env) || !sum || (*env)->GetArrayLength(env, sum) != 16) return h->failure = -4;
        uint8_t actual[16];
        (*env)->GetByteArrayRegion(env, sum, 0, 16, (jbyte*)actual);
        if (memcmp(actual, h->expected, 16)) return h->failure = -4;
        h->finalized = 1;
    }
    return (int)n;
}

JNIEXPORT jboolean JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeSeekToPcmFrame(
        JNIEnv* env, jclass cls, jlong handle, jlong frameIndex) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    if (!h || !h->flac || frameIndex < 0) return JNI_FALSE;
    if (h->flac->totalPCMFrameCount > 0 &&
        (drflac_uint64)frameIndex >= h->flac->totalPCMFrameCount) {
        return JNI_FALSE;
    }
    if (h->failure || h->flac->bs.cyCorrupt) return JNI_FALSE;
    uint64_t target = (uint64_t)frameIndex;
    // Keep unknown-total streams sequential for the running STREAMINFO digest.
    // A distant jump checks the containing frame and a lead-in, not the whole file.
    const uint64_t lead = 32768;
    const int cached = target <= h->verified ||
        (target >= h->windowStart && target <= h->windowEnd);
    if (cached || (h->flac->totalPCMFrameCount && target > h->verified + lead)) {
        uint64_t at = cached ? target : target - lead;
        if (h->flac->currentPCMFrame != at &&
            (!drflac_seek_to_pcm_frame(h->flac, at) || h->reader.failed ||
             h->flac->currentPCMFrame != at)) {
            h->failure = -3;
            return JNI_FALSE;
        }
        if (!cached) h->windowStart = h->windowEnd = at;
    } else if (h->flac->currentPCMFrame > target || h->flac->currentPCMFrame > h->verified) {
        if (!drflac_seek_to_pcm_frame(h->flac, h->verified) ||
            h->flac->currentPCMFrame != h->verified) return JNI_FALSE;
    }
    drflac_int32 scratch[4096];
    while (h->flac->currentPCMFrame < target) {
        uint64_t left = target - h->flac->currentPCMFrame;
        int batch = 4096 / h->flac->channels;
        if (left < (uint64_t)batch) batch = (int)left;
        if (checked_read(env, h, batch, scratch) != batch) return JNI_FALSE;
    }
    // Check the actual decoded block, not just the requested seek counter.
    if (h->flac->currentFLACFrame.pcmFramesRemaining) {
        drflac_uint64 first, last;
        drflac__get_pcm_frame_range_of_current_flac_frame(h->flac, &first, &last);
        if (target < first || target > last ||
            last - target + 1 != h->flac->currentFLACFrame.pcmFramesRemaining) {
            h->failure = -3;
            return JNI_FALSE;
        }
    }
    return h->flac->currentPCMFrame == target ? JNI_TRUE : JNI_FALSE;
}

// A separate decoder owns its fd and uses pread. It never seeks the live cursor.
JNIEXPORT jlong JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeOpenAudit(
        JNIEnv* env, jclass cls, jlong handle) {
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    if (!h || !h->flac || h->windowStart <= h->verified) return 0;
    (void)env; (void)cls;
    // Transfer ownership without reading another metadata block on the producer.
    FlacHandle* copy = (FlacHandle*)calloc(1, sizeof(FlacHandle));
    if (!copy) return 0;
    copy->reader.fd = dup(h->reader.fd);
    if (copy->reader.fd < 0) { free(copy); return 0; }
    copy->reader.length = h->reader.length;
    copy->reader.base = h->reader.base;
    return (jlong)(intptr_t)copy;
}

JNIEXPORT jboolean JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeHasDigest(
        JNIEnv* env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    return h && h->digest ? JNI_TRUE : JNI_FALSE;
}

/*
 * Reads up to `frames` interleaved PCM frames as left-justified int32 (native endian, little on Android)
 * into the direct ByteBuffer from its start. Returns frames read, 0 at end, or negative on error.
 */
JNIEXPORT jint JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeReadS32(
        JNIEnv* env, jclass cls, jlong handle, jobject buffer, jint frames) {
    (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    if (!h) return -1;
    if (!h->flac) {
        // Only a known-length audit handle starts without a decoder.
        h->flac = drflac_open(fd_read, fd_seek, fd_tell, &h->reader, NULL);
        if (!h->flac || !h->flac->totalPCMFrameCount) return -5;
    }
    if (frames <= 0) return 0;
    void* addr = (*env)->GetDirectBufferAddress(env, buffer);
    jlong cap = (*env)->GetDirectBufferCapacity(env, buffer);
    if (!addr || cap <= 0) return -2;
    size_t frameBytes = (size_t)4 * (size_t)h->flac->channels;
    size_t maxFrames = (size_t)cap / frameBytes;
    if ((size_t)frames > maxFrames) frames = (jint)maxFrames;
    if (frames <= 0) return 0;
    return checked_read(env, h, frames, (drflac_int32*)addr);
}

JNIEXPORT void JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeClose(JNIEnv* env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    if (!h) return;
    if (h->block) (*env)->DeleteGlobalRef(env, h->block);
    if (h->digest) (*env)->DeleteGlobalRef(env, h->digest);
    if (h->flac) drflac_close(h->flac);
    if (h->reader.fd >= 0) close(h->reader.fd);
    free(h);
}
