// Bounded Android descriptor views. A correction file is never treated as audio.
#include <jni.h>
#include <wavpack.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>

#define JNI(name) Java_dev_localaudio_player_audio_WavPackNative_##name
typedef struct {
    int fd, failed, push;
    int64_t base, size, pos;
} View;

static int32_t read_bytes(void *id, void *buf, int32_t len) {
    View *v = id;
    if (v->failed || len <= 0) return 0;
    if (len > v->size - v->pos) len = (int32_t)(v->size - v->pos);
    int done = 0;
    if (len && v->push >= 0) {
        *(uint8_t *)buf = v->push;
        v->push = -1;
        ++v->pos; ++done;
    }
    while (done < len) {
        ssize_t n = pread(v->fd,(uint8_t *)buf + done,len - done,v->base + v->pos);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) { v->failed = 1; break; }
        v->pos += n;
        done += (int)n;
    }
    return done;
}
static int64_t tell(void *id) { return ((View *)id)->pos; }
static int64_t length(void *id) { return ((View *)id)->size; }
static int absolute(void *id, int64_t at) {
    View *v = id;
    if (at < 0 || at > v->size) return -1;
    v->push = -1; v->pos = at;
    return 0;
}
static int relative(void *id, int64_t off, int whence) {
    int64_t start = whence == SEEK_SET ? 0 : whence == SEEK_CUR ? tell(id) :
        whence == SEEK_END ? length(id) : -1;
    if (start < 0 || off < -start || off > length(id)-start) return -1;
    return absolute(id,start + off);
}
static int push(void *id, int byte) {
    View *v = id;
    if (v->pos <= 0 || v->push >= 0 || byte < 0 || byte > 255) return EOF;
    v->push = byte;
    --v->pos;
    return byte;
}
static int seekable(void *id) { return 1; }
static WavpackStreamReader64 reader = {
    .read_bytes=read_bytes, .get_pos=tell, .set_pos_abs=absolute, .set_pos_rel=relative,
    .push_back_byte=push, .get_length=length, .can_seek=seekable
};

typedef struct {
    WavpackContext *codec;
    View main, correction;
    int channels, bits, hybrid, rate, bad;
    int64_t total, delivered;
    uint32_t capacity, used, count;
    int32_t *stage;
} Decoder;

static void release(Decoder *d) {
    if (!d) return;
    if (d->codec) WavpackCloseFile(d->codec);
    if (d->main.fd >= 0) close(d->main.fd);
    if (d->correction.fd >= 0) close(d->correction.fd);
    free(d->stage);
    free(d);
}
static int attach(View *v, int fd, int64_t base, int64_t size) {
    if (base < 0 || size < 32 || base > INT64_MAX-size) return 0;
    v->fd = fcntl(fd,F_DUPFD_CLOEXEC,0);
    v->base = base; v->size = size; v->push = -1;
    return v->fd >= 0;
}
static int exact(Decoder *d) {
    int mode = WavpackGetMode(d->codec);
    return !d->main.failed && !d->correction.failed && !WavpackGetNumErrors(d->codec) &&
        !WavpackLossyBlocks(d->codec) && (mode & MODE_LOSSLESS) && !(mode & MODE_FLOAT) &&
        !(WavpackGetQualifyMode(d->codec) & QMODE_DSD_AUDIO) &&
        !!(mode & MODE_HYBRID) == d->hybrid && (!d->hybrid || (mode & MODE_WVC)) &&
        d->rate == WavpackGetSampleRate(d->codec) && d->channels == WavpackGetNumChannels(d->codec) &&
        d->bits == WavpackGetBitsPerSample(d->codec) &&
        d->total == WavpackGetNumSamples64(d->codec);
}
JNIEXPORT jlong JNICALL JNI(open)(JNIEnv *env, jobject self, jint fd, jlong base, jlong size,
                                  jint cfd, jlong cbase, jlong csize, jlongArray info) {
    Decoder *d = calloc(1,sizeof(*d));
    if (!d) return -1;
    d->main.fd = d->correction.fd = -1;
    int status = -1;
    if (!info || (*env)->GetArrayLength(env,info) < 5 || !attach(&d->main,fd,base,size)) goto fail;
    if (cfd >= 0 && !attach(&d->correction,cfd,cbase,csize)) goto fail;
    char error[128] = {0};
    d->codec = WavpackOpenFileInputEx64(&reader,&d->main,cfd >= 0 ? &d->correction : NULL,
                                        error,cfd >= 0 ? OPEN_WVC : 0,0);
    if (!d->codec) goto fail;
    d->hybrid = !!(WavpackGetMode(d->codec) & MODE_HYBRID);
    if (d->hybrid && cfd < 0) { status = -2; goto fail; }
    d->bits = WavpackGetBitsPerSample(d->codec);
    d->channels = WavpackGetNumChannels(d->codec);
    d->rate = WavpackGetSampleRate(d->codec);
    d->total = WavpackGetNumSamples64(d->codec);
    status = -3;
    if (d->hybrid != (cfd >= 0) || d->channels < 1 || d->channels > 2 ||
        (d->bits != 16 && d->bits != 24 && d->bits != 32) ||
        d->total <= 0 || d->rate <= 0 || d->rate > 1536000 || !exact(d)) goto fail;
    jlong props[] = { d->rate,d->channels,d->bits,d->total,d->hybrid };
    (*env)->SetLongArrayRegion(env,info,0,5,props);
    return (jlong)(intptr_t)d;
fail:
    release(d);
    return status;
}

