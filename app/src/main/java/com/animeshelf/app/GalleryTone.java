package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static com.animeshelf.app.GalleryPalette.opaqueBlend;

import java.util.List;
import java.util.Locale;

/** Surface colors are independent of the accent and of the system day/night setting. */
final class GalleryTone {
    static final String PREF = "galleryBackground";
    static final String DEFAULT = "original";
    static final int FSTOP_BLUE = 0xff303f79;
    record Preset(String key, String title, int dark, int light) {}
    static final List<Preset> OPTIONS = List.of(
            new Preset(DEFAULT, "原始色调", 0, 0),
            new Preset("fstop", "F-Stop 默认蓝", FSTOP_BLUE, 0xffeef1fb),
            new Preset("charcoal", "中性深灰", 0xff191919, 0xffefefef),
            new Preset("black", "纯黑 / 纯白", Color.BLACK, Color.WHITE),
            new Preset("warm", "暖砂灰", 0xff201b17, 0xfff7f1e8),
            new Preset("pine", "雾松绿", 0xff101e1c, 0xffeaf4ef),
            new Preset("sakura", "樱雾粉", 0xff1b141d, 0xfffff5f7),
            new Preset("violet", "暮紫幻境", 0xff161324, 0xfff5f3ff));

    final String key, label;
    final int page, drawer, card, raised, edge, settings, tile, tileBorder, divider;
    final boolean original;

    static String stored(Context c) {
        return c.getSharedPreferences("display", 0).getString(PREF, DEFAULT);
    }

    static GalleryTone of(Context c) { return GalleryPalette.of(c).tone; }

