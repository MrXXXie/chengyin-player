// Local descriptors only. No URLs, automatic external references, resampling or sample mixing.
#include <jni.h>
#include <errno.h>
#include <stdio.h>
#include <stdint.h>
#include <libavutil/common.h>
#include <unistd.h>
#include <fcntl.h>
#include <string.h>
#include <stdlib.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mem.h>
#include <libavutil/samplefmt.h>

#define JNI(name) Java_dev_localaudio_player_audio_LosslessNative_##name
typedef struct {
    int fd, stream, rate, channels, bits, pos, eof;
    int64_t offset, size, cursor, expected, emitted;
    AVIOContext *io;
    AVFormatContext *fmt;
    AVCodecContext *codec;
    AVFrame *frame;
    AVPacket *packet;
} Input;

static void destroy(Input *s) {
    if (!s) return;
    av_packet_free(&s->packet);
    av_frame_free(&s->frame);
    avcodec_free_context(&s->codec);
    avformat_close_input(&s->fmt);
    if (s->io) av_freep(&s->io->buffer);
    avio_context_free(&s->io);
    if (s->fd >= 0) close(s->fd);
    free(s);
}
static Input *allocate(void) {
    Input *s = calloc(1,sizeof(*s));
    if (!s) return NULL;
    s->fd = -1;
    s->frame = av_frame_alloc();
    s->packet = av_packet_alloc();
    if (!s->frame || !s->packet) { destroy(s); return NULL; }
    return s;
}
static int read_at(void *owner, uint8_t *dst, int n) {
    Input *s = owner;
    if (s->cursor == s->size) return AVERROR_EOF;
    if (n > s->size - s->cursor) n = (int)(s->size - s->cursor);
    ssize_t got;
    do { got = pread(s->fd, dst, n, s->offset + s->cursor); } while (got < 0 && errno == EINTR);
    if (got <= 0) return AVERROR(EIO);
    s->cursor += got;
    return (int)got;
}
static int64_t seek_at(void *owner, int64_t off, int whence) {
    Input *s = owner;
    whence &= ~AVSEEK_FORCE;
    if (whence == AVSEEK_SIZE) return s->size;
    int64_t base = whence == SEEK_SET ? 0 : whence == SEEK_CUR ? s->cursor : whence == SEEK_END ? s->size : -1;
    if (base < 0 || off < -base || off > s->size - base) return AVERROR(EINVAL);
    return s->cursor = base + off;
}
static int no_external(AVFormatContext *f, AVIOContext **p, const char *url, int flags, AVDictionary **opts) {
    return AVERROR(EPERM);
}
static int next_frame(Input *s) {
    av_frame_unref(s->frame);
    s->pos = 0;
    for (;;) {
        int r = avcodec_receive_frame(s->codec,s->frame);
        if (!r) {
            AVFrame *f = s->frame;
            int fmt = av_get_packed_sample_fmt(f->format);
            int bits = s->codec->bits_per_raw_sample;
            int ch = f->ch_layout.nb_channels;
            if (f->nb_samples <= 0 || (f->flags & AV_FRAME_FLAG_CORRUPT) || f->decode_error_flags ||
                ch < 1 || ch > 2 || f->sample_rate < 1 || f->sample_rate > 1536000 ||
                (bits != 16 && bits != 24 && bits != 32) ||
                (fmt != AV_SAMPLE_FMT_S32 && !(bits == 16 && fmt == AV_SAMPLE_FMT_S16))) return -2;
            if (s->bits && (s->rate != f->sample_rate || s->channels != ch || s->bits != bits)) return -3;
            if (s->expected && f->nb_samples > s->expected - s->emitted) return -8;
            if (!f->extended_data || !f->extended_data[0] ||
                (av_sample_fmt_is_planar(f->format) && ch == 2 && !f->extended_data[1])) return -4;
            s->bits = bits; s->channels = ch; s->rate = f->sample_rate;
            return 1;
        }
        if (r == AVERROR_EOF) return 0;
        if (r != AVERROR(EAGAIN) || s->eof) return -4;
        do {
            av_packet_unref(s->packet);
            r = av_read_frame(s->fmt,s->packet);
        } while (r >= 0 && s->packet->stream_index != s->stream);
        if (r == AVERROR_EOF) {
            if (s->io->error < 0 && s->io->error != AVERROR_EOF) return -5;
            s->eof = 1;
        } else if (r < 0 || (s->packet->flags & AV_PKT_FLAG_CORRUPT)) return -5;
        r = avcodec_send_packet(s->codec,s->eof ? NULL : s->packet);
        av_packet_unref(s->packet);
        if (r < 0) return -7;
    }
}

