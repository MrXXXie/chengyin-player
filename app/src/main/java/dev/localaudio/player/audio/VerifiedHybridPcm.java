package dev.localaudio.player.audio;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;

/** Private immutable snapshot: the first public read is possible only after full verification.
 * A WavPack original-audio checksum detects accidental mismatches; it is not authentication. */
final class VerifiedHybridPcm implements Closeable {
    interface Decoder { int read(ByteBuffer target, int frames); }

    private static final int BLOCK_FRAMES = 4096;
    private static final long SPACE_RESERVE = 64L << 20;
    private static final long SPACE_RECHECK = 8L << 20;
    private final RandomAccessFile file;
    private final int stride;
    private final long frames;

    private VerifiedHybridPcm(RandomAccessFile file, int stride, long frames) {
        this.file = file;
        this.stride = stride;
        this.frames = frames;
    }

    static VerifiedHybridPcm create(File cache, long frames, int channels, int bits, byte[] sourceMd5,
                                    Decoder decoder, BooleanSupplier cancelled) throws IOException {
        if (sourceMd5 == null || sourceMd5.length != 16)
            throw new IOException("缺少支持的原始 PCM 校验值，已拒绝未经核验的校正文件");
        if ((channels != 1 && channels != 2) || (bits != 16 && bits != 24 && bits != 32) || frames <= 0)
            throw new IOException("不支持的校验布局");
        final int stride = channels * 4, sampleBytes = bits / 8;
        if (frames > Long.MAX_VALUE / stride) throw new IOException("无效的 PCM 帧数");
        checkCancelled(cancelled);
        checkSpace(cache, frames * stride);
        final MessageDigest digest;
        try { digest = MessageDigest.getInstance("MD5"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("格式校验不可用", e); }

        // Linux/Android open-unlink: only this descriptor can replay PCM; normal close, cancellation
        // and process death release it. Do not play a second decode from mutable provider documents.
        File path = File.createTempFile("cywv-check-", ".tmp", cache);
        RandomAccessFile storage = null;
        boolean unlinked = false;
        try {
            storage = new RandomAccessFile(path, "rw");
            unlinked = path.delete();
            if (!unlinked) throw new IOException("无法建立私有临时缓存");
            FileChannel channel = storage.getChannel();
            ByteBuffer block = ByteBuffer.allocateDirect(BLOCK_FRAMES * stride);
            byte[] packed = new byte[block.capacity()];
            long nextCheck = SPACE_RECHECK;
            for (long done = 0; done < frames;) {
                checkCancelled(cancelled);
                if (done * stride >= nextCheck) {
                    checkSpace(cache, (frames - done) * stride);
                    nextCheck = done * stride + SPACE_RECHECK;
                }
                int request = (int) Math.min(BLOCK_FRAMES, frames - done);
                block.clear();
                int n = decoder.read(block, request);
                if (n <= 0 || n > request) throw new IOException("校正不全或帧数异常");
                // JNI returns left-aligned S32LE. Hash only the original sample bytes. Perform
                // a single bulk read instead of a direct-buffer method call for every input byte.
                int size = n * stride;
                block.position(0).limit(size);
                if (bits == 32) {
                    digest.update(block);
                } else {
                    block.get(packed, 0, size);
                    int j = 0;
                    for (int i = 4 - sampleBytes; i < size; i += 4) {
                        for (int k = 0; k < sampleBytes; k++) packed[j++] = packed[i + k];
                    }
                    digest.update(packed, 0, j);
                }
                block.position(0);
                while (block.hasRemaining()) {
                    if (channel.write(block) <= 0) throw new IOException("私有缓存写入中断");
                }
                done += n;
            }
            block.clear();
            if (decoder.read(block, 1) != 0 || !MessageDigest.isEqual(digest.digest(), sourceMd5))
                throw new IOException("整曲 PCM 校验失败，未输出任何帧");
            checkCancelled(cancelled);
            if (channel.size() != frames * stride) throw new EOFException("私有缓存不完整");
            channel.position(0);
            VerifiedHybridPcm result = new VerifiedHybridPcm(storage, stride, frames);
            storage = null; // Ownership transfers to the returned source only here.
            return result;
        } finally {
            try { if (storage != null) storage.close(); }
            finally { if (!unlinked) path.delete(); }
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws InterruptedIOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("已取消校验");
    }

    private static void checkSpace(File dir, long bytes) throws IOException {
        long available = dir.getUsableSpace();
        if (available < SPACE_RESERVE || bytes > available - SPACE_RESERVE)
            throw new IOException("没有足够私有缓存空间完成无损核验");
    }

    synchronized boolean seek(long frame) throws IOException {
        if (frame < 0 || frame > frames) return false;
        file.seek(frame * stride);
        return true;
    }

    synchronized int read(ByteBuffer target, int maxBytes) throws IOException {
        long remaining = frames * stride - file.getFilePointer();
        if (remaining == 0) return -1;
        int n = (int) Math.min(remaining, Math.min(target.remaining(), maxBytes));
        n -= n % stride;
        if (n <= 0) return 0;
        int oldLimit = target.limit();
        target.limit(target.position() + n);
        try {
            while (target.hasRemaining())
                if (file.getChannel().read(target) <= 0) throw new EOFException("已核验缓存被截断");
        } finally { target.limit(oldLimit); }
        return n;
    }

    @Override public synchronized void close() throws IOException { file.close(); }
}
