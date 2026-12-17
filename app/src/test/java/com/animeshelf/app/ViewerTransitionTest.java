package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w412dp-h860dp-night-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ViewerTransitionTest {
    private Context context;

    @Before public void setup() throws Exception {
        new ActivitySmokeTest().setup();
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("viewPositions", 0).edit().clear().commit();
    }

    private Models.MediaItem media(String name, Bitmap bitmap, boolean video) throws Exception {
        File f = new File(context.getCacheDir(), name);
        try (var stream = new FileOutputStream(f)) {
            if (!video) assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
        }
        var item = new Models.MediaItem();
        item.name = name;
        item.uri = Uri.fromFile(f).toString();
        item.mime = video ? "video/mp4" : "image/png";
        item.width = bitmap.getWidth();
        item.height = bitmap.getHeight();
        item.size = f.length();
        item.video = video;
        var db = AppDatabase.get(context);
        return db.getMedia(db.upsertMedia(item));
    }

    private static RectF bounds(View root, ImageView view) {
        var r = new RectF(0, 0, view.getDrawable().getIntrinsicWidth(), view.getDrawable().getIntrinsicHeight());
        view.getImageMatrix().mapRect(r);
        for (View child = view; child != root; child = (View) child.getParent()) {
            r.offset(child.getX(), child.getY());
        }
        return r;
    }

    private static void sameFrame(RectF expected, RectF actual) {
        assertEquals(expected.left, actual.left, .1f);
        assertEquals(expected.top, actual.top, .1f);
        assertEquals(expected.right, actual.right, .1f);
        assertEquals(expected.bottom, actual.bottom, .1f);
    }

    private static void layout(View root, int w, int h) {
        // The metadata panel can be bounded after the first layout of the video controls.
        for (int i = 0; i < 3; i++) GalleryInteractionTest.layout(root, w, h);
    }

    private static void verifyBars(ViewerActivity a, int color) {
        for (int id : new int[]{R.id.viewerToolbar, R.id.viewerActionBar}) {
            assertEquals(color, ((ColorDrawable) a.findViewById(id).getBackground()).getColor());
        }
        int ink = GalleryTone.barInk(color);
        assertEquals(ink, ((TextView) a.findViewById(R.id.title)).getCurrentTextColor());
        for (int id : new int[]{R.id.btnBack, R.id.btnFav, R.id.btnRating, R.id.btnTag, R.id.btnDelete}) {
            var button = (ViewerButton) a.findViewById(id);
            assertEquals(ink, ((ViewerButton.Glyph) button.icon).ink);
        }
        View root = (View) a.findViewById(R.id.photoPager).getParent();
        assertEquals(color, ((ColorDrawable) root.getBackground()).getColor());
        if (android.os.Build.VERSION.SDK_INT < 35) {
            assertEquals(color, a.getWindow().getNavigationBarColor());
            assertEquals(color, a.getWindow().getStatusBarColor());
        }
        assertFalse(Ui.isLight(a)); // Photographs and playback keep a neutral black surround.
    }

    @Test public void portraitSharesTheViewportAcrossBothDirections() throws Exception {
        transition(412, 860, "pine", "dark", 0xff101e1c, false);
    }

    @Test @Config(qualifiers = "w770dp-h360dp-land-night-mdpi")
    public void landscapeKeepsTheFStopBlueAndMakesRoomForTheTimeline() throws Exception {
        transition(770, 360, "fstop", "dark", 0xff303f79, false);
    }

    @Test @Config(qualifiers = "w620dp-h300dp-land-night-mdpi")
    public void splitWindowKeepsPlaybackReachableWithTheFilmstrip() throws Exception {
        transition(620, 300, "black", "dark", Color.BLACK, true);
    }

    @Test @Config(qualifiers = "w800dp-h1080dp-night-mdpi")
    public void lightGalleryOnDarkSystemKeepsInkAfterARefreshAndRestoresTheSavedZoom() throws Exception {
        transition(800, 1080, "warm", "light", 0xfff7f1e8, true);
    }

    @Test @Config(sdk = 35, qualifiers = "w360dp-h752dp-notnight-xhdpi")
    public void edgeToEdgeFollowsSystemDaylightAndCustomToneAtDoubleDensity() throws Exception {
        transition(720, 1504, "#F2EEE4", "system", 0xfff2eee4, false);
    }

    private void transition(int w, int h, String tone, String mode, int color, boolean strip) throws Exception {
        context.getSharedPreferences("display", 0).edit().putString("theme", mode)
                .putString(GalleryTone.PREF, tone).putString(GalleryPalette.PREF, "graphite").commit();
        context.getSharedPreferences("viewer", 0).edit().clear().putBoolean("filmstrip", strip).commit();
        var bitmap = Bitmap.createBitmap(w > h ? 256 : 144, w > h ? 144 : 256, Bitmap.Config.ARGB_8888);
        var still = media("before.png", bitmap, false);
        var clip = media("clip.mp4", bitmap, true);
        var end = media("after.png", bitmap, false);
        String key = ViewerPreviews.key(end);
        context.getSharedPreferences("viewPositions", 0).edit().putFloat(key + "z", 2f)
                .putFloat(key + "x", .32f).putFloat(key + "y", .7f).commit();
        var intent = new Intent(context, ViewerActivity.class).putExtra("ids", new long[]{still.id, clip.id, end.id});
        var players = new ArrayList<FakeMedia3Player>();
        try (var fake = FakeMedia3Player.install(players);
             var host = Robolectric.buildActivity(ViewerActivity.class, intent).setup().visible()) {
            ViewerActivity a = host.get();
            View root = ((ViewGroup) a.findViewById(android.R.id.content)).getChildAt(0);
            ((ViewerPreviews) ReflectionHelpers.getField(a, "previews")).close();
            var previews = new ViewerPreviews(a, a::updatePreviews, item -> null);
            ReflectionHelpers.setField(a, "previews", previews);
            for (var item : List.of(still, clip, end)) previews.cache.put(ViewerPreviews.key(item), bitmap);
            PhotoPager pager = a.findViewById(R.id.photoPager);
            pager.image.setImageDrawable(new BitmapDrawable(a.getResources(), bitmap));
            a.updatePreviews();
            layout(root, w, h);
            verifyBars(a, color);
            RectF stillFrame = bounds(root, pager.image);
            pager.go(1);
            assertNotNull(pager.animator);
            pager.animator.setCurrentFraction(.999f);
            RectF lastSlideFrame = bounds(root, pager.next);
            sameFrame(stillFrame, lastSlideFrame);
            pager.animator.end();
            assertTrue(a.viewing(clip.id));
            VideoPlayer player = ReflectionHelpers.getField(a, "videoPlayer");
            var decoder = FakeMedia3Player.last(players);
            decoder.emitVideoSize(bitmap.getWidth(), bitmap.getHeight());
            decoder.prepareReady(87000);
            layout(root, w, h);
            verifyBars(a, color);
            var stage = player.stage;
            ImageView poster = (ImageView) stage.getChildAt(2);
            sameFrame(lastSlideFrame, bounds(root, poster));
            assertEquals(stillFrame.width(), player.video.getWidth(), 1f);
            assertEquals(stillFrame.height(), player.video.getHeight(), 1f);
            assertEquals(stillFrame.centerY(), player.video.getY() + player.video.getHeight() / 2f, 1f);
            assertEquals(root.findViewById(R.id.viewerBottom).getTop(), player.controls.getBottom());
            assertTrue(root.findViewById(R.id.viewerToolbar).getBottom() <= player.controls.getTop());
            assertEquals(View.VISIBLE, player.toggle.getVisibility());
            if (h == 300) {
                assertEquals(View.INVISIBLE, player.center.getVisibility());
                assertTrue(root.findViewById(R.id.viewerInformation).canScrollVertically(1));
            }
            if (player.center.getVisibility() == View.VISIBLE)
                assertTrue(player.center.getBottom() <= player.controls.getTop());

            for (boolean show : new boolean[]{false, true}) {
                a.showControls(show);
                player.setControls(show);
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(360));
                layout(root, w, h);
                int surround = show ? color : Color.BLACK;
                assertEquals(surround, ((ColorDrawable) root.getBackground()).getColor());
                if (android.os.Build.VERSION.SDK_INT < 35)
                    assertEquals(surround, a.getWindow().getNavigationBarColor());
                if (show) assertEquals(root.findViewById(R.id.viewerBottom).getTop(), player.controls.getBottom());
                sameFrame(stillFrame, bounds(root, poster));
                assertEquals(stillFrame.width(), player.video.getWidth(), 1f);
                assertEquals(stillFrame.height(), player.video.getHeight(), 1f);
            }
            stage.go(1);
            assertNotNull(stage.animation);
            stage.animation.setCurrentFraction(.19f);
            assertEquals(poster.getTranslationX(), player.controls.getTranslationX(), .01f);
            stage.animation.setCurrentFraction(.999f);
            RectF incoming = bounds(root, (ImageView) stage.getChildAt(3));
            assertEquals(2 * stillFrame.width(), incoming.width(), .1f);
            stage.animation.end();
            layout(root, w, h);
            assertTrue(a.viewing(end.id));
            sameFrame(incoming, bounds(root, pager.image));
            assertEquals(0, player.controls.getTranslationX(), .01f);
            verifyBars(a, color);
        }
    }

    @Test public void videoPreviewArrivingMidSwipeCanFillABlankWithoutChangingExistingPixels() {
        var stage = new VideoStage(context, null);
        var surface = new android.view.SurfaceView(context);
        stage.addView(surface);
        stage.mountPreviews(surface);
        stage.layout(0, 0, 412, 860);
        stage.pageWith(delta -> fail("Cancelled page committed"), null);
        var art = new BitmapDrawable(context.getResources(), Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888));
        stage.neighbors(null, new VideoStage.Page(null, false));
        stage.go(1);
        stage.neighbors(null, new VideoStage.Page(art, false));
        var incoming = (ImageView) stage.getChildAt(3);
        assertSame(art, incoming.getDrawable());
        stage.neighbors(null, new VideoStage.Page(new ColorDrawable(Color.RED), false));
        assertSame(art, incoming.getDrawable());
        stage.layout(0, 0, 412, 780);
        assertNull(stage.animation);
        assertNull(incoming.getDrawable());
    }

    @Test public void missingPlaybackSurfaceFallsBackToTheFirstAvailablePoster() {
        var stage = new VideoStage(context, null);
        var surface = new android.view.SurfaceView(context);
        stage.addView(surface);
        stage.mountPreviews(surface);
        layout(stage, 412, 860);
        stage.pageWith(delta -> fail("Cancelled page committed"), null);
        stage.neighbors(null, new VideoStage.Page(null, false));
        stage.revealVideo();
        stage.go(1);
        var current = (ImageView) stage.getChildAt(2);
        assertEquals(View.VISIBLE, current.getVisibility());
        assertNull(current.getDrawable());
        var poster = new BitmapDrawable(context.getResources(), Bitmap.createBitmap(144, 256, Bitmap.Config.ARGB_8888));
        stage.fillPoster(poster);
        assertSame(poster, current.getDrawable());
        stage.cancelPaging();
        assertEquals(View.INVISIBLE, current.getVisibility());
        assertEquals(0f, current.getTranslationX(), .01f);
    }

    @Test public void interruptingAReleasedPhotoFlingOntoVideoCannotLeaveTheHiddenPagerDragging() {
        var pager = new PhotoPager(context);
        layout(pager, 412, 860);
        pager.neighbors(false, true, null, null);
        pager.setOnPageSelected(delta -> pager.setVisibility(View.GONE));
        pager.go(1);
        pager.animator.setCurrentFraction(.2f);
        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 320, 200, 0);
        try { pager.dispatchTouchEvent(down); } finally { down.recycle(); }
        assertEquals(View.GONE, pager.getVisibility());
        assertFalse(pager.interacting());
        assertEquals(0, pager.image.getTranslationX(), .01f);
    }
}
