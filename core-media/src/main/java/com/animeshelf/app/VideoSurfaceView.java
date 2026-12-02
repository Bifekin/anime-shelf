package com.animeshelf.app;

import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import androidx.media3.common.Player;
import java.util.Locale;

/**
 * Aspect-ratio-preserving video viewport supporting both hardware SurfaceView
 * (HEVC 10-bit, AV1, MKV, MP4) and translucent TextureView (WebM alpha).
 */
public final class VideoSurfaceView extends FrameLayout {
    private SurfaceView surfaceView;
    private TextureView textureView;
    private boolean useTexture;
    private int videoWidth;
    private int videoHeight;

    public VideoSurfaceView(Context context) {
        this(context, null);
    }

    public VideoSurfaceView(Context context, AttributeSet attrs) {
        super(context, attrs);
        ensureSurfaceView();
    }

    static boolean needsAlphaSurface(String mime, String name) {
        if (mime != null && mime.toLowerCase(Locale.ROOT).contains("webm")) return true;
        if (name != null && name.toLowerCase(Locale.ROOT).endsWith(".webm")) return true;
        return false;
    }

    boolean configureForMedia(String mime, String name) {
        boolean wantTexture = needsAlphaSurface(mime, name);
        if (wantTexture == useTexture) {
            if (wantTexture) ensureTextureView();
            else ensureSurfaceView();
            return useTexture;
        }
        useTexture = wantTexture;
        if (useTexture) {
            ensureTextureView();
            if (surfaceView != null) surfaceView.setVisibility(View.GONE);
            textureView.setVisibility(View.VISIBLE);
        } else {
            ensureSurfaceView();
            if (textureView != null) textureView.setVisibility(View.GONE);
            surfaceView.setVisibility(View.VISIBLE);
        }
        requestLayout();
        return useTexture;
    }

    boolean isUsingTextureView() {
        return useTexture && textureView != null;
    }

    SurfaceView activeSurfaceView() {
        return useTexture ? null : surfaceView;
    }

    TextureView activeTextureView() {
        return useTexture ? textureView : null;
    }

    void setVideoSize(int width, int height) {
        int safeW = Math.max(0, width);
        int safeH = Math.max(0, height);
        if (videoWidth == safeW && videoHeight == safeH) return;
        videoWidth = safeW;
        videoHeight = safeH;
        requestLayout();
    }

    int videoWidth() {
        return videoWidth;
    }

    int videoHeight() {
        return videoHeight;
    }

    void attachPlayer(Player player) {
        if (player == null) return;
        if (useTexture) {
            ensureTextureView();
            player.setVideoTextureView(textureView);
        } else {
            ensureSurfaceView();
            player.setVideoSurfaceView(surfaceView);
        }
    }

    void detachPlayer(Player player) {
        if (player == null) return;
        if (textureView != null) player.clearVideoTextureView(textureView);
        if (surfaceView != null) player.clearVideoSurfaceView(surfaceView);
    }

    private void ensureSurfaceView() {
        if (surfaceView != null) return;
        surfaceView = new SurfaceView(getContext());
        surfaceView.setFocusable(false);
        surfaceView.setFocusableInTouchMode(false);
        surfaceView.setClickable(false);
        addView(surfaceView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
    }

    private void ensureTextureView() {
        if (textureView != null) return;
        textureView = new TextureView(getContext());
        textureView.setOpaque(false);
        textureView.setFocusable(false);
        textureView.setFocusableInTouchMode(false);
        textureView.setClickable(false);
        addView(textureView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = getDefaultSize(videoWidth, widthMeasureSpec);
        int height = getDefaultSize(videoHeight, heightMeasureSpec);
        if (videoWidth > 0 && videoHeight > 0) {
            int widthSpecMode = MeasureSpec.getMode(widthMeasureSpec);
            int widthSpecSize = MeasureSpec.getSize(widthMeasureSpec);
            int heightSpecMode = MeasureSpec.getMode(heightMeasureSpec);
            int heightSpecSize = MeasureSpec.getSize(heightMeasureSpec);
            if (widthSpecMode == MeasureSpec.EXACTLY && heightSpecMode == MeasureSpec.EXACTLY) {
                width = widthSpecSize;
                height = heightSpecSize;
                if ((long) videoWidth * height < (long) width * videoHeight) {
                    width = (int) ((long) height * videoWidth / videoHeight);
                } else if ((long) videoWidth * height > (long) width * videoHeight) {
                    height = (int) ((long) width * videoHeight / videoWidth);
                }
            } else if (widthSpecMode == MeasureSpec.EXACTLY) {
                width = widthSpecSize;
                height = (int) ((long) width * videoHeight / videoWidth);
                if (heightSpecMode == MeasureSpec.AT_MOST && height > heightSpecSize) {
                    height = heightSpecSize;
                }
            } else if (heightSpecMode == MeasureSpec.EXACTLY) {
                height = heightSpecSize;
                width = (int) ((long) height * videoWidth / videoHeight);
                if (widthSpecMode == MeasureSpec.AT_MOST && width > widthSpecSize) {
                    width = widthSpecSize;
                }
            } else {
                width = videoWidth;
                height = videoHeight;
                if (heightSpecMode == MeasureSpec.AT_MOST && height > heightSpecSize) {
                    height = heightSpecSize;
                    width = (int) ((long) height * videoWidth / videoHeight);
                }
                if (widthSpecMode == MeasureSpec.AT_MOST && width > widthSpecSize) {
                    width = widthSpecSize;
                    height = (int) ((long) width * videoHeight / videoWidth);
                }
            }
        }
        int measuredW = Math.max(0, width);
        int measuredH = Math.max(0, height);
        int childW = MeasureSpec.makeMeasureSpec(measuredW, MeasureSpec.EXACTLY);
        int childH = MeasureSpec.makeMeasureSpec(measuredH, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() != View.GONE) {
                child.measure(childW, childH);
            }
        }
        setMeasuredDimension(measuredW, measuredH);
    }
}