    // Use the gallery preference for the bars, even when the viewer's own configuration
    // is dark for photo/video overlays. Resolve once per Activity, never on each swipe.
    static int viewerBar(ViewerActivity a) {
        GalleryTone active = of(a);
        String mode = a.getSharedPreferences("display", 0).getString("theme", "dark");
        int night = BaseGalleryActivity.galleryNightMode(a.getApplicationContext(), mode);
        if (night != Configuration.UI_MODE_NIGHT_NO) return active.viewerBar();
        Configuration light = new Configuration(a.getResources().getConfiguration());
        light.uiMode = (light.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night;
        return new GalleryTone(a.createConfigurationContext(light), active.key).viewerBar();
    }

    int viewerBar() {
        return "fstop".equals(key) ? FSTOP_BLUE : page;
    }

    static int barInk(int surface) {
        return GalleryPalette.foreground(surface) == Color.WHITE ? Color.WHITE : 0xff172131;
    }

    GalleryTone(Context c, String selection) {
        boolean light = Ui.isLight(c);
        Preset preset = OPTIONS.get(0);
        for (var item : OPTIONS) if (item.key.equals(selection)) preset = item;
        if (selection != null && selection.matches("#[a-fA-F0-9]{6}")) {
            int color = Color.parseColor(selection);
            preset = new Preset(selection, "自定义 " + selection, color, color);
        }
        key = preset.key;
        label = preset.title;
        original = DEFAULT.equals(key);
        if (original) {
            page = c.getColor(R.color.ink);
            drawer = c.getColor(R.color.drawer_bg);
            card = c.getColor(R.color.surface);
            raised = c.getColor(R.color.surface2);
            edge = c.getColor(R.color.line);
            settings = c.getColor(R.color.settings_background);
            tile = c.getColor(R.color.drawer_tile);
            tileBorder = c.getColor(R.color.drawer_tile_border);
            divider = c.getColor(R.color.drawer_divider);
            return;
        }
        int seed = light ? preset.light : preset.dark;
        int base = seed;
        if (seed == FSTOP_BLUE && !light) {
            // This preset preserves the exact blue used by the original full-screen viewer.
            page = drawer = settings = seed;
            card = tile = opaqueBlend(base, Color.BLACK, .20f);
            raised = opaqueBlend(base, Color.BLACK, .15f);
            edge = tileBorder = divider = opaqueBlend(base, Color.WHITE, .22f);
            return;
        }
        // Limit brightness to preserve the current mode and contrast of secondary labels.
        for (int n = 1; n <= 40 && (light ? Color.luminance(base) < .84 : Color.luminance(base) > .016); n++)
            base = opaqueBlend(seed, light ? Color.WHITE : Color.BLACK, n / 40f);
        page = drawer = settings = base;
        card = tile = opaqueBlend(base, Color.WHITE, light ? .78f : .055f);
        raised = opaqueBlend(base, light ? Color.BLACK : Color.WHITE, light ? .035f : .085f);
        edge = tileBorder = divider = opaqueBlend(base, light ? Color.BLACK : Color.WHITE, .15f);
    }

    static void choose(Activity a) {
        SearchStyle ui = new SearchStyle(a);
        var colors = GalleryPalette.of(a);
        var body = TagUi.column(a);
        body.setPadding(ui.side, ui.dp(8), ui.side, 0);
        var preview = TagUi.column(a);
        preview.setTag("tonePreview");
        TextView menuTitle = ui.text("主菜单", 13, ui.muted, true);
        preview.addView(menuTitle);
        var tiles = ui.row();
        tiles.setBaselineAligned(false);
        tiles.setPadding(0, ui.dp(8), 0, 0);
        String[] names = {"相册", "文件夹", "标签组"};
        String[] icons = {"collection", "folder", "tag"};
        for (int i = 0; i < names.length; i++) {
            TextView tile = ui.text(names[i], 13, i == 0 ? colors.accent : ui.ink, false);
            tile.setGravity(Gravity.CENTER);
            var icon = ui.drawable(icons[i], tile.getCurrentTextColor());
            icon.setBounds(0, 0, ui.dp(18), ui.dp(18));
            tile.setCompoundDrawables(null, icon, null, null);
            tile.setCompoundDrawablePadding(ui.dp(4));
            tile.setMinimumHeight(ui.dp(60));
            var lp = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) lp.setMarginStart(ui.dp(6));
            tiles.addView(tile, lp);
        }
        preview.addView(tiles);
        var viewer = ui.text("大图工具栏", 13, ui.ink, true);
        viewer.setTag("toneViewerPreview");
        viewer.setGravity(Gravity.CENTER_VERTICAL);
        viewer.setCompoundDrawablePadding(ui.dp(8));
        viewer.setMinimumHeight(ui.dp(36));
        var lpBar = new LinearLayout.LayoutParams(-1, -2);
        lpBar.topMargin = ui.dp(8);
        preview.addView(viewer, lpBar);
        var previewParams = new LinearLayout.LayoutParams(-1, -2);
        previewParams.bottomMargin = ui.dp(8);
        body.addView(preview, previewParams);
        var list = TagUi.column(a);
        body.addView(list);
        EditText input = new EditText(a);
        input.setTag("customBackground");
        input.setHint("自定义背景  #RRGGBB");
        ui.searchField(input);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        body.addView(input);
        var note = ui.text("", 12, ui.muted, false);
        note.setTextColor(GalleryPalette.readable(ui.muted, colors.tone.page, Ui.isLight(a)));
        note.setPadding(0, ui.dp(8), 0, 0);
        body.addView(note);
        GalleryTone[] chosen = {colors.tone};
        Runnable refresh = () -> {
            GalleryTone tone = chosen[0];
            preview.setBackground(ui.shape(tone.drawer, 8, tone.tileBorder));
            menuTitle.setTextColor(GalleryPalette.readable(ui.muted, tone.drawer, Ui.isLight(a)));
            preview.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(12));
            for (int i = 0; i < tiles.getChildCount(); i++) {
                var tile = (TextView) tiles.getChildAt(i);
                boolean active = i == 0;
                tile.setBackground(ui.shape(colors.menuFill(a, tone, active), 6, colors.menuBorder(a, tone, active)));
                tile.setPadding(0, ui.dp(10), 0, ui.dp(8));
                tile.setTextColor(active ? colors.menuAccent(a, tone) : a.getColor(R.color.drawer_text));
                tile.getCompoundDrawables()[1].setTint(active ? colors.menuAccent(a, tone) : a.getColor(R.color.drawer_icon));
            }
            int ink = barInk(tone.viewerBar());
            viewer.setTextColor(ink);
            viewer.setBackground(ui.shape(tone.viewerBar(), 4, tone.tileBorder));
            viewer.setPaddingRelative(ui.dp(10), 0, ui.dp(10), 0);
            var back = ui.drawable("back", ink);
            var more = ui.drawable("more", ink);
            back.setBounds(0, 0, ui.dp(17), ui.dp(17));
            more.setBounds(0, 0, ui.dp(17), ui.dp(17));
            viewer.setCompoundDrawablesRelative(back, null, more, null);
            for (int i = 0; i < list.getChildCount(); i++) {
                var row = (TextView) list.getChildAt(i);
                boolean active = tone.key.equals(row.getTag());
                row.setSelected(active);
                row.setTextColor(active ? colors.onSoft : ui.ink);
                ui.surface(row, active ? colors.soft : ui.bg, 4, active ? colors.outline : 0);
                row.setPadding(ui.dp(10), 0, ui.dp(10), 0);
            }
            String pageHex = String.format(Locale.ROOT, "#%06X", tone.page & 0xffffff);
            String barHex = String.format(Locale.ROOT, "#%06X", tone.viewerBar() & 0xffffff);
            note.setText("图库 " + pageHex + "  ·  大图栏 " + barHex + "\n背景亮度随明暗模式调整，按键主题色保持不变。");
        };
        for (var option : OPTIONS) {
            GalleryTone sample = new GalleryTone(a, option.key);
            TextView row = ui.text(option.title, 14, ui.ink, false);
            row.setTag(option.key);
            row.setFocusable(true);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(ui.dp(42));
            var swatch = ui.shape(sample.drawer, 4, ui.outline);
            swatch.setBounds(0, 0, ui.dp(24), ui.dp(24));
            row.setCompoundDrawablesRelative(swatch, null, null, null);
            row.setCompoundDrawablePadding(ui.dp(12));
            row.setOnClickListener(v -> {
                input.setText("");
                input.clearFocus();
                chosen[0] = sample;
                refresh.run();
            });
            list.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        if (chosen[0].key.startsWith("#")) input.setText(chosen[0].key);
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable text) {
                input.setError(null);
                String value = text.toString().trim();
                if (value.isEmpty()) chosen[0] = new GalleryTone(a, DEFAULT);
                else if (value.matches("#?[a-fA-F0-9]{6}"))
                    chosen[0] = new GalleryTone(a, "#" + value.replace("#", "").toUpperCase(Locale.ROOT));
                else return;
                refresh.run();
            }
        });
        refresh.run();
        ScrollView scroll = new ScrollView(a);
        scroll.addView(body);
        AlertDialog dialog = new GalleryDialogBuilder(a).setTitle("背景色调").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("应用", null).show();
        ui.dialog(dialog);
        dialog.getButton(-1).setOnClickListener(v -> {
            String value = input.getText().toString().trim();
            if (!value.isEmpty() && !value.matches("#?[a-fA-F0-9]{6}")) {
                input.setError("请输入 6 位十六进制色值");
                return;
            }
            dialog.dismiss();
            if (chosen[0].key.equals(stored(a))) return;
            a.getSharedPreferences("display", 0).edit().putString(PREF, chosen[0].key).apply();
            a.recreate();
        });
    }
}
