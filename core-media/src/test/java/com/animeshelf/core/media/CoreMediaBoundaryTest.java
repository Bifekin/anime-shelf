package com.animeshelf.core.media;

import com.animeshelf.app.VisualAlignment;
import com.animeshelf.app.VisualFingerprint;
import org.junit.Test;
import static org.junit.Assert.*;

/** Verifies :core-media compiles and runs with only :core-storage dependency. */
public class CoreMediaBoundaryTest {
    @Test
    public void visualFingerprintAndAlignmentOperateWithoutAppModule() {
        int[] rgb = new int[64 * 64];
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                rgb[y * 64 + x] = 0xFF000000 | ((x * 4) << 16) | ((y * 4) << 8) | ((x + y) * 2);
            }
        }
        VisualFingerprint.Frame frame = new VisualFingerprint.Frame(64, 64, rgb);
        VisualFingerprint fp = new VisualFingerprint(frame);
        byte[] summary = fp.summary();
        assertNotNull(summary);
        assertTrue(summary.length >= 144);
        VisualFingerprint.Similarity sim = fp.new Lookup().compare(summary);
        assertTrue(sim.identical());
        assertTrue(VisualAlignment.copyEvidence(sim, null, 0.90f));
    }
}
