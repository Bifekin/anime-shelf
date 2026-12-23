package com.animeshelf.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.security.AppLockActivity;
import com.animeshelf.app.security.AppLockManager;

import java.io.IOException;
import java.util.Map;

/** Mutable only while editing. No file I/O is needed to read the current appearance. */
final class ThemeSpec {
    static final String[] NAMES = {"星夜靛蓝", "樱雾粉", "苍空青瓷", "暮紫幻境", "极简纯黑", "F-Stop 经典"};
    // The two legacy percentages only fill missing fields when loading old presets.
    private record Recipe(String accent, String tone, int legacyMask, int legacyOpacity) {}
    private static final Recipe[] RECIPES = {
            new Recipe("indigo", "original", 70, 88), new Recipe("rose", "sakura", 64, 84),
            new Recipe("jade", "pine", 66, 85), new Recipe("iris", "violet", 62, 82),
            new Recipe("#8BA4FF", "black", 68, 100), new Recipe("graphite", "fstop", 72, 92)
    };
    private static final String REV = "themeLocalRevision";
    private static final String BG = "themeBackgroundId", HEAD = "themeHeaderId";
    private static final String ENABLED = "themeLocalEnabled", HEADER_MODE = "themeLocalHeaderMode";
    private static final String SCOPE = "themeWallpaperScope";
    private static final Object WRITER = new Object();

    String mode = "dark", accent = GalleryPalette.DEFAULT, tone = GalleryTone.DEFAULT;
    String background = "", header = "";
    boolean enabled, allPages, enhance = true;
    int headerMode, mask = 20, blur, opacity = 35;
    float bgX = .5f, bgY = .5f, headX = .5f, headY = .5f;
    private int recipe = -1;

    static ThemeSpec defaults() { return new ThemeSpec(); }

    ThemeSpec copy() {
        ThemeSpec s = defaults();
        s.mode = mode; s.accent = accent; s.tone = tone; s.recipe = recipe;
        s.background = background; s.header = header; s.headerMode = headerMode;
        s.allPages = allPages;
        s.enabled = enabled; s.enhance = enhance; s.mask = mask; s.blur = blur; s.opacity = opacity;
        s.bgX = bgX; s.bgY = bgY; s.headX = headX; s.headY = headY;
        return s;
    }

    boolean same(ThemeSpec other) {
        return other != null && mode.equals(other.mode) && accent.equals(other.accent)
                && tone.equals(other.tone) && background.equals(other.background)
                && header.equals(other.header) && headerMode == other.headerMode
                && enabled == other.enabled && allPages == other.allPages && enhance == other.enhance
                && mask == other.mask && blur == other.blur
                && opacity == other.opacity && bgX == other.bgX && bgY == other.bgY
                && headX == other.headX && headY == other.headY && selectedPreset() == other.selectedPreset();
    }

    void preset(int index) {
        Recipe r = RECIPES[index];
        recipe = index;
        accent = r.accent; tone = r.tone;
        if (index == 4) {
            enabled = false;
            headerMode = 0;
        }
    }

    int selectedPreset() {
        if (recipe < 0 || recipe >= RECIPES.length) return -1;
        Recipe r = RECIPES[recipe];
        return accent.equals(r.accent) && tone.equals(r.tone)
                && (recipe != 4 || (!enabled && headerMode == 0)) ? recipe : -1;
    }

    boolean hasBackground() { return enabled && !background.isEmpty(); }

    String headerId() {
        return switch (headerMode) {
            case 1 -> hasBackground() ? background : "";
            case 2 -> header;
            default -> "";
        };
    }

    static boolean allowed(Context c) {
        return !(c instanceof VaultActivity || c instanceof AppLockActivity || c instanceof ViewerActivity)
                && !HiddenPrefs.showHiddenInApp() && !AppLockManager.needsUnlock(c);
    }

