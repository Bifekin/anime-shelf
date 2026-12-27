package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowMediaMetadataRetriever;
import org.robolectric.shadows.util.DataSource;

import static android.media.MediaMetadataRetriever.OPTION_CLOSEST;
import static android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class VideoPosterTest {
    private static Bitmap sample(int colour) {
        Bitmap bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(colour);
        return bitmap;
    }

    private interface Decode {
        Bitmap frame(long us, int method, int side);
    }

    private static final class Probe extends MediaMetadataRetriever {
        final List<Long> times = new ArrayList<>();
        final List<Integer> methods = new ArrayList<>(), sides = new ArrayList<>();
        final Decode decoder;
        String duration;
        int durationReads;

        Probe(Decode decoder) { this.decoder = decoder; }

        @Override public String extractMetadata(int field) {
            assertEquals(METADATA_KEY_DURATION, field);
            durationReads++;
            return duration;
        }

        @Override public Bitmap getScaledFrameAtTime(long us, int method, int width, int height) {
            assertEquals(width, height);
            assertTrue(width > 0 && width <= 1024);
            times.add(us);
            methods.add(method);
            sides.add(width);
            return decoder.frame(us, method, width);
        }
    }

    @Test public void genuineFirstFrameKeepsPriorityInAllBuckets() throws Exception {
        Bitmap night = sample(Color.BLACK);
        night.setPixel(32,16,0xff0e0e0e);
        assertFalse(VideoPoster.black(night));
        assertFalse(VideoPoster.black(sample(0xff00100f)));
        assertTrue(VideoPoster.black(sample(0xff0c0c0c)));
        for (int size : new int[]{200,320,512,640}) {
            try (Probe reader = new Probe((us, method, side) -> night)) {
                assertSame(night,VideoPoster.read(reader,size,0,null));
                assertEquals(List.of(0L),reader.times);
                assertEquals(List.of(size),reader.sides);
                assertEquals(0,reader.durationReads);
            }
        }
    }

    @Test public void shortClipsStayInsideDurationAndUnknownDurationStillProbes() throws Exception {
        Bitmap black = sample(Color.BLACK), art = sample(0xff534fcc);
        try (Probe reader = new Probe((us, mode, size) -> us == 75000 ? art : black)) {
            reader.duration = "100";
            assertSame(art,VideoPoster.read(reader,512,0,null));
            assertEquals(List.of(0L,25000L,50000L,75000L),reader.times);
        }
        try (Probe reader = new Probe((us, mode, size) -> us == 3000000 ? art : black)) {
            reader.duration = "unknown";
            assertSame(art,VideoPoster.read(reader,320,0,null));
            assertEquals(List.of(0L,500000L,1500000L,3000000L),reader.times);
        }
        try (Probe reader = new Probe((us, mode, size) -> us == 3000000 ? art : null)) {
            assertSame(art,VideoPoster.read(reader,512,0,null));
            assertTrue(reader.times.size() <= 8);
        }
    }

    @Test public void exactDecodeFailureUsesSameTimeAndSmallerScaledFrame() throws Exception {
        Bitmap chosen = sample(Color.BLACK);
        try (Probe reader = new Probe((us, method, side) -> {
            if (method == OPTION_CLOSEST) throw new IllegalArgumentException("unsupported seek");
            return side <= 320 ? chosen : null;
        })) {
            assertSame(chosen,VideoPoster.read(reader,512,12500,new CancellationSignal()));
            assertEquals(List.of(12500000L,12500000L,12500000L,12500000L),reader.times);
            assertEquals(List.of(OPTION_CLOSEST,OPTION_CLOSEST_SYNC,OPTION_CLOSEST,OPTION_CLOSEST_SYNC),reader.methods);
            assertEquals(List.of(512,512,320,320),reader.sides);
            assertEquals(0,reader.durationReads);
        }
    }

    @Test public void boundedFailureKeepsFirstAvailableFrameAndNeverInventsASelectedPoster() throws Exception {
        Bitmap first = sample(Color.BLACK), next = sample(0xff050505);
        try (Probe reader = new Probe((us,method,side) -> us == 0 ? first : next)) {
            assertSame(first,VideoPoster.read(reader,320,0,null));
            assertEquals(4,reader.times.size());
        }
        try (Probe reader = new Probe((us,method,side) -> us == 0 ? first : null)) {
            assertSame(first,VideoPoster.read(reader,512,0,null));
            assertTrue(reader.times.size() <= 8);
        }
        try (Probe reader = new Probe((us,method,side) -> null)) {
            assertNull(VideoPoster.read(reader,Integer.MAX_VALUE,0,null));
            assertTrue(reader.times.size() <= 8);
        }
        try (Probe reader = new Probe((us,method,side) -> us == 0 ? first : null)) {
            assertNull(VideoPoster.read(reader,512,8400,null));
            assertTrue(reader.times.stream().allMatch(us -> us == 8400000L));
        }
    }

    @Test public void permissionLossAndCancellationAbortImmediately() throws Exception {
        try (Probe reader = new Probe((us,method,side) -> { throw new SecurityException(); })) {
            assertThrows(SecurityException.class,() -> VideoPoster.read(reader,512,0,null));
            assertEquals(1,reader.times.size());
        }
        var cancel = new CancellationSignal();
        try (Probe reader = new Probe((us,method,side) -> {
            cancel.cancel();
            return null;
        })) {
            assertThrows(OperationCanceledException.class,() -> VideoPoster.read(reader,512,0,cancel));
            assertThrows(OperationCanceledException.class,() -> VideoPoster.read(reader,512,0,cancel));
            assertEquals(1,reader.times.size());
        }
    }

    @Test public void loaderUsesZeroThenVisibleFrameButHonoursExactBlackSelection() throws Exception {
        var c = RuntimeEnvironment.getApplication();
        var loader = ThumbnailLoader.get(c);
        Uri uri = Uri.parse("content://poster/video.mp4");
        var source = DataSource.toDataSource(c,uri);
        Bitmap first = sample(Color.BLACK), art = sample(0xff5a34ce), picked = sample(Color.BLACK);
        for (int edge : new int[]{200,320,512}) {
            ShadowMediaMetadataRetriever.addScaledFrame(source,0,edge,edge,first);
            ShadowMediaMetadataRetriever.addScaledFrame(source,500000L,edge,edge,art);
            ShadowMediaMetadataRetriever.addScaledFrame(source,12500000L,edge,edge,picked);
            assertSame(art,loader.decode(uri.toString(),edge,new CancellationSignal(),true));
            assertSame(picked,loader.decode(uri.toString(),edge,new CancellationSignal(),true,12500L));
        }
    }
}