JNIEXPORT jlong JNICALL JNI(openPcm)(JNIEnv *e, jobject obj, jint fd, jlong base, jlong size, jint kind, jintArray info) {
    if (kind != 1 && kind != 2) return -1;
    if (base < 0 || size <= 0 || base > INT64_MAX-size || !info || (*e)->GetArrayLength(e,info)<3) return -1;
    Input *s = allocate();
    if (!s) return -1;
    int status = -1;
    s->offset = base; s->size = size;
    s->fd = fcntl(fd,F_DUPFD_CLOEXEC,0);
    s->fmt = avformat_alloc_context();
    if (!s->fmt || s->fd < 0) goto fail;
    uint8_t *buf = av_malloc(65536);
    if (!buf) goto fail;
    s->io = avio_alloc_context(buf,65536,0,s,read_at,NULL,seek_at);
    if (!s->io) { av_free(buf); goto fail; }
    s->fmt->pb = s->io;
    s->fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    s->fmt->io_open = no_external;
    s->fmt->max_streams = 64;
    const AVInputFormat *demux = av_find_input_format(kind == 1 ? "mov" : "ape");
    if (!demux || avformat_open_input(&s->fmt,NULL,demux,NULL) < 0) goto fail;
    s->stream = -1;
    for (unsigned i=0; i<s->fmt->nb_streams; ++i) {
        if (s->fmt->streams[i]->codecpar->codec_type != AVMEDIA_TYPE_AUDIO) continue;
        s->stream = (int)i;
        break;
    }
    if (s->stream < 0) goto fail;
    AVStream *st = s->fmt->streams[s->stream];
    enum AVCodecID id = st->codecpar->codec_id;
    // Only positively identified AAC may return to the platform decoder.
    if (kind == 1 && id == AV_CODEC_ID_AAC) { status = 0; goto fail; }
    if (id != (kind == 1 ? AV_CODEC_ID_ALAC : AV_CODEC_ID_APE)) goto fail;
    const AVCodec *dec = avcodec_find_decoder(id);
    if (!dec || !(s->codec = avcodec_alloc_context3(dec)) ||
        avcodec_parameters_to_context(s->codec,st->codecpar)<0) goto fail;
    s->codec->pkt_timebase = st->time_base;
    s->codec->err_recognition = AV_EF_CRCCHECK | AV_EF_EXPLODE;
    s->codec->thread_count = 1;
    if (avcodec_open2(s->codec,dec,NULL)<0) goto fail;
    status = next_frame(s);
    if (status != 1) { if (!status) status = -1; goto fail; }
    if (st->duration > 0 && st->time_base.num == 1 && st->time_base.den == s->rate)
        s->expected = st->duration;
    if (s->expected && s->frame->nb_samples > s->expected) { status = -8; goto fail; }
    jint props[] = {s->rate,s->channels,s->bits};
    (*e)->SetIntArrayRegion(e,info,0,3,props);
    return (jlong)(intptr_t)s;
fail:
    destroy(s);
    return status;
}

