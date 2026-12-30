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
#include <unistd.h>
#include <stdlib.h>
#include <stdint.h>
#include <sys/stat.h>

typedef struct {
    int fd;
    off_t base;
    uint64_t length;
    uint64_t pos;
} FdReader;

typedef struct {
    drflac* flac;
    FdReader reader;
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
        if (n <= 0) break;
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
    if (len == 0 || len > avail) len = avail;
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
    return (jlong)(intptr_t)h;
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
    return drflac_seek_to_pcm_frame(h->flac, (drflac_uint64)frameIndex) ? JNI_TRUE : JNI_FALSE;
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
    if (!h || !h->flac) return -1;
    if (frames <= 0) return 0;
    void* addr = (*env)->GetDirectBufferAddress(env, buffer);
    jlong cap = (*env)->GetDirectBufferCapacity(env, buffer);
    if (!addr || cap <= 0) return -2;
    size_t frameBytes = (size_t)4 * (size_t)h->flac->channels;
    size_t maxFrames = (size_t)cap / frameBytes;
    if ((size_t)frames > maxFrames) frames = (jint)maxFrames;
    if (frames <= 0) return 0;
    if (h->flac->bs.cyCorrupt) return -3;
    h->flac->bs.cyReading = DRFLAC_TRUE;
    drflac_uint64 n = drflac_read_pcm_frames_s32(h->flac, (drflac_uint64)frames, (drflac_int32*)addr);
    h->flac->bs.cyReading = DRFLAC_FALSE;
    if (h->flac->bs.cyCorrupt) return -3;
    return (jint)n;
}

JNIEXPORT void JNICALL
Java_dev_localaudio_player_audio_FlacDirectNative_nativeClose(JNIEnv* env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    FlacHandle* h = (FlacHandle*)(intptr_t)handle;
    if (!h) return;
    if (h->flac) drflac_close(h->flac);
    if (h->reader.fd >= 0) close(h->reader.fd);
    free(h);
}
