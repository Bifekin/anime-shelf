package com.animeshelf.app;

import android.view.SurfaceView;
import android.view.TextureView;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Deterministic Media3 Player double for Robolectric tests without real media decoders. */
final class FakeMedia3Player {
    final List<Player.Listener> listeners = new CopyOnWriteArrayList<>();
    final List<Float> appliedSpeeds = new ArrayList<>();
    final List<Long> seekTargets = new ArrayList<>();
    final Player player;

    int playbackState = Player.STATE_IDLE;
    boolean playWhenReady;
    long durationMs = C.TIME_UNSET;
    long positionMs;
    int bufferedPercentage = 100;
    int repeatMode = Player.REPEAT_MODE_OFF;
    PlaybackParameters playbackParameters = PlaybackParameters.DEFAULT;
    MediaItem mediaItem;
    SurfaceView attachedSurface;
    TextureView attachedTexture;
    boolean autoCompleteSeek = true;
    boolean released;

    FakeMedia3Player() {
        player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> handle(method.getName(), method.getReturnType(), args));
    }

    static AutoCloseable install(List<FakeMedia3Player> created) {
        VideoPlayer.playerFactory = context -> {
            FakeMedia3Player fake = new FakeMedia3Player();
            created.add(fake);
            return fake.player;
        };
        return VideoPlayer::resetPlayerFactory;
    }

    static FakeMedia3Player last(List<FakeMedia3Player> created) {
        return created.get(created.size() - 1);
    }

    private Object handle(String name, Class<?> ret, Object[] args) {
        switch (name) {
            case "addListener" -> {
                if (args != null && args.length == 1 && args[0] instanceof Player.Listener l) listeners.add(l);
                return null;
            }
            case "removeListener" -> {
                if (args != null && args.length == 1 && args[0] instanceof Player.Listener l) listeners.remove(l);
                return null;
            }
            case "setMediaItem" -> {
                if (args != null && args.length >= 1 && args[0] instanceof MediaItem m) mediaItem = m;
                return null;
            }
            case "prepare" -> {
                playbackState = Player.STATE_BUFFERING;
                return null;
            }
            case "play" -> {
                playWhenReady = true;
                return null;
            }
            case "pause" -> {
                playWhenReady = false;
                return null;
            }
            case "setPlayWhenReady" -> {
                playWhenReady = args != null && args.length >= 1 && Boolean.TRUE.equals(args[0]);
                return null;
            }
            case "getPlayWhenReady" -> { return playWhenReady; }
            case "isPlaying" -> { return playWhenReady && playbackState == Player.STATE_READY; }
            case "getPlaybackState" -> { return playbackState; }
            case "getDuration" -> { return durationMs; }
            case "getCurrentPosition" -> { return positionMs; }
            case "getBufferedPercentage" -> { return bufferedPercentage; }
            case "setRepeatMode" -> {
                if (args != null && args.length == 1 && args[0] instanceof Integer m) repeatMode = m;
                return null;
            }
            case "getRepeatMode" -> { return repeatMode; }
            case "setPlaybackParameters" -> {
                if (args != null && args.length == 1 && args[0] instanceof PlaybackParameters p) {
                    playbackParameters = p;
                    appliedSpeeds.add(p.speed);
                }
                return null;
            }
            case "getPlaybackParameters" -> { return playbackParameters; }
            case "seekTo" -> {
                long target = 0L;
                if (args != null && args.length == 1 && args[0] instanceof Long v) target = v;
                else if (args != null && args.length >= 2 && args[1] instanceof Long v) target = v;
                seekTargets.add(target);
                positionMs = target;
                if (autoCompleteSeek) completeSeek();
                return null;
            }
            case "setVideoSurfaceView" -> {
                attachedSurface = args != null && args.length == 1 ? (SurfaceView) args[0] : null;
                return null;
            }
            case "clearVideoSurfaceView" -> {
                attachedSurface = null;
                return null;
            }
            case "setVideoTextureView" -> {
                attachedTexture = args != null && args.length == 1 ? (TextureView) args[0] : null;
                return null;
            }
            case "clearVideoTextureView" -> {
                attachedTexture = null;
                return null;
            }
            case "stop" -> {
                playWhenReady = false;
                playbackState = Player.STATE_IDLE;
                return null;
            }
            case "clearMediaItems" -> {
                mediaItem = null;
                return null;
            }
            case "release" -> {
                playWhenReady = false;
                released = true;
                listeners.clear();
                return null;
            }
            case "equals" -> { return args != null && args.length == 1 && args[0] == player; }
            case "hashCode" -> { return System.identityHashCode(this); }
            case "toString" -> { return "FakeMedia3Player@" + Integer.toHexString(System.identityHashCode(this)); }
            default -> {
                if (ret == boolean.class) return false;
                if (ret == int.class) return 0;
                if (ret == long.class) return 0L;
                if (ret == float.class) return 0f;
                if (ret == double.class) return 0d;
                return null;
            }
        }
    }

    void prepareReady(long durationMs) {
        this.durationMs = durationMs;
        this.playbackState = Player.STATE_READY;
        for (Player.Listener l : listeners) l.onPlaybackStateChanged(Player.STATE_READY);
    }

    void renderFirstFrame() {
        for (Player.Listener l : listeners) l.onRenderedFirstFrame();
    }

    void emitVideoSize(int width, int height) {
        VideoSize size = new VideoSize(width, height);
        for (Player.Listener l : listeners) l.onVideoSizeChanged(size);
    }

    void completeSeek() {
        playbackState = Player.STATE_READY;
        for (Player.Listener l : listeners) l.onPlaybackStateChanged(Player.STATE_READY);
    }

    void emitEnded() {
        playbackState = Player.STATE_ENDED;
        for (Player.Listener l : listeners) l.onPlaybackStateChanged(Player.STATE_ENDED);
    }

    void emitError(int errorCode) {
        PlaybackException ex = new PlaybackException("test error", null, errorCode);
        for (Player.Listener l : listeners) l.onPlayerError(ex);
    }
}