// Output little-endian left-aligned integer samples, the same contract as dr_flac.
JNIEXPORT jint JNICALL JNI(readPcm)(JNIEnv *e, jobject obj, jlong h, jobject out, jint frames) {
    Input *s = (Input *)(intptr_t)h;
    if (!s || !out || frames < 1 || (*e)->GetDirectBufferCapacity(e,out) < (int64_t)frames*s->channels*4) return -1;
    uint8_t *dst = (*e)->GetDirectBufferAddress(e,out);
    if (!dst) return -1;
    AVFrame *f = s->frame;
    if (s->pos >= f->nb_samples) {
        int r = next_frame(s);
        if (!r && s->expected && s->emitted != s->expected) return -8;
        if (r <= 0) return r;
    }
    int n = FFMIN(frames,f->nb_samples-s->pos);
    int planar = av_sample_fmt_is_planar(f->format);
    int bytes = av_get_bytes_per_sample(f->format);
    for (int i=0;i<n;i++) for (int c=0;c<s->channels;c++) {
        int64_t index = planar ? s->pos+i : (int64_t)(s->pos+i)*s->channels+c;
        const uint8_t *p = f->extended_data[planar ? c : 0] + index*bytes;
        uint32_t x = bytes == 2 ? (uint32_t)AV_RL16(p)<<16 : AV_RL32(p);
        if (s->bits < 32 && (x << s->bits)) return -9;
        AV_WL32(dst,x);
        dst += 4;
    }
    s->pos += n; s->emitted += n;
    return n;
}

// New segment opens a fresh decoder. Skip complete decoded frames without rounding to packet timestamps.
JNIEXPORT jlong JNICALL JNI(skipPcm)(JNIEnv *e, jobject obj, jlong h, jlong count) {
    Input *s = (Input *)(intptr_t)h;
    if (!s || count < 0) return -1;
    if (s->expected && count > s->expected - s->emitted) return -8;
    if (s->pos >= s->frame->nb_samples) {
        int rc = next_frame(s);
        if (rc != 1) return rc < 0 ? rc : -8;
    }
    int n = (int)FFMIN(count,s->frame->nb_samples-s->pos);
    s->pos += n; s->emitted += n;
    return n;
}

JNIEXPORT void JNICALL JNI(release)(JNIEnv *e, jobject obj, jlong h) {
    destroy((Input *)(intptr_t)h);
}

JNIEXPORT jlong JNICALL JNI(openDst)(JNIEnv *e, jobject obj) {
    Input *s = allocate();
    if (!s) return 0;
    const AVCodec *dec = avcodec_find_decoder(AV_CODEC_ID_DST);
    if (!dec || !(s->codec = avcodec_alloc_context3(dec))) goto fail;
    s->codec->sample_rate = 352800;
    s->codec->request_sample_fmt = AV_SAMPLE_FMT_DSD;
    s->codec->err_recognition = AV_EF_EXPLODE;
    av_channel_layout_default(&s->codec->ch_layout,2);
    if (avcodec_open2(s->codec,dec,NULL)<0 || s->codec->sample_fmt != AV_SAMPLE_FMT_DSD) goto fail;
    return (jlong)(intptr_t)s;
fail:
    destroy(s);
    return 0;
}
JNIEXPORT jboolean JNICALL JNI(decodeDst)(JNIEnv *e, jobject obj, jlong h, jbyteArray data, jint len, jbyteArray out) {
    Input *s = (Input *)(intptr_t)h;
    if (!s || !data || !out || len < 2 || len > 65536 ||
        len > (*e)->GetArrayLength(e,data) || (*e)->GetArrayLength(e,out)!=9408) return JNI_FALSE;
    av_packet_unref(s->packet);
    if (av_new_packet(s->packet,len)<0) return JNI_FALSE;
    (*e)->GetByteArrayRegion(e,data,0,len,(jbyte *)s->packet->data);
    if ((*e)->ExceptionCheck(e) || (!(s->packet->data[0]&128) && len != 9409)) return JNI_FALSE;
    avcodec_flush_buffers(s->codec);
    AVFrame *f = s->frame;
    av_frame_unref(f);
    if (avcodec_send_packet(s->codec,s->packet)<0 || avcodec_receive_frame(s->codec,f)<0 ||
        f->format != AV_SAMPLE_FMT_DSD || f->nb_samples != 4704 || f->ch_layout.nb_channels != 2 ||
        f->decode_error_flags || f->flags & AV_FRAME_FLAG_CORRUPT || !f->data[0] || f->linesize[0]<9408) return JNI_FALSE;
    (*e)->SetByteArrayRegion(e,out,0,9408,(const jbyte *)f->data[0]);
    return !(*e)->ExceptionCheck(e);
}
