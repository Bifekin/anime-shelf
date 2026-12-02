package com.animeshelf.core.storage;

import com.animeshelf.app.FolderUtils;
import com.animeshelf.app.Models;
import com.animeshelf.app.VectorSimd;
import com.animeshelf.app.XmpCodec;
import org.junit.Test;
import static org.junit.Assert.*;

/** Verifies :core-storage compiles and executes in pure JVM isolation without :app or UI classes. */
public class CoreStorageBoundaryTest {
    @Test
    public void folderUtilsAndVectorSimdOperateIndependently() {
        assertEquals("Pictures/Anime", FolderUtils.normalize("/Pictures\\Anime/"));
        assertEquals("Anime", FolderUtils.name("Pictures/Anime"));
        assertEquals(384, VectorSimd.DINO_DIMS);
        assertEquals(512, VectorSimd.SSCD_DIMS);
        byte[] a = new byte[64];
        byte[] b = new byte[64];
        for (int i = 0; i < 64; i++) {
            a[i] = (byte) (i - 32);
            b[i] = (byte) (i - 32);
        }
        assertEquals(1.0f, VectorSimd.cosine(a, 0, b, 0, 64), 0.001f);

        Models.MediaItem item = new Models.MediaItem();
        item.name = "sample.png";
        assertEquals("SAVED", item.metadataSaveState);
        assertNotNull(XmpCodec.DC);
    }
}
