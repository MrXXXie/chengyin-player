package dev.localaudio.player;

import java.util.Collections;
import dev.usbdac.*;

/** Synthetic receipt for the in-memory sink only; never passed to the USB SDK. */
final class ProbeFormat {
    static StreamFormat create(StreamEncoding enc, int rate, int bits, int slot, Integer dsd) {
        return new StreamFormat(0L, enc, dsd, rate, 2, bits, slot, slot * 2,
                dsd == null ? rate : dsd / 8, 1, 1, 1, SyncType.SYNCHRONOUS, false,
                LinkSpeed.HIGH, 125, false, Pacing.Unknown.INSTANCE, null, Collections.emptyList());
    }
}
