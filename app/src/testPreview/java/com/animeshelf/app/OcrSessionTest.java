package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.Looper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class OcrSessionTest implements OcrSession.Source, OcrSession.Reader, OcrSession.Listener {
    private final CountDownLatch reading = new CountDownLatch(1), finish = new CountDownLatch(1);
    private final CountDownLatch closed = new CountDownLatch(1);
    private final AtomicInteger checks = new AtomicInteger();
    private final List<Boolean> languages = new ArrayList<>();
    private volatile boolean denied;
    private volatile Bitmap input;
    private volatile RectF region;
    private OcrSession session;
    private int results, failures, copies;
    private String text;

    @Override public void verify() throws IOException {
        checks.incrementAndGet();
        if (denied) throw new IOException("权限已变化");
    }
    @Override public OcrDecoder.Frame prepare(RectF area, int edge) {
        region = area;
        input = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888);
        return new OcrDecoder.Frame(input, 40, 40, area, "test");
    }
    @Override public List<OcrSession.Line> read(Bitmap bitmap, boolean japanese) {
        languages.add(japanese);
        reading.countDown();
        try { assertTrue(finish.await(8, TimeUnit.SECONDS)); }
        catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
        return List.of(new OcrSession.Line(0, "@Mio_01", null),
                new OcrSession.Line(0, "0012", null), new OcrSession.Line(1, "雨が", null));
    }
    @Override public void close() { closed.countDown(); }
    @Override public void display(OcrDecoder.Frame frame, List<OcrSession.Line> lines) {
        results++;
        text = OcrSession.original(lines);
        frame.recycle();
    }
    @Override public void failed(String reason) { failures++; }
    @Override public void copyVerified() { copies++; }
    @After public void clean() throws Exception {
        finish.countDown();
        if (session == null) return;
        session.close();
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        shadowOf(Looper.getMainLooper()).idle();
    }
    private void start() throws Exception {
        session = new OcrSession(this, this, this);
        session.submit(null, false, false);
        assertTrue(reading.await(5, TimeUnit.SECONDS));
    }
    private void waitFor(int expected) throws Exception {
        for (int i=0; i<500; i++) {
            shadowOf(Looper.getMainLooper()).idle();
            if (results + failures + copies == expected) return;
            Thread.sleep(10);
        }
        fail("no response");
    }
    @Test public void cancelReturnsBeforeNativeReadAndDropsLateOutput() throws Exception {
        start();
        session.close();
        assertFalse(input.isRecycled());
        assertEquals(1, closed.getCount());
        clean();
        assertTrue(input.isRecycled());
        assertEquals(0, results + copies + failures);
    }
    @Test public void onlyOneLatestRequestSurvivesAndFreezesSelection() throws Exception {
        start();
        Bitmap first = input;
        RectF box = new RectF(.1f,.1f,.4f,.4f);
        for (int i=0; i<50; i++) session.submit(null, false, false);
        session.submit(box, true, false);
        box.setEmpty();
        finish.countDown();
        waitFor(1);
        assertEquals(List.of(false,true), languages);
        assertTrue(first.isRecycled());
        assertEquals(.1f, region.left, .00001f);
        assertEquals("@Mio_01\n0012\n\n雨が", text);
        assertEquals(3, checks.get());
    }
    @Test public void revokedBetweenSubmitAndResultNeverDisplays() throws Exception {
        start();
        denied = true;
        finish.countDown();
        waitFor(1);
        assertEquals(1, failures);
        assertNull(text);
    }
    @Test public void previewNeverRunsReaderAndCopyIsRevalidated() throws Exception {
        session = new OcrSession(this, this, this);
        session.submit(null, false, true);
        waitFor(1);
        assertTrue(languages.isEmpty());
        assertEquals("", text);
        assertEquals(2, checks.get());
        session.verifyCopy();
        waitFor(2);
        denied = true;
        session.verifyCopy();
        waitFor(3);
        assertEquals(1, failures);
        assertEquals(1, copies);
    }
}
