package com.animeshelf.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.BooleanSupplier;

/**
 * Owns the Media3 ExoPlayer instance, audio focus, position memory,
 * playback speed, seamless looping, and foreground lifetime for in-window playback.
 */
final class VideoPlayer {
    interface PlayerFactory {
        Player create(Context context);
    }

    static volatile PlayerFactory playerFactory = VideoPlayer::createExoPlayer;

    static void resetPlayerFactory() {
        playerFactory = VideoPlayer::createExoPlayer;
    }

    @OptIn(markerClass = UnstableApi.class)
    static ExoPlayer createExoPlayer(Context context) {
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(context)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                .setEnableDecoderFallback(true);
        androidx.media3.common.AudioAttributes exoAudio = new androidx.media3.common.AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();
        ExoPlayer player = new ExoPlayer.Builder(context, renderers)
                .setAudioAttributes(exoAudio, false)
                .setHandleAudioBecomingNoisy(false)
                .build();
        player.setSeekParameters(SeekParameters.EXACT);
        return player;
    }

    private static final float[] SPEEDS = {.5f, .75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f};
    private static final float[] CYCLE_SPEEDS = {.5f, 1f, 1.5f, 2f};
    private static final int TIMELINE_STEPS = 1000;
    private static final long CONTROLS_TIMEOUT_MS = 3500;
    private static final int POSITION_CACHE_CAPACITY = 64;
    private static final int RESUME_END_THRESHOLD_MS = 3000;
    private static final String PREFS = "viewer";
    private static final String KEY_LOOP = "videoLoop";
    private static final LruCache<String, Integer> POSITION_CACHE = new LruCache<>(POSITION_CACHE_CAPACITY);