// Do not expose any samples until the whole block, including correction data,
// has passed libwavpack's CRC and lossless-status checks.
static int stage(Decoder *d) {
    int32_t first[2];
    if (WavpackGetSampleIndex64(d->codec) != d->delivered ||
        WavpackUnpackSamples(d->codec,first,1) != 1) return 0;
    uint32_t n = WavpackGetNumSamplesInFrame(d->codec);
    if (!n || n > 1048576 || n > d->total - d->delivered) return 0;
    if (n > d->capacity) {
        int32_t *p = realloc(d->stage,(size_t)n * d->channels * sizeof(int32_t));
        if (!p) return 0;
        d->stage = p; d->capacity = n;
    }
    memcpy(d->stage,first,d->channels * sizeof(int32_t));
    if (n > 1 && WavpackUnpackSamples(d->codec,d->stage+d->channels,n-1) != n-1) return 0;
    if (!exact(d) || WavpackGetSampleIndex64(d->codec) != d->delivered+n) return 0;
    d->used = 0; d->count = n;
    return 1;
}
JNIEXPORT jint JNICALL JNI(read)(JNIEnv *env, jobject self, jlong handle, jobject out, jint frames) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    if (!d || d->bad || frames <= 0) return -1;
    if (d->delivered == d->total) return 0;
    if (d->used == d->count && !stage(d)) { d->bad=1; return -1; }
    int n = d->count-d->used;
    if (n > frames) n = frames;
    if (out) {
        if ((*env)->GetDirectBufferCapacity(env,out) < (int64_t)n*d->channels*4) return -1;
        uint32_t *dst = (*env)->GetDirectBufferAddress(env,out);
        if (!dst) return -1;
        const int32_t *src = d->stage + d->used*d->channels;
        for (int i=0;i<n*d->channels;i++) dst[i] = (uint32_t)src[i] << (32-d->bits);
    }
    d->used += n;
    d->delivered += n;
    return n;
}
JNIEXPORT void JNICALL JNI(close)(JNIEnv *env, jobject self, jlong h) {
    release((Decoder *)(intptr_t)h);
}

// Read the optional original-audio checksum from the PRIMARY bounded descriptor only.
// A second view starts at its own position; pread does not disturb the playback reader.
JNIEXPORT jbyteArray JNICALL JNI(sourceDigest)(JNIEnv *env, jobject self, jlong handle) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    if (!d || !d->hybrid) return NULL;
    View v = { .fd = -1 };
    if (!attach(&v, d->main.fd, d->main.base, d->main.size)) return NULL;
    char err[128] = {0};
    unsigned char md5[16];
    WavpackContext *wv = WavpackOpenFileInputEx64(&reader, &v, NULL, err, 0, 0);
    // The reference is the original signed little-endian integer PCM byte layout,
    // not the left-aligned 32-bit transport slots and never a companion's metadata.
    int ok = wv && (WavpackGetMode(wv) & MODE_HYBRID) && !(WavpackGetMode(wv) & MODE_FLOAT) &&
        !(WavpackGetQualifyMode(wv) & 0xff) &&
        WavpackGetBitsPerSample(wv) == d->bits && WavpackGetBytesPerSample(wv) == d->bits / 8 &&
        WavpackGetNumChannels(wv) == d->channels && WavpackGetSampleRate(wv) == d->rate &&
        WavpackGetNumSamples64(wv) == d->total &&
        WavpackGetMD5Sum(wv, md5) && !WavpackGetNumErrors(wv) && !v.failed;
    if (wv) WavpackCloseFile(wv);
    close(v.fd);
    if (!ok) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, sizeof md5);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, sizeof md5, (const jbyte *)md5);
    return result;
}