    Context themed(Context c) {
        int night = BaseGalleryActivity.galleryNightMode(c.getApplicationContext(), mode);
        Configuration config = c.getResources().getConfiguration();
        if ((config.uiMode & Configuration.UI_MODE_NIGHT_MASK) == night) return c;
        Configuration draft = new Configuration(config);
        draft.uiMode = (draft.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night;
        return c.createConfigurationContext(draft);
    }

    GalleryPalette palette(Context c) { return new GalleryPalette(themed(c), accent, tone); }

    String summary(Context c) {
        String label = switch (mode) {
            case "dark" -> "深色";
            case "light" -> "浅色";
            default -> "跟随系统";
        };
        int index = selectedPreset();
        GalleryPalette colors = palette(c);
        return label + " · " + (index >= 0 ? NAMES[index] : colors.label + " / " + colors.tone.label);
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("display", 0); }

    static long revision(Context c) { return prefs(c).getLong(REV, 0L); }

    static boolean hasScope(Context c) { return prefs(c).contains(SCOPE); }

    static boolean hasArt(Context c, boolean drawer) {
        SharedPreferences p = prefs(c);
        return p.getBoolean(ENABLED, false) || (drawer && p.getInt(HEADER_MODE, 0) == 2);
    }

    // No URI, file handle, local crop or enabled state belongs to a portable backup.
    static boolean deviceOnly(String key) {
        return key.startsWith("themeLocal") || BG.equals(key) || HEAD.equals(key);
    }

    static void detachImages(Context c) { detachImages(c, prefs(c).edit()); }

    static void detachImages(Context c, SharedPreferences.Editor editor) {
        synchronized (WRITER) {
            for (String key : prefs(c).getAll().keySet()) if (deviceOnly(key)) editor.remove(key);
            // Retire orphaned images lazily, after the restore has been persisted.
            editor.putLong(REV, revision(c) + 1).apply();
        }
    }

    private static int number(Map<String, ?> m, String key, int fallback, int low, int high) {
        return m.get(key) instanceof Number n ? Math.max(low, Math.min(high, n.intValue())) : fallback;
    }

    private static float focus(Map<String, ?> m, String key) {
        float f = m.get(key) instanceof Number n ? n.floatValue() : .5f;
        return Float.isFinite(f) ? Math.max(0, Math.min(1, f)) : .5f;
    }

    private static String asset(Map<String, ?> m, String key) {
        return m.get(key) instanceof String s && ThemeImages.validId(s) ? s : "";
    }

    static ThemeSpec load(Context c) {
        Map<String, ?> m = prefs(c).getAll();
        ThemeSpec s = defaults();
        int index = number(m, "themeRecipe", -1, -1, RECIPES.length);
        if (index >= 0 && index < RECIPES.length) {
            s.recipe = index;
            s.accent = RECIPES[index].accent;
            s.tone = RECIPES[index].tone;
        }
        if (m.get("theme") instanceof String v && ("system".equals(v) || "light".equals(v))) s.mode = v;
        if (m.get(GalleryPalette.PREF) instanceof String v) s.accent = v;
        if (m.get(GalleryTone.PREF) instanceof String v) s.tone = v;
        s.background = asset(m, BG); s.header = asset(m, HEAD);
        s.enabled = Boolean.TRUE.equals(m.get(ENABLED)) && !s.background.isEmpty();
        s.allPages = "all".equals(m.get(SCOPE));
        s.headerMode = number(m, HEADER_MODE, 0, 0, 2);
        s.bgX = focus(m, "themeLocalX"); s.bgY = focus(m, "themeLocalY");
        s.headX = focus(m, "themeLocalHeadX"); s.headY = focus(m, "themeLocalHeadY");
        // A 316/317 config may be incomplete after a restore. An explicit zero still wins.
        if (!m.containsKey("themeEnhance") && (s.recipe >= 0 || !s.background.isEmpty()
                || !s.header.isEmpty() || m.containsKey("themeMask") || m.containsKey("themeBlur")
                || m.containsKey("themeOpacity"))) {
            s.mask = s.recipe >= 0 ? RECIPES[s.recipe].legacyMask : 68;
            s.opacity = s.recipe >= 0 ? RECIPES[s.recipe].legacyOpacity : 85;
            s.blur = 12;
        }
        s.mask = number(m, "themeMask", s.mask, 0, 100);
        s.blur = number(m, "themeBlur", s.blur, 0, 24);
        s.opacity = number(m, "themeOpacity", s.opacity, 0, 100);
        s.enhance = !Boolean.FALSE.equals(m.get("themeEnhance"));
        return s;
    }

    private SharedPreferences.Editor write(Context c, long rev) {
        return prefs(c).edit().putString("theme", mode).putString(GalleryPalette.PREF, accent)
                .putString(GalleryTone.PREF, tone).putInt("themeRecipe", selectedPreset())
                .putString(BG, background).putString(HEAD, header)
                .putBoolean(ENABLED, enabled).putInt(HEADER_MODE, headerMode)
                .putString(SCOPE, allPages ? "all" : "browse")
                .putFloat("themeLocalX", bgX).putFloat("themeLocalY", bgY)
                .putFloat("themeLocalHeadX", headX).putFloat("themeLocalHeadY", headY)
                .putInt("themeMask", mask).putInt("themeBlur", blur).putInt("themeOpacity", opacity)
                .putBoolean("themeEnhance", enhance)
                .putLong(REV, rev);
    }

    /** Worker only. Serialize switches with display restore. Never delete a live or uncommitted master. */
    void save(Context c) throws IOException {
        save(c, revision(c));
    }

    void save(Context c, long expectedRevision) throws IOException {
        synchronized (WRITER) {
            long old = revision(c);
            if (old != expectedRevision)
                throw new IOException("外观已在其他页面更改，请重新打开后编辑");
            ThemeSpec before = load(c);
            if (same(before)) return;
            if (hasBackground() && !(before.hasBackground() && background.equals(before.background)))
                ThemeImages.validate(c, background);
            if (headerMode == 2 && !header.isEmpty() && !header.equals(before.headerId()))
                ThemeImages.validate(c, header);
            if ((hasBackground() || !headerId().isEmpty()) && !allowed(c))
                throw new IOException("隐私保护已开启，暂时无法应用图片");
            if (!write(c, old + 1).commit()) {
                // SharedPreferences updates its in-memory view even when disk commit fails.
                before.write(c, old).commit();
                throw new IOException("外观保存失败，请检查存储空间");
            }
            ThemeImages.cleanup(c, before, this);
        }
    }
}