    private final Activity owner;
    private final BooleanSupplier fullscreen;
    final VideoStage stage;
    final VideoSurfaceView video;
    final ViewerButton center, toggle;
    final LinearLayout controls;
    final TextView speedControl;
    final TextView loopControl;
    private PopupMenu speedMenu;
    private float speed = 1f, appliedSpeed = 1f;
    private boolean looping;
    private final SeekBar seek;
    private final TextView elapsed, duration;
    private final ProgressBar loading;
    private final VideoSeekPreview seekPreview;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { pause(); }
    };

    private Uri source;
    private Player exoPlayer;
    private Player.Listener activeListener;
    private boolean foreground, opened, prepared, wantsPlayback, dragging, buffering, failed, ended, hasStarted;
    private boolean frameRendered, previewSeek;
    boolean focusHeld;
    private boolean noisyRegistered;
    final AudioManager.OnAudioFocusChangeListener focusListener = change -> { if (focusHeld && change < 0) pause(); };
    private int generation, resumePosition, seekTarget = -1, seekInFlight = -1, length;

    private final Runnable hideControls = () -> setControls(false);
    private final Runnable showLoading = () -> setLoadingVisible(true);
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!wantsPlayback || !controlsVisible() || !prepared) return;
            updateTimeline();
            handler.postDelayed(this, 500);
        }
    };

    VideoPlayer(Activity activity, IntConsumer page, Runnable tap, Runnable longPress, BooleanSupplier fullscreen) {
        owner = activity;
        this.fullscreen = fullscreen;
        stage = activity.findViewById(R.id.videoStage);
        video = activity.findViewById(R.id.video);
        audio = activity.getSystemService(AudioManager.class);
        activity.setVolumeControlStream(AudioManager.STREAM_MUSIC);
        AudioAttributes attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusListener, handler).build();
        looping = activity.getSharedPreferences(PREFS, 0).getBoolean(KEY_LOOP, false);

        video.setFocusable(false);
        video.setFocusableInTouchMode(false);
        stage.setOnClickListener(view -> tap.run());
        video.setContentDescription("视频，左右滑动切换媒体，长按切换详细信息");
        video.setOnClickListener(view -> tap.run());
        View.OnLongClickListener toggleInformation = view -> {
            stage.cancelPaging();
            longPress.run();
            return true;
        };
        video.setOnLongClickListener(toggleInformation);
        stage.setOnLongClickListener(toggleInformation);

        stage.mountPreviews(video);
        center = VideoStage.playButton(activity);
        stage.addView(center);
        center.setOnClickListener(view -> toggle());

        loading = new ProgressBar(activity);
        loading.setVisibility(View.GONE);
        loading.setContentDescription("正在加载视频");
        stage.addView(loading, new FrameLayout.LayoutParams(Ui.dp(activity, 38), Ui.dp(activity, 38), Gravity.CENTER));
        stage.moveCenterControls(center, loading);

        controls = new LinearLayout(activity);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPaddingRelative(0, 0, Ui.dp(activity, 8), 0);
        controls.setBackgroundColor(0xb3000000);
        toggle = new ViewerButton(activity);
        controls.addView(toggle, new LinearLayout.LayoutParams(Ui.dp(activity, 48), Ui.dp(activity, 48)));
        toggle.setOnClickListener(view -> toggle());
        elapsed = time(activity);
        duration = time(activity);
        seek = new SeekBar(activity);
        seek.setMax(TIMELINE_STEPS);
        seek.setContentDescription("视频进度");
        controls.addView(elapsed);
        controls.addView(seek, new LinearLayout.LayoutParams(0, Ui.dp(activity, 48), 1));
        controls.addView(duration);

        speedControl = controlChip(activity);
        speedControl.setOnClickListener(v -> showSpeeds());
        speedControl.setOnLongClickListener(v -> { cycleSpeed(); return true; });
        updateSpeedControl();
        controls.addView(speedControl, new LinearLayout.LayoutParams(Ui.dp(activity, 52), Ui.dp(activity, 48)));

        loopControl = controlChip(activity);
        loopControl.setOnClickListener(v -> setLooping(!looping));
        updateLoopControl();
        controls.addView(loopControl, new LinearLayout.LayoutParams(Ui.dp(activity, 48), Ui.dp(activity, 48)));

        stage.addView(controls, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        stage.pageWith(page, controls);
        seekPreview = new VideoSeekPreview(stage, controls, seek);
        seek.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) finishScrub();
            return false;
        });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {
                if (!prepared) return;
                dragging = true;
                setExoSeekParameters(true);
                handler.removeCallbacks(hideControls);
                seekPreview.start(source, timelinePosition(bar.getProgress()), length);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                boolean commit = dragging && prepared;
                finishScrub();
                if (commit) seekFromControls(timelinePosition(bar.getProgress()));
                else updateTimeline();
                refreshTimers();
            }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser || !prepared) return;
                int position = timelinePosition(progress);
                if (dragging) {
                    setTime(elapsed, position);
                    seekPreview.progress(position, length);
                } else {
                    seekFromControls(position);
                    refreshTimers();
                }
            }
        });

        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> insets());
        activity.findViewById(R.id.viewerBottom).addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> insets());
        activity.findViewById(R.id.viewerToolbar).addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> insets());
    }

    private static TextView controlChip(Activity activity) {
        TextView view = new TextView(activity);
        ActionStyle.toolbar(view);
        view.setPadding(0,0,0,0);
        view.setSingleLine();
        view.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        view.setFocusable(true);
        return view;
    }

    private static TextView time(Activity activity) {
        TextView label = new TextView(activity);
        label.setTextColor(Color.WHITE);
        label.setTextSize(12);
        setTime(label, 0);
        return label;
    }

    static String format(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return seconds >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    static void setTime(TextView label, int position) {
        int second = Math.max(0, position) / 1000;
        if (label.getTag() instanceof Integer shown && shown == second) return;
        label.setTag(second);
        label.setText(format(position));
    }

    static int rememberedPosition(Uri uri) {
        if (uri == null) return 0;
        Integer saved = POSITION_CACHE.get(uri.toString());
        return saved == null ? 0 : Math.max(0, saved);
    }

    static void clearPositionCache() {
        POSITION_CACHE.evictAll();
    }

    private static void clearRememberedPosition(Uri uri) {
        if (uri != null) POSITION_CACHE.remove(uri.toString());
    }

    private void rememberPosition() {
        if (source == null) return;
        String key = source.toString();
        int current = position();
        if (ended || current <= 0 || (length > 0 && length - current <= RESUME_END_THRESHOLD_MS)) {
            POSITION_CACHE.remove(key);
        } else {
            POSITION_CACHE.put(key, current);
        }
    }

    // Photos, posters and playback must share exactly the same viewport. Only the
    // transport and seek bubble avoid the independently varying information panels.
    void insets() {
        if (stage.getVisibility() != View.VISIBLE) return;
        View top = owner.findViewById(R.id.viewerToolbar);
        LinearLayout bottom = owner.findViewById(R.id.viewerBottom);
        ViewerInformation info = owner.findViewById(R.id.viewerInformation);
        int above = SlideChrome.visible(top) ? top.getHeight() : 0;
        int below = SlideChrome.visible(bottom) ? bottom.getHeight() : 0;
        int reserved = 0;
        if (controlsVisible()) {
            // The stage may still be GONE in the preceding frame. Only reserve the
            // fixed rows, never a height derived from the previous photo's metadata.
            reserved = Math.max(controls.getMeasuredHeight(), toggle.getLayoutParams().height);
            if (SlideChrome.visible(top)) reserved += top.getLayoutParams().height;
            for (int i = 0; i < bottom.getChildCount(); i++) {
                View row = bottom.getChildAt(i);
                if (row != info && row.getVisibility() != View.GONE)
                    reserved += Math.max(0, row.getLayoutParams().height);
            }
        }
        info.videoInsets(reserved, center.getLayoutParams().height);
        stage.panelInsets(above, below);
        seekPreview.reposition();
    }

    void bind(Models.MediaItem item, int position, boolean play, Drawable poster) {
        rememberPosition();
        seekPreview.reset(item.width, item.height);
        stage.bindPoster(poster);
        releaseDecoder();
        source = item.offline ? null : Uri.parse(item.uri);
        video.configureForMedia(item.mime, item.name);
        video.setVideoSize(item.width, item.height);
        stage.setVisibility(View.VISIBLE);
        video.setVisibility(source == null ? View.GONE : View.VISIBLE);
        wantsPlayback = source != null && play;
        dragging = failed = ended = false;
        length = 0;
        int restored = position > 0 ? position : rememberedPosition(source);
        resumePosition = Math.max(0, restored);
        hasStarted = resumePosition > 1;
        setControls(source != null);
        if (source != null && foreground) openSource();
        insets();
        updateButtons();
    }

    private boolean current(int token) { return opened && generation == token; }

    private void openSource() {
        opened = true;
        int token = ++generation;
        setLoading(wantsPlayback);
        Player player = playerFactory.create(owner);
        exoPlayer = player;
        video.attachPlayer(player);
        player.setRepeatMode(looping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        player.setPlayWhenReady(false);

        Player.Listener listener = new Player.Listener() {
            @Override public void onPlaybackStateChanged(int playbackState) {
                if (!current(token) || exoPlayer != player) return;
                if (playbackState == Player.STATE_BUFFERING) {
                    setLoading(wantsPlayback);
                } else if (playbackState == Player.STATE_READY) {
                    if (!prepared) {
                        prepared = true;
                        seekTarget = seekInFlight = -1;
                        long rawDuration = player.getDuration();
                        length = rawDuration == C.TIME_UNSET ? 0
                                : (int) Math.min(Integer.MAX_VALUE, Math.max(0L, rawDuration));
                        if (length > 0 && resumePosition > 0 && length - resumePosition <= RESUME_END_THRESHOLD_MS) {
                            resumePosition = 0;
                            hasStarted = false;
                            clearRememberedPosition(source);
                        }
                        setLoading(false);
                        if (wantsPlayback) startPlayback();
                        else {
                            if (resumePosition > 0) requestSeekFrame(resumePosition);
                            updateButtons();
                        }
                    } else {
                        setLoading(false);
                        if (seekInFlight >= 0) completeSeek(token);
                    }
                } else if (playbackState == Player.STATE_ENDED) {
                    if (looping) {
                        // Fallback if a custom player does not auto-repeat internally.
                        player.seekTo(0);
                        if (wantsPlayback) player.play();
                        return;
                    }
                    ended = true;
                    seekTarget = seekInFlight = -1;
                    resumePosition = length;
                    clearRememberedPosition(source);
                    wantsPlayback = false;
                    player.pause();
                    releaseFocus();
                    setLoading(false);
                    setControls(true);
                }
            }

            @Override public void onRenderedFirstFrame() {
                if (!current(token) || exoPlayer != player) return;
                frameRendered = true;
                setLoading(false);
                if (wantsPlayback || previewSeek || hasStarted) revealVideo(token);
            }

            @Override public void onVideoSizeChanged(VideoSize videoSize) {
                if (!current(token) || exoPlayer != player) return;
                if (videoSize.width > 0 && videoSize.height > 0) {
                    video.setVideoSize(videoSize.width, videoSize.height);
                }
            }

            @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
                if (!current(token) || exoPlayer != player) return;
                if (reason == Player.DISCONTINUITY_REASON_SEEK && seekInFlight >= 0
                        && player.getPlaybackState() == Player.STATE_READY) {
                    completeSeek(token);
                }
            }

            @Override public void onPlayerError(PlaybackException error) {
                if (!current(token) || exoPlayer != player) return;
                resumePosition = position();
                rememberPosition();
                wantsPlayback = false;
                failed = true;
                releaseDecoder();
                setControls(true);
                boolean unsupported = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                        || error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
                        || error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                        || error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED;
                String hint = unsupported
                        ? "暂不支持此视频编码，可点击播放重试或用外部播放器打开"
                        : "无法播放此视频，可点击播放按钮重试";
                Ui.toast(owner, hint);
            }
        };
        activeListener = listener;
        player.addListener(listener);
        player.setMediaItem(MediaItem.fromUri(source));
        player.prepare();
    }

    Player currentPlayer() { return exoPlayer; }
    boolean isPlaying() { return exoPlayer != null && exoPlayer.isPlaying(); }
    boolean wantsPlayback() { return wantsPlayback; }
    boolean controlsVisible() { return controls.getVisibility() == View.VISIBLE; }
    boolean isLooping() { return looping; }

    void setLooping(boolean enabled) {
        if (looping == enabled) return;
        looping = enabled;
        owner.getSharedPreferences(PREFS, 0).edit().putBoolean(KEY_LOOP, looping).apply();
        if (exoPlayer != null) {
            exoPlayer.setRepeatMode(looping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        }
        updateLoopControl();
    }

    private void updateLoopControl() {
        loopControl.setText("循环");
        if(looping)ActionStyle.review(loopControl,true);else ActionStyle.toolbar(loopControl);
        loopControl.setPadding(0,0,0,0);
        loopControl.setSelected(looping);
        loopControl.setContentDescription(looping ? "单曲循环播放：已开启" : "单曲循环播放：已关闭");
    }

    void setControls(boolean show) {
        controls.setVisibility(show && source != null ? View.VISIBLE : View.GONE);
        updateButtons();
        refreshTimers();
        insets();
    }

    private void refreshTimers() {
        handler.removeCallbacks(tick);
        handler.removeCallbacks(hideControls);
        if (wantsPlayback && prepared && controlsVisible()) {
            handler.postDelayed(tick, 500);
            if (!dragging && fullscreen.getAsBoolean()) handler.postDelayed(hideControls, CONTROLS_TIMEOUT_MS);
        }
    }

    private void setLoading(boolean on) {
        buffering = on;
        handler.removeCallbacks(showLoading);
        if (on) handler.postDelayed(showLoading, 160);
        else setLoadingVisible(false);
        updateButtons();
    }

    private void setLoadingVisible(boolean show) {
        loading.setVisibility(show ? View.VISIBLE : View.GONE);
        updateButtons();
    }

    private void toggle() {
        if (source == null || !foreground) return;
        if (wantsPlayback) { pause(); return; }
        wantsPlayback = true;
        if (failed) {
            failed = false;
            openSource();
        } else if (prepared) startPlayback();
        else setLoading(true);
    }

    private void startPlayback() {
        if (!foreground || !prepared || exoPlayer == null) { wantsPlayback = false; updateButtons(); return; }
        if (!focusHeld) {
            focusHeld = audio == null || audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (!focusHeld) {
                wantsPlayback = false;
                updateButtons();
                Ui.toast(owner, "暂时无法播放声音，请稍后重试");
                return;
            }
            if (!noisyRegistered) {
                IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
                if (Build.VERSION.SDK_INT >= 33) owner.registerReceiver(noisy, filter, Context.RECEIVER_NOT_EXPORTED);
                else owner.registerReceiver(noisy, filter);
                noisyRegistered = true;
            }
        }
        int start = !frameRendered && seekTarget < 0 ? resumePosition : position();
        if (ended || (length > 0 && start >= length)) seekTo(0);
        else if (!frameRendered && start > 0 && seekTarget < 0) seekTo(start);
        exoPlayer.setRepeatMode(looping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        exoPlayer.play();
        hasStarted = true;
        applySpeed();
        if (frameRendered) revealVideo(generation);
        if (owner.getWindow() != null) owner.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setControls(true);
    }

    private static String speedText(float speed) {
        return (speed == (int) speed ? Integer.toString((int) speed) : Float.toString(speed)) + "×";
    }

    private void updateSpeedControl() {
        speedControl.setText(speedText(speed));
        speedControl.setContentDescription("播放倍速 " + speedText(speed));
    }

    private void dismissSpeedMenu() {
        if (speedMenu != null) {
            speedMenu.dismiss();
            speedMenu = null;
        }
    }

    private void showSpeeds() {
        dismissSpeedMenu();
        PopupMenu menu = new PopupMenu(owner, speedControl);
        for (int i = 0; i < SPEEDS.length; i++)
            menu.getMenu().add(0, i, i, speedText(SPEEDS[i])).setCheckable(true).setChecked(SPEEDS[i] == speed);
        menu.getMenu().setGroupCheckable(0, true, true);
        menu.setOnMenuItemClickListener(item -> { setSpeed(SPEEDS[item.getItemId()]); return true; });
        handler.removeCallbacks(hideControls);
        menu.setOnDismissListener(popup -> { if (speedMenu == popup) speedMenu = null; refreshTimers(); });
        speedMenu = menu;
        menu.show();
    }

    float speed() { return speed; }

    float cycleSpeed() {
        float next = CYCLE_SPEEDS[0];
        for (float option : CYCLE_SPEEDS) {
            if (option > speed + 0.001f) {
                next = option;
                break;
            }
        }
        setSpeed(next);
        return speed;
    }

    void setSpeed(float requested) {
        for (float option : SPEEDS) if (requested == option) {
            speed = option;
            if (wantsPlayback && hasStarted) applySpeed();
            updateSpeedControl();
            return;
        }
    }

    private void applySpeed() {
        if (exoPlayer == null || speed == appliedSpeed || !Float.isFinite(speed) || speed <= 0f) return;
        try {
            exoPlayer.setPlaybackParameters(new PlaybackParameters(speed, 1f));
            appliedSpeed = speed;
        } catch (RuntimeException unsupported) {
            speed = appliedSpeed;
            updateSpeedControl();
            Ui.toast(owner, "当前视频无法使用该倍速");
        }
    }

    private int timelinePosition(int progress) { return (int) ((long) length * progress / TIMELINE_STEPS); }

    private void revealVideo(int token) {
        stage.postOnAnimation(() -> {
            if (current(token) && frameRendered && seekInFlight < 0) stage.revealVideo();
        });
    }

    @OptIn(markerClass = UnstableApi.class)
    private void setExoSeekParameters(boolean fastScrub) {
        if (exoPlayer instanceof ExoPlayer) {
            try {
                ((ExoPlayer) exoPlayer).setSeekParameters(
                        fastScrub ? SeekParameters.CLOSEST_SYNC : SeekParameters.EXACT);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void finishScrub() {
        if (!dragging) return;
        dragging = false;
        setExoSeekParameters(false);
        seekPreview.end();
    }

    private void seekFromControls(int position) {
        previewSeek = true;
        if (frameRendered || wantsPlayback) seekTo(position);
        else {
            resumePosition = position;
            ended = false;
            updateTimeline();
        }
        requestSeekFrame(position);
    }

    private void requestSeekFrame(int position) {
        if (frameRendered || source == null || length <= 0) return;
        int token = generation;
        seekPreview.still(source, position, length, frame -> {
            if (current(token) && !frameRendered)
                stage.showPoster(new BitmapDrawable(owner.getResources(), frame));
        });
    }

    void seekTo(int position) {
        if (exoPlayer == null) return;
        seekTarget = Math.min(Math.max(position, 0), length);
        ended = ended && seekTarget == length;
        if (seekInFlight < 0) dispatchSeek();
        updateTimeline();
    }

    private void dispatchSeek() {
        if (exoPlayer == null) return;
        seekInFlight = seekTarget;
        try {
            exoPlayer.seekTo(seekInFlight);
        } catch (RuntimeException unavailable) {
            seekTarget = seekInFlight = -1;
        }
    }

    private void completeSeek(int token) {
        if (seekInFlight < 0) return;
        if (seekInFlight != seekTarget) dispatchSeek();
        else seekTarget = seekInFlight = -1;
        if (wantsPlayback || previewSeek || hasStarted) revealVideo(token);
        updateTimeline();
    }

    private void updateButtons() {
        String icon = wantsPlayback ? "pause" : "videoPlay";
        if (!icon.equals(toggle.kind)) toggle.glyph(icon, false);
        String description = failed ? "重试播放" : wantsPlayback ? "暂停视频" : ended ? "重播视频"
                : hasStarted ? "继续播放视频" : "播放视频";
        toggle.setContentDescription(description);
        if (!"videoPlay".equals(center.kind)) center.glyph("videoPlay", false);
        center.setContentDescription(description);
        center.setVisibility(source != null && !wantsPlayback && loading.getVisibility() != View.VISIBLE ? View.VISIBLE : View.GONE);
        stage.placeControls();
        seek.setEnabled(prepared && length > 0);
        updateTimeline();
    }

    private void updateTimeline() {
        if (dragging || !controlsVisible()) return;
        int at = position();
        seek.setProgress(length > 0 ? (int) Math.min(TIMELINE_STEPS, (long) at * TIMELINE_STEPS / length) : 0);
        seek.setSecondaryProgress(prepared && exoPlayer != null ? exoPlayer.getBufferedPercentage() * TIMELINE_STEPS / 100 : 0);
        setTime(elapsed, at);
        setTime(duration, length);
    }

    int position() {
        if (ended) return length;
        if (seekTarget >= 0) return seekTarget;
        return prepared && foreground && exoPlayer != null && (frameRendered || (wantsPlayback && hasStarted))
                ? (int) Math.max(0L, exoPlayer.getCurrentPosition()) : resumePosition;
    }

    private void releaseFocus() {
        if (focusHeld && owner.getWindow() != null) owner.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (noisyRegistered) {
            try { owner.unregisterReceiver(noisy); } catch (IllegalArgumentException ignored) {}
            finally { noisyRegistered = false; }
        }
        if (focusHeld) {
            focusHeld = false;
            if (audio != null) audio.abandonAudioFocusRequest(focus);
        }
    }

    private void pause() {
        resumePosition = position();
        rememberPosition();
        wantsPlayback = false;
        if (exoPlayer != null) {
            try { exoPlayer.pause(); } catch (RuntimeException ignored) {}
        }
        releaseFocus();
        if (buffering && prepared) setLoading(false);
        setControls(true);
    }

    void onResume() {
        foreground = true;
        if (source != null && !opened && !failed) openSource();
    }

    void onPause() {
        finishScrub();
        if (source != null) pause();
        else releaseFocus();
        foreground = false;
    }

    void onStop() {
        stage.cancelPaging();
        if (source != null) {
            rememberPosition();
            releaseDecoder();
        } else {
            releaseFocus();
        }
    }

    void stopAndReleaseCurrent() {
        resumePosition = position();
        rememberPosition();
        source = null;
        wantsPlayback = false;
        releaseDecoder();
        updateButtons();
    }

    private void releaseDecoder() {
        dismissSpeedMenu();
        finishScrub();
        seekPreview.cancelStill();
        releaseFocus();
        handler.removeCallbacks(tick);
        handler.removeCallbacks(hideControls);
        Player oldPlayer = exoPlayer;
        Player.Listener oldListener = activeListener;
        exoPlayer = null;
        activeListener = null;
        prepared = frameRendered = previewSeek = false;
        appliedSpeed = 1f;
        stage.coverVideo();
        seekTarget = seekInFlight = -1;
        if (opened) {
            opened = false;
            generation++;
        }
        if (oldPlayer != null) {
            if (oldListener != null) {
                try { oldPlayer.removeListener(oldListener); } catch (RuntimeException ignored) {}
            }
            try { video.detachPlayer(oldPlayer); } catch (RuntimeException ignored) {}
            try { oldPlayer.stop(); } catch (RuntimeException ignored) {}
            try { oldPlayer.clearMediaItems(); } catch (RuntimeException ignored) {}
            try { oldPlayer.release(); } catch (RuntimeException ignored) {}
        }
        setLoading(false);
    }

    void hide() {
        if (stage.getVisibility() == View.GONE) return;
        rememberPosition();
        source = null;
        wantsPlayback = false;
        stage.bindPoster(null);
        stage.neighbors(null, null);
        releaseDecoder();
        stage.setVisibility(View.GONE);
        ViewerInformation info = owner.findViewById(R.id.viewerInformation);
        info.videoInsets(0, 0);
        video.setVisibility(View.GONE);
    }

    void close() {
        rememberPosition();
        hide();
        releaseDecoder();
        seekPreview.close();
        handler.removeCallbacksAndMessages(null);
    }
}
