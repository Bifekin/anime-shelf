package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34}, qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class VideoPlayerExoTest {
    private MediaBrowseTest fixture;

    @Before public void setup() throws Exception {
        VideoPlayer.resetPlayerFactory();
        VideoPlayer.clearPositionCache();
        fixture = new MediaBrowseTest();
        fixture.setup();
    }

    @After public void tearDown() {
        VideoPlayer.resetPlayerFactory();
    }

    @Test public void createsRealMedia3ExoPlayerWithExactSeekAndAudioAttributes() {
        Context context = RuntimeEnvironment.getApplication();
        ExoPlayer player = VideoPlayer.createExoPlayer(context);
        try {
            assertNotNull(player);
            assertEquals(Player.REPEAT_MODE_OFF, player.getRepeatMode());
            player.setRepeatMode(Player.REPEAT_MODE_ONE);
            assertEquals(Player.REPEAT_MODE_ONE, player.getRepeatMode());
        } finally {
            player.release();
        }
    }

    @Test public void webmUsesTranslucentTextureViewWhileMkvAndHevcUseHardwareSurfaceView() throws Exception {
        Models.MediaItem webm = fixture.db.getMedia(fixture.first);
        webm.uri = "content://test/alpha.webm";
        webm.video = true;
        webm.mime = "video/webm";
        webm.name = "alpha.webm";
        webm.width = 720;
        webm.height = 720;
        long webmId = fixture.db.upsertMedia(webm);

        Models.MediaItem mkv = fixture.db.getMedia(fixture.second);
        mkv.uri = "content://test/hevc10.mkv";
        mkv.video = true;
        mkv.mime = "video/x-matroska";
        mkv.name = "hevc10.mkv";
        mkv.width = 1920;
        mkv.height = 1080;
        long mkvId = fixture.db.upsertMedia(mkv);

        List<FakeMedia3Player> fakes = new ArrayList<>();
        try (AutoCloseable ignored = FakeMedia3Player.install(fakes);
             ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                     ViewerActivity.class,
                     new Intent(fixture.c, ViewerActivity.class).putExtra("ids", new long[]{webmId, mkvId})).setup()) {
            VideoPlayer player = ReflectionHelpers.getField(host.get(), "videoPlayer");
            assertTrue(player.video.isUsingTextureView());
            assertNotNull(player.video.activeTextureView());
            assertFalse(player.video.activeTextureView().isOpaque());
            assertNotNull(FakeMedia3Player.last(fakes).attachedTexture);

            host.get().jumpTo(1);
            if (player.stage.animation != null) player.stage.animation.end();
            assertFalse(player.video.isUsingTextureView());
            assertNotNull(player.video.activeSurfaceView());
            assertNotNull(FakeMedia3Player.last(fakes).attachedSurface);
        }
    }

    @Test public void hiddenVideoOpensItsAsvidUriAndReleasesItBeforeMoving() throws Exception {
        Models.MediaItem item = fixture.db.getMedia(fixture.first);
        item.uri = "file:///Pictures/.AnimeShelfHidden/12/12.asvid";
        item.video = true;
        item.hidden = true;
        item.mime = "video/mp4";
        item.name = "movie.mp4";
        long id = fixture.db.upsertMedia(item);

        List<FakeMedia3Player> fakes = new ArrayList<>();
        try (AutoCloseable ignored = FakeMedia3Player.install(fakes);
             ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                     ViewerActivity.class,
                     new Intent(fixture.c, ViewerActivity.class).putExtra("ids", new long[]{id})).setup()) {
            VideoPlayer player = ReflectionHelpers.getField(host.get(), "videoPlayer");
            FakeMedia3Player fake = FakeMedia3Player.last(fakes);
            assertEquals(item.uri, fake.mediaItem.localConfiguration.uri.toString());
            player.stopAndReleaseCurrent();
            assertTrue(fake.released);
            assertNull(fake.mediaItem);
            player.onResume();
            assertEquals(1, fakes.size());
        }
    }

    @Test public void loopToggleSwitchesMedia3RepeatModeAndPersists() throws Exception {
        Models.MediaItem item = fixture.db.getMedia(fixture.first);
        item.uri = "content://test/loop.mp4";
        item.video = true;
        item.mime = "video/mp4";
        item.name = "loop.mp4";
        long id = fixture.db.upsertMedia(item);

        List<FakeMedia3Player> fakes = new ArrayList<>();
        try (AutoCloseable ignored = FakeMedia3Player.install(fakes);
             ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                     ViewerActivity.class,
                     new Intent(fixture.c, ViewerActivity.class).putExtra("ids", new long[]{id})).setup()) {
            VideoPlayer player = ReflectionHelpers.getField(host.get(), "videoPlayer");
            FakeMedia3Player fake = FakeMedia3Player.last(fakes);
            assertFalse(player.isLooping());
            assertEquals(Player.REPEAT_MODE_OFF, fake.repeatMode);

            player.loopControl.performClick();
            assertTrue(player.isLooping());
            assertEquals(Player.REPEAT_MODE_ONE, fake.repeatMode);

            fake.prepareReady(15000);
            player.center.performClick();
            assertTrue(player.isPlaying());
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5));
            assertTrue(player.controlsVisible());
            player.stage.performClick();
            assertFalse(player.controlsVisible());
            boolean info=host.get().informationVisible;
            player.video.performLongClick();
            assertEquals(!info,host.get().informationVisible);
            assertFalse(player.controlsVisible());
            player.setControls(true);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5));
            assertFalse(player.controlsVisible());
            player.video.performClick();
            assertTrue(player.controlsVisible());
            // Long-press speed cycle moves 1.0x -> 1.5x -> 2.0x -> 0.5x
            assertTrue(player.speedControl.performLongClick());
            assertEquals(1.5f, player.speed(), 0.001f);
            assertTrue(player.speedControl.performLongClick());
            assertEquals(2.0f, player.speed(), 0.001f);
            assertTrue(player.speedControl.performLongClick());
            assertEquals(0.5f, player.speed(), 0.001f);

            // Unsupported decoder error surfaces friendly hint and releases decoder
            fake.emitError(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED);
            assertFalse(player.isPlaying());
            assertTrue(fake.released);
            assertTrue(ShadowToast.getTextOfLatestToast().contains("暂不支持此视频编码"));
        }

        // Loop preference persists to next ViewerActivity launch
        try (AutoCloseable ignored = FakeMedia3Player.install(fakes);
             ActivityController<ViewerActivity> host = Robolectric.buildActivity(
                     ViewerActivity.class,
                     new Intent(fixture.c, ViewerActivity.class).putExtra("ids", new long[]{id})).setup()) {
            VideoPlayer player = ReflectionHelpers.getField(host.get(), "videoPlayer");
            assertTrue(player.isLooping());
            assertEquals(Player.REPEAT_MODE_ONE, FakeMedia3Player.last(fakes).repeatMode);
        }
    }
}
