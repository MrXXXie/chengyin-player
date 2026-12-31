package dev.localaudio.player.audio;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Uses only synthetic PCM. Snapshot storage relies on the Linux/Android open-unlink semantics. */
public class VerifiedHybridPcmTest {
    @Rule public final TemporaryFolder tmp = new TemporaryFolder();

    private void denied(File dir, long frames, int bits, byte[] expected,
                        VerifiedHybridPcm.Decoder decoder, boolean cancelled) throws Exception {
        try (VerifiedHybridPcm source = VerifiedHybridPcm.create(dir, frames, 2, bits, expected, decoder, () -> cancelled)) {
            fail("Verification returned a public source");
        } catch (IOException expectedRefusal) { /* no source or first frame available */ }
        assertArrayEquals(new String[0], dir.list());
    }

    @Test public void guardBeforeDecoding() throws Exception {
        File dir = tmp.newFolder("preconditions");
        byte[] valid = new byte[16];
        VerifiedHybridPcm.Decoder unused = (b, n) -> { throw new AssertionError("called decoder before validating input"); };
        denied(dir, Long.MAX_VALUE, 32, valid, unused, false);
        denied(dir, dir.getUsableSpace() / 8 + 1, 32, valid, unused, false);
        denied(dir, 4, 20, valid, unused, false);
        denied(dir, 4, 32, new byte[4], unused, false);
        denied(dir, 4, 32, valid, unused, true);
    }

    @Test public void incompleteOrMutatedInputNeverReturnsASource() throws Exception {
        Assume.assumeTrue(File.separatorChar == '/');
        File dir = tmp.newFolder("bad-reads");
        byte[] expected = MessageDigest.getInstance("MD5").digest(new byte[32]);
        for (int result : new int[]{-1, 0, 5}) denied(dir, 4, 32, expected, (b, n) -> result, false);
        denied(dir, 4, 32, expected, (b, n) -> n, false); // unexpected extra frame at end
        AtomicInteger at = new AtomicInteger();
        denied(dir, 4, 32, expected, (b, n) -> {
            if (at.get() == 4) return 0;
            b.putLong(0, at.incrementAndGet() == 3 ? 1L : 0L);
            return 1; // first two frames are fine, later source diverges from original
        }, false);
    }

    @Test public void positionedReadCannotExposeOrOverwriteBytesOutsideItsWindow() throws Exception {
        Assume.assumeTrue(File.separatorChar == '/');
        File dir = tmp.newFolder("bounded-view"); byte[] raw = new byte[16];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte)(i+1);
        byte[] expected = MessageDigest.getInstance("MD5").digest(raw); AtomicInteger calls = new AtomicInteger();
        try (VerifiedHybridPcm source = VerifiedHybridPcm.create(dir, 2, 2, 32, expected, (b,n) -> {
            if (calls.getAndIncrement() != 0) return 0; b.put(raw); return 2;
        }, () -> false)) {
            ByteBuffer out = ByteBuffer.allocate(20); out.position(1).limit(18);
            assertEquals(0, source.read(out, 7)); assertEquals(1, out.position());
            assertEquals(16, source.read(out, 17)); assertEquals(17, out.position()); assertEquals(18, out.limit());
            assertEquals(0, out.get(0)); assertEquals(0, out.get(17));
            for (int i=0; i<16; i++) assertEquals(raw[i],out.get(i+1));
            assertEquals(-1,source.read(out,8)); assertTrue(source.seek(1)); assertFalse(source.seek(-1));
            assertArrayEquals(new String[0], dir.list());
        }
        assertArrayEquals(new String[0], dir.list());
    }
}
