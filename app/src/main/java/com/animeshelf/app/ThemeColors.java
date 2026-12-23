package com.animeshelf.app;

import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.*;

import java.util.Locale;

/** Preserve the app's named colors, including their toolbar and light/dark variants. */
final class ThemeColors {
    private ThemeColors() {}

    static int seed(String key) {
        for (var p : GalleryPalette.OPTIONS) if (p.key().equals(key)) return p.seed();
        return key != null && key.matches("#[a-fA-F0-9]{6}")
                ? Color.parseColor(key) : GalleryPalette.OPTIONS.get(0).seed();
    }

    static String hex(int color) { return String.format(Locale.ROOT, "#%06X", color & 0xffffff); }

    static String accentKey(int color) {
        for (var p : GalleryPalette.OPTIONS) if (p.seed() == color) return p.key();
        return hex(color);
    }

    static void show(ThemeStudioActivity host, boolean tone) {
        ThemeSpec draft = host.draft();
        SearchStyle s = new SearchStyle(host);
        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(s.dp(20), s.dp(14), s.dp(20), s.dp(8));
        SearchWrap options = new SearchWrap(host);
        body.addView(options, -1, -2);
        TextView label = s.text("自定义色值", 13, s.muted, true);
        label.setPadding(0, s.dp(18), 0, s.dp(8));
        body.addView(label);
        EditText input = new EditText(host);
        input.setContentDescription("自定义色值");
        input.setHint("#RRGGBB");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7)});
        input.setSelectAllOnFocus(true);
        String current = tone ? draft.tone : draft.accent;
        if (current.startsWith("#")) input.setText(current);
        s.searchField(input);
        body.addView(input, -1, -2);
        ScrollView scroll = new ScrollView(host);
        scroll.addView(body, -1, -2);
        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(tone ? "背景色调" : "主题色").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("使用色值", null).create();
        java.util.function.Consumer<String> choose = k -> {
            if (tone) draft.tone = k;
            else draft.accent = k;
            dialog.dismiss();
            host.refresh();
        };
        if (tone) {
            for (var value : GalleryTone.OPTIONS) {
                ThemeSpec candidate = draft.copy();
                candidate.tone = value.key();
                option(host, options, value.title(), candidate.palette(host).tone.page,
                        value.key().equals(current), () -> choose.accept(value.key()));
            }
        } else {
            for (var value : GalleryPalette.OPTIONS) {
                option(host, options, value.title(), value.seed(),
                        value.key().equals(current), () -> choose.accept(value.key()));
            }
        }
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = input.getText().toString().trim();
            if (!text.matches("#?[a-fA-F0-9]{6}")) {
                input.setError("请输入六位十六进制色值");
                return;
            }
            int color = Color.parseColor(text.startsWith("#") ? text : "#" + text);
            choose.accept(tone ? hex(color) : accentKey(color));
        });
        ActionStyle.dialog(dialog, false);
    }

    private static void option(ThemeStudioActivity host, SearchWrap row, String label, int color,
                               boolean current, Runnable action) {
        Button b = Ui.button(host, label);
        ActionStyle.choice(b, current);
        host.swatch(b, color, 14);
        b.setOnClickListener(v -> action.run());
        row.addView(b, -2, -2);
    }
}
