package com.animeshelf.app;

import android.content.Intent;
import android.os.Looper;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class OcrTaskGateTest {
    @Test public void requestedServiceAndForegroundBatchCannotRaceOrReleaseAnotherTask() {
        var service = new Intent();
        String first = ModelGate.reserve(service);
        assertNotNull(first);
        try {
            assertFalse(ModelGate.acquire("ocr"));
            assertNull(ModelGate.reserve(new Intent()));
            assertEquals(first, ModelGate.claim(service));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
            assertTrue(ModelGate.busy());
            assertNull(ModelGate.claim(service));
        } finally { ModelGate.release(first); }
        assertTrue(ModelGate.acquire("ocr"));
        try {
            ModelGate.release(first);
            assertNull(ModelGate.claim(new Intent()));
            assertNull(ModelGate.reserve(new Intent()));
        } finally { ModelGate.release("ocr"); }
        assertFalse(ModelGate.busy());
    }

    @Test public void expiredStartCannotPreemptNewerTask() {
        var delayed = new Intent();
        String token = ModelGate.reserve(delayed);
        try {
            assertNotNull(token);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
            assertTrue(ModelGate.acquire("ocr"));
            assertNull(ModelGate.claim(delayed));
            ModelGate.release(token);
            assertTrue(ModelGate.busy());
        } finally {
            ModelGate.release(token);
            ModelGate.release("ocr");
        }
    }

    @Test public void liveTextRemainsInMemoryOnly() {
        var spec = new SearchSpec();
        spec.term = "private-card-12345";
        spec.fields.add(GlobalSearch.Category.IMAGE_TEXT);
        var request = spec.query();
        String transport = OcrEntry.privateQuery(request);
        assertFalse(transport.contains(spec.term));
        var viewer = LibraryQuery.parse(transport);
        assertSame(request,OcrMatches.resolve(viewer.rule));
        assertThrows(IllegalStateException.class, () -> OcrMatches.resolve("private:expired"));
    }
}
