package com.animeshelf.app;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.Future;

import static com.animeshelf.app.ThemeStudioSession.IO;
import static com.animeshelf.app.ThemeStudioSession.MAIN;

/** Small native samples. No gallery query, image-loader requests or real user thumbnails. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic sample with a mandatory session callback.
final class ThemePreview extends FrameLayout {
    static final int ORGANIZE = 3;
    private record Layer(String id, int w, int h, float x, float y, int blur) {}
    private record Picture(Layer key, Bitmap bitmap) {}
    private record Panel(GradientDrawable background, int color) {}
    private record Caption(View view, int surface, int ink) {}
    private final Context app;
    private final ImageView wallpaper, banner;
    private final View mask;
    private final LinearLayout scene;
    private final ArrayList<Panel> panels = new ArrayList<>();
    private final ArrayList<Caption> captions = new ArrayList<>();
    private final Runnable onState;
    private GalleryPalette p;
    private ThemeSpec spec;
    private boolean visible, light;
    private int page, ink, muted;
    private Picture bg, head;
    private Layer requestedBg, requestedHead;
    private Future<?> task;
    private int generation;
    private String sampled = "", requestedSample = "";
    int[] colors = {};
    boolean failed, loading;

    ThemePreview(Context context, Runnable onState) {
        super(context);
        this.onState = onState;
        app = context.getApplicationContext();
        setBackground(Ui.roundRect(0xff141824, dp(8)));
        setClipToOutline(true);
        wallpaper = photo();
        banner = photo();
        mask = new View(context);
        scene = new LinearLayout(context);
        scene.setOrientation(LinearLayout.VERTICAL);
        addView(wallpaper);
        addView(mask);
        addView(scene);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    private ImageView photo() {
        ImageView v = new ImageView(getContext());
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        return v;
    }

    static float bannerAspect(Context context) {
        return NavigationMenu.drawerWidth(context)
                / (float) Ui.dp(context, NavigationMenu.headerHeightDp(context));
    }

    void show(ThemeSpec draft, int which, boolean allowImages) {
        spec = draft;
        page = which;
        visible = allowImages && ThemeSpec.allowed(getContext());
        p = draft.palette(getContext());
        Context themed = draft.themed(getContext());
        light = Ui.isLight(themed);
        ink = themed.getColor(R.color.text);
        muted = themed.getColor(R.color.muted);
        int base = page == 1 ? p.tone.drawer : page == 2 ? p.tone.settings : p.tone.page;
        setBackground(Ui.roundRect(base, dp(8)));
        if (banner.getParent() instanceof FrameLayout holder) holder.removeView(banner);
        panels.clear();
        captions.clear();
        scene.removeAllViews();
        if (page == 1) menu();
        else if (page == 2) settings();
        else if (page == ORGANIZE) organize();
        else gallery();
        adjust();
        request();
    }

    private boolean drawsWallpaper() {
        return visible && spec.hasBackground() && (page != ORGANIZE || spec.allPages);
    }

    /** Opacity and mask are cheap compositing changes. Blur is rendered on release. */
    void adjust() {
        boolean behind = drawsWallpaper();
        wallpaper.setVisibility(behind ? VISIBLE : INVISIBLE);
        mask.setBackgroundColor(behind ? ThemeSurface.layer(p.tone.page, spec.mask) : Color.TRANSPARENT);
        for (Panel panel : panels) {
            int color = behind ? ThemeSurface.panelColor(spec, panel.color, light) : panel.color;
            panel.background.setColor(color);
        }
        for (Caption caption : captions) {
            ThemeInk.protect(caption.view, behind ? spec : null, caption.surface, light, p.tone.page, caption.ink);
        }
    }

    void finishAdjustment() {
        // Reuse the existing sample views. Only a changed blur alters the wallpaper request.
        request();
    }

    private void panel(View view, int surface, int radius) {
        GradientDrawable drawable = Ui.roundRect(surface, dp(radius));
        view.setBackground(drawable);
        panels.add(new Panel(drawable, surface));
    }

    void hideImages() {
        visible = false;
        generation++;
        if (task != null) task.cancel(false);
        task = null;
        requestedBg = requestedHead = null;
        loading = failed = false;
        bg = head = null;
        wallpaper.setImageDrawable(null);
        banner.setImageDrawable(null);
        mask.setBackgroundColor(Color.TRANSPARENT);
        sampled = requestedSample = "";
        colors = new int[0];
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        if (spec != null && w > 0 && h > 0) {
            adjust();
            request();
        }
    }

    private void request() {
        if (!visible || !ThemeSpec.allowed(getContext())) {
            hideImages();
            return;
        }
        int w = Math.max(1, Math.min(960, getWidth()));
        int h = Math.max(1, Math.round(getHeight() * (float) w / Math.max(1, getWidth())));
        Layer back = drawsWallpaper() ? new Layer(spec.background, w, h,
                spec.bgX, spec.bgY, spec.blur) : null;
        // Swatches belong to the draft. A solid preview still needs them after rotation,
        // but never requests a blurred background or an unrelated drawer image.
        String source = spec.hasBackground() ? spec.background : "";
        String header = page == 1 ? spec.headerId() : "";
        Layer top = header.isEmpty() ? null : new Layer(header, w,
                Math.max(1, Math.round(w / bannerAspect(getContext()))), spec.headX, spec.headY, 0);
        if ((getWidth() == 0 || getHeight() == 0) && (back != null || top != null)) {
            // The compact layout can hide the preview completely. Save still validates both files.
            hideImages();
            visible = true;
            loading = getVisibility() == VISIBLE;
            return;
        }
        if (java.util.Objects.equals(back, requestedBg) && java.util.Objects.equals(top, requestedHead)
                && source.equals(requestedSample) && !failed && (task != null || !loading)) return;
        requestedBg = back;
        requestedHead = top;
        requestedSample = source;
        int ticket = ++generation;
        if (task != null) task.cancel(false);
        task = null;
        failed = false;
        if (!source.equals(sampled)) {
            sampled = "";
            colors = new int[0];
        }
        if (back == null || (bg != null && !bg.key.id.equals(back.id))) {
            wallpaper.setImageDrawable(null);
            bg = null;
        }
        if (top == null || (head != null && !head.key.id.equals(top.id))) {
            banner.setImageDrawable(null);
            head = null;
        }
        boolean newBg = back != null && (bg == null || !bg.key.equals(back));
        boolean newHead = top != null && (head == null || !head.key.equals(top));
        loading = newBg || newHead;
        boolean extract = !source.isEmpty() && !source.equals(sampled);
        if (!loading && !extract) return;
        task = IO.submit(() -> {
            try {
                Picture next = newBg ? render(back) : null;
                Picture nextHead = newHead ? render(top) : null;
                int[] samples = extract ? ThemeImages.colors(app, source) : null;
                MAIN.post(() -> {
                    if (!accept(ticket)) return;
                    if (next != null) wallpaper.setImageBitmap((bg = next).bitmap);
                    if (nextHead != null) banner.setImageBitmap((head = nextHead).bitmap);
                    if (samples != null) {
                        colors = samples;
                        sampled = source;
                    }
                    onState.run();
                });
            } catch (IOException | RuntimeException | OutOfMemoryError problem) {
                MAIN.post(() -> {
                    if (!accept(ticket)) return;
                    failed = true;
                    wallpaper.setImageDrawable(null);
                    banner.setImageDrawable(null);
                    bg = head = null;
                    onState.run();
                });
            }
        });
    }

    private Picture render(Layer key) throws IOException {
        return new Picture(key, ThemeImages.render(app, key.id, key.w, key.h, key.x, key.y, key.blur));
    }

    private boolean accept(int ticket) {
        if (generation != ticket) return false;
        task = null;
        loading = false;
        if (visible && ThemeSpec.allowed(getContext())) return true;
        hideImages();
        onState.run();
        return false;
    }

    private int dp(int value) { return Ui.dp(getContext(), value); }

    private TextView label(String text, int sp, int color, boolean strong) {
        TextView v = new TextView(getContext());
        v.setText(text);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setSingleLine();
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setIncludeFontPadding(false);
        if (strong) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    private LinearLayout row() {
        LinearLayout v = new LinearLayout(getContext());
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private TextView caption(String text, int sp, int color, boolean strong, int surface) {
        TextView v = label(text, sp, color, strong);
        if (surface != Color.TRANSPARENT) captions.add(new Caption(v, surface, color));
        return v;
    }

    private void icon(LinearLayout row, String key, int color, int surface) {
        ImageView v = new ImageView(getContext());
        if (surface != Color.TRANSPARENT) captions.add(new Caption(v, surface, color));
        v.setImageDrawable(new ToolbarIcons.Icon(key, color));
        v.setPadding(dp(5), dp(4), dp(5), dp(4));
        row.addView(v, dp(28), dp(26));
    }

    private void toolbar(String title) {
        LinearLayout bar = row();
        bar.setPadding(dp(4), 0, dp(6), 0);
        panel(bar, p.bar, 0);
        icon(bar, page == 0 ? "menu" : "back", Color.WHITE, p.bar);
        TextView text = caption(title, 13, Color.WHITE, true, p.bar);
        text.setPadding(dp(5), 0, 0, 0);
        bar.addView(text, Ui.lp(0, -2, 1));
        if (page == 0) {
            icon(bar, "sort", Color.WHITE, p.bar);
            icon(bar, "search", Color.WHITE, p.bar);
        }
        scene.addView(bar, -1, dp(32));
    }

    private void gallery() {
        toolbar("全部媒体");
        LinearLayout strip = row();
        strip.setPadding(dp(9), dp(9), dp(9), dp(9));
        scene.addView(strip, Ui.lp(-1, 0, 1));
        for (int i = 0; i < 4; i++) {
            FrameLayout tile = new FrameLayout(getContext());
            tile.addView(new Sample(getContext(), i));
            if (i == 1) {
                GradientDrawable border = Ui.roundRect(Color.TRANSPARENT, 0);
                border.setStroke(dp(2), p.fill);
                tile.setForeground(border);
                ImageView check = new ImageView(getContext());
                check.setPadding(dp(2), dp(2), dp(2), dp(2));
                check.setBackgroundColor(p.fill);
                check.setImageDrawable(new ToolbarIcons.Icon("check", p.onFill));
                tile.addView(check, new LayoutParams(dp(18), dp(18), Gravity.END | Gravity.TOP));
            }
            var lp = Ui.lp(0, -1, 1);
            if (i != 0) lp.leftMargin = dp(4);
            strip.addView(tile, lp);
        }
        LinearLayout actions = row();
        actions.setPadding(dp(12), 0, dp(8), 0);
        panel(actions, p.tone.card, 0);
        actions.addView(caption("已选择 1 张", 12, ink, true, p.tone.card), Ui.lp(0, -2, 1));
        icon(actions, "tag", muted, p.tone.card);
        icon(actions, "folder", muted, p.tone.card);
        icon(actions, "album", muted, p.tone.card);
        scene.addView(actions, -1, dp(32));
    }

    private void organize() {
        toolbar("图片堆叠");
        LinearLayout filters = row();
        filters.setPadding(dp(8), 0, dp(8), 0);
        chip(filters, "图片范围", false);
        chip(filters, "筛选", false);
        chip(filters, "快速整理", true);
        scene.addView(filters, -1, dp(34));

        LinearLayout group = row();
        panel(group, p.tone.card, 0);
        group.setPadding(dp(9), 0, dp(8), 0);
        group.addView(caption("分组 01 · 4 张", 11, ink, true, p.tone.card), Ui.lp(0, -2, 1));
        chip(group, "堆叠", true);
        chip(group, "忽略", false);
        scene.addView(group, -1, dp(28));

        LinearLayout tiles = row();
        tiles.setPadding(dp(8), dp(5), dp(8), dp(5));
        tiles.setWeightSum(5);
        for (int i = 0; i < 4; i++) {
            var lp = Ui.lp(0, -1, 1);
            if (i > 0) lp.leftMargin = dp(3);
            tiles.addView(new Sample(getContext(), i), lp);
        }
        scene.addView(tiles, Ui.lp(-1, 0, 1));
    }

    private void chip(LinearLayout parent, String text, boolean active) {
        TextView item = label(text, 11, active ? p.onFill : ink, active);
        item.setPadding(dp(6), 0, dp(6), 0);
        GradientDrawable shape = Ui.roundRect(active ? p.fill : p.tone.raised, dp(3));
        if (!active) shape.setStroke(dp(1), p.outline);
        item.setBackground(shape);
        var lp = Ui.lp(-2, -2);
        if (parent.getChildCount() > 0) lp.setMarginStart(dp(5));
        item.setMinHeight(dp(21));
        parent.addView(item, lp);
    }

    private void menu() {
        FrameLayout top = new FrameLayout(getContext());
        boolean decorated = visible && !spec.headerId().isEmpty();
        if (decorated) {
            top.setBackgroundColor(p.tone.drawer);
            top.addView(banner);
            TextView title = label("次元相册", 14, GalleryPalette.readable(ink, p.tone.drawer, light), true);
            title.setGravity(Gravity.START | Gravity.BOTTOM);
            title.setPaddingRelative(dp(8), 0, dp(8), dp(4));
            title.setBackground(ThemeSurface.bannerShade(p.tone.drawer, title));
            top.addView(title, new LayoutParams(-1, -1));
        } else {
            LinearLayout row = row();
            row.setPadding(dp(6), 0, dp(10), 0);
            panel(row, p.tone.card, 4);
            icon(row, "album", muted, p.tone.card);
            row.addView(caption("相册", 13, ink, true, p.tone.card), Ui.lp(0, -2, 1));
            row.addView(caption("24", 12, muted, false, p.tone.card));
            LayoutParams params = new LayoutParams(-1, -1);
            params.setMargins(dp(8), dp(9), dp(8), 0);
            top.addView(row, params);
        }
        scene.addView(top, Ui.lp(-1, 0, 1));
        LinearLayout tiles = row();
        tiles.setPadding(dp(8), dp(7), dp(8), dp(9));
        String[] names = {"全部媒体", "收藏夹", "图片堆叠"};
        String[] numbers = {"3,621", "87", "26"};
        String[] icons = {"photos", "heart", "imageStacks"};
        for (int i = 0; i < names.length; i++) {
            LinearLayout tile = new LinearLayout(getContext());
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER_VERTICAL);
            tile.setPadding(dp(2), 0, dp(7), dp(3));
            int solid = i == 0 ? p.soft : p.tone.tile;
            if (i == 0) {
                GradientDrawable selected = Ui.roundRect(solid, dp(4));
                selected.setStroke(dp(1), p.outline);
                tile.setBackground(selected);
            } else panel(tile, solid, 4);
            int surface = i == 0 ? Color.TRANSPARENT : solid;
            LinearLayout count = row();
            int color = i == 0 ? p.onSoft : muted;
            icon(count, icons[i], color, surface);
            TextView number = caption(numbers[i], 11, color, false, surface);
            number.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            count.addView(number, Ui.lp(0, -2, 1));
            tile.addView(count, -1, -2);
            TextView caption = caption(names[i], 11, i == 0 ? p.onSoft : ink, i == 0, surface);
            caption.setPadding(dp(6), 0, 0, 0);
            tile.addView(caption, -1, -2);
            var lp = Ui.lp(0, -1, 1);
            if (i > 0) lp.leftMargin = dp(5);
            tiles.addView(tile, lp);
        }
        scene.addView(tiles, -1, dp(getResources().getConfiguration().fontScale > 1.1f ? 74 : 66));
    }

    private void settings() {
        toolbar("设置");
        settingsRow("settings", "外观与主题", light ? "浅色" : "深色", 8);
        settingsRow("folder", "启动画面", "文件夹", 0);
    }

    private void settingsRow(String glyph, String title, String value, int top) {
        LinearLayout item = row();
        int surface = p.tone.card;
        item.setPadding(dp(5), 0, dp(12), 0);
        panel(item, surface, 5);
        icon(item, glyph, p.accent, surface);
        item.addView(caption(title, 13, ink, true, surface), Ui.lp(0, -2, 1));
        item.addView(caption(value, 11, muted, false, surface), -2, -2);
        var lp = Ui.lp(-1, 0, 1);
        lp.setMargins(dp(9), dp(top), dp(9), dp(8));
        scene.addView(item, lp);
    }

    /** Built-in landscape illustrations, deliberately independent of the user's photo collection. */
    private static final class Sample extends View {
        private static final int[][] SKIES = {
                {0xff5152a8, 0xffffb6ad, 0xff574575, 0xff292749},
                {0xff187aa3, 0xffffedcf, 0xff4b8a9a, 0xff125062},
                {0xff381b64, 0xffeb88ae, 0xff853560, 0xff421f4a},
                {0xff133567, 0xff81cdd2, 0xff296581, 0xff133654}};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path mountains = new Path();
        private final int index;
        private final LinearGradient sky;

        Sample(Context c, int index) {
            super(c);
            this.index = index;
            int[] colors = SKIES[index];
            sky = new LinearGradient(0, 0, 0, 82, colors[0], colors[1], Shader.TileMode.CLAMP);
        }
        @Override protected void onDraw(Canvas canvas) {
            canvas.scale(getWidth()/100f, getHeight()/100f);
            paint.setShader(sky);
            canvas.drawRect(0, 0, 100, 100, paint);
            paint.setShader(null);
            paint.setColor(0xfffff5df);
            canvas.drawCircle(index % 2 == 0 ? 70 : 28, 24 + index*4, index == 3 ? 6 : 11, paint);
            for (int layer = 0; layer < 2; layer++) {
                paint.setColor(SKIES[index][layer + 2]);
                mountains.rewind();
                mountains.moveTo(0, 100);
                for (int x = 0; x <= 10; x++) {
                    float peak = (float) Math.sin((x+index*2+layer)*.74);
                    mountains.lineTo(x*10, 58 + layer*20 + peak*14 - ((x+index)%3)*4);
                }
                mountains.lineTo(100, 100);
                canvas.drawPath(mountains, paint);
            }
            paint.setColor(0xfff7e6b9);
            for (int i = 0; i < 12; i++) {
                float x = 8 + (i*37 + index*13) % 84;
                canvas.drawRect(x, 86 + i%5, x+2, 87+i%5, paint);
            }
        }
    }
}
