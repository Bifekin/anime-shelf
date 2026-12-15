package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.graphics.*;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.*;

import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;

final class TagColors {
    private static final java.util.regex.Pattern HEX = java.util.regex.Pattern.compile("[0-9a-fA-F]{6}");
    private static final int[] PALETTE = {
            0xffd06de7, 0xffa88af2, 0xff7e9eeb, 0xff5eafe8, 0xff22c1dd, 0xff32b5c3,
            0xff43bfa0, 0xff65bb69, 0xff84b94d, 0xffa7bf38, 0xffd7b94e, 0xffeba835,
            0xffdf8949, 0xffe57d66, 0xffdf748c, 0xffc65d98, 0xff9c82ca, 0xff72abc9
    };
    private TagColors() {}

    static int parse(String value) {
        if (value == null) return 0;
        String hex = value.trim();
        if (hex.startsWith("#")) hex = hex.substring(1);
        return HEX.matcher(hex).matches() ? 0xff000000 | Integer.parseInt(hex, 16) : 0;
    }

    static String hex(int color) { return String.format(Locale.ROOT, "#%06X", color & 0xffffff); }

    static int randomColor() { return PALETTE[ThreadLocalRandom.current().nextInt(PALETTE.length)]; }

    static int resolvedColor(long id, int storedColor) {
        if (storedColor != 0) return storedColor;
        int idx = (int) (Math.abs(id * 2654435761L) % PALETTE.length);
        return PALETTE[idx];
    }

    static void fillMissing(SQLiteDatabase db) {
        db.beginTransaction();
        try (Cursor tags = db.rawQuery("SELECT id,color FROM tags ORDER BY id", null);
             SQLiteStatement update = db.compileStatement("UPDATE tags SET color=? WHERE id=?")) {
            while (tags.moveToNext()) {
                if (parse(tags.getString(1)) != 0) continue;
                update.bindString(1, hex(randomColor()));
                update.bindLong(2, tags.getLong(0));
                update.executeUpdateDelete();
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    static boolean save(AppDatabase db, long id, int color) {
        ContentValues values = new ContentValues();
        values.put("color", hex(color == 0 ? randomColor() : color));
        boolean updated = db.getWritableDatabase().update("tags", values, "id=?", new String[]{Long.toString(id)}) == 1;
        if (updated) TagCatalogCache.invalidate();
        return updated;
    }

    static int saveBatch(AppDatabase db, java.util.Collection<Long> ids, int color) {
        if (ids == null || ids.isEmpty()) return 0;
        java.util.List<Long> unique = new java.util.ArrayList<>(ids.size());
        java.util.Set<Long> seen = new java.util.HashSet<>(ids.size() * 2);
        for (Long id : ids) {
            if (id != null && id > 0 && seen.add(id)) unique.add(id);
        }
        if (unique.isEmpty()) return 0;
        String hexValue = hex(color == 0 ? randomColor() : color);
        SQLiteDatabase sql = db.getWritableDatabase();
        sql.beginTransactionNonExclusive();
        int updated = 0;
        try {
            final int chunk = 500;
            for (int start = 0; start < unique.size(); start += chunk) {
                int end = Math.min(start + chunk, unique.size());
                int size = end - start;
                Object[] args = new Object[size + 2];
                args[0] = hexValue;
                for (int i = 0; i < size; i++) args[i + 1] = unique.get(start + i);
                args[size + 1] = hexValue;
                sql.execSQL("UPDATE tags SET color=? WHERE id IN(" + BulkMetadataEdit.marks(size)
                        + ") AND COALESCE(color,'')<>?", args);
                try (Cursor c = sql.rawQuery("SELECT changes()", null)) {
                    if (c.moveToFirst()) updated += c.getInt(0);
                }
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        if (updated > 0) TagCatalogCache.invalidate();
        return updated;
    }

    static void migrateGroups(SQLiteDatabase db) {
        db.beginTransaction();
        try {
            try (Cursor rows = db.rawQuery("SELECT i.tag_id,MIN(g.chip_color) FROM tag_group_items i "
                    + "JOIN tag_groups g ON g.id=i.group_id WHERE g.chip_color<>0 "
                    + "GROUP BY i.tag_id HAVING COUNT(DISTINCT g.chip_color)=1", null)) {
                while (rows.moveToNext()) db.execSQL("UPDATE tags SET color=? WHERE id=? AND (color IS NULL OR color='')",
                        new Object[]{hex(rows.getInt(1)), rows.getLong(0)});
            }
            db.execSQL("UPDATE tag_groups SET chip_color=0 WHERE chip_color<>0");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    static void edit(Activity activity, long id, IntConsumer saved) {
        AppDatabase db = AppDatabase.get(activity);
        Models.Tag tag = db.getTag(id);
        if (tag == null) { Ui.toast(activity, "标签已不存在"); return; }
        choose(activity, tag.name, tag.color, value -> TaskUi.notice(activity, "保存标签颜色", progress -> {
            if (!save(db, id, value)) throw new IllegalArgumentException("标签已不存在");
            return "标签颜色已更新";
        }, () -> saved.accept(value)));
    }

    static void choose(Activity activity, String name, int initial, IntConsumer saved) {
        LinearLayout panel = TagUi.column(activity);
        panel.setPadding(Ui.dp(activity, 18), 0, Ui.dp(activity, 18), Ui.dp(activity, 8));
        TextView preview = Ui.button(activity, name);
        panel.addView(preview, new LinearLayout.LayoutParams(-1, Ui.dp(activity, 44)));
        Wheel wheel = new Wheel(activity);
        int diameter = Ui.dp(activity, Math.max(132, Math.min(232, activity.getResources().getConfiguration().screenHeightDp / 3)));
        LinearLayout.LayoutParams wheelSize = new LinearLayout.LayoutParams(diameter, diameter);
        wheelSize.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(wheel, wheelSize);
        SeekBar brightness = new SeekBar(activity);
        brightness.setMax(100);
        brightness.setContentDescription("亮度");
        panel.addView(brightness);
        EditText exact = TagUi.field(activity, "颜色值（可选）");
        exact.setSingleLine(true);
        panel.addView(exact);
        boolean[] updating = {false};
        Runnable sync = () -> {
            updating[0] = true;
            int color = Color.HSVToColor(wheel.hsv);
            exact.setText(hex(color));
            brightness.setProgress(Math.round(wheel.hsv[2] * 100));
            TagChipStyle.applyColorPreview(preview, color);
            wheel.invalidate();
            updating[0] = false;
        };
        wheel.changed = sync;
        Color.colorToHSV(initial == 0 ? randomColor() : initial, wheel.hsv);
        sync.run();
        brightness.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
            public void onProgressChanged(SeekBar bar, int level, boolean fromUser) {
                if (!updating[0]) { wheel.hsv[2] = level / 100f; sync.run(); }
            }
        });
        exact.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable text) {
                int color = parse(text.toString());
                if (updating[0] || color == 0) return;
                updating[0] = true;
                Color.colorToHSV(color, wheel.hsv);
                brightness.setProgress(Math.round(wheel.hsv[2] * 100));
                TagChipStyle.applyColorPreview(preview, color);
                wheel.invalidate();
                updating[0] = false;
            }
        });
        AlertDialog dialog = new GalleryDialogBuilder(activity).setTitle("标签颜色").setView(panel)
                .setNeutralButton("随机换色", null)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                int current = Color.HSVToColor(wheel.hsv);
                int color;
                do { color = randomColor(); } while (color == current);
                Color.colorToHSV(color, wheel.hsv);
                sync.run();
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                int color = parse(exact.getText().toString());
                if (color == 0) { exact.setError("请输入有效的六位颜色值"); return; }
                dialog.dismiss();
                saved.accept(color);
            });
        });
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();
    }

    private static final class Wheel extends View {
        final float[] hsv = {0, 1, 1};
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Shader hue, saturation;
        Runnable changed = () -> {};
        float centerX, centerY, radius;

        Wheel(Context context) { super(context); setTag("tag-color-wheel"); setContentDescription("色轮"); setClickable(true); }

        @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
            centerX = w / 2f;
            centerY = h / 2f;
            radius = Math.max(1, Math.min(centerX, centerY) - Ui.dp(getContext(), 8));
            hue = new SweepGradient(centerX, centerY, new int[]{Color.RED, Color.YELLOW, Color.GREEN,
                    Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED}, null);
            saturation = new RadialGradient(centerX, centerY, radius, Color.WHITE, 0x00ffffff, Shader.TileMode.CLAMP);
        }

        @Override protected void onDraw(Canvas canvas) {
            paint.setShader(hue);
            canvas.drawCircle(centerX, centerY, radius, paint);
            paint.setShader(saturation);
            canvas.drawCircle(centerX, centerY, radius, paint);
            paint.setShader(null);
            paint.setColor(Color.argb(Math.round((1 - hsv[2]) * 255), 0, 0, 0));
            canvas.drawCircle(centerX, centerY, radius, paint);
            double angle = Math.toRadians(hsv[0]);
            float x = centerX + (float) Math.cos(angle) * radius * hsv[1];
            float y = centerY + (float) Math.sin(angle) * radius * hsv[1];
            paint.setColor(Color.BLACK);
            canvas.drawCircle(x, y, Ui.dp(getContext(), 7), paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(x, y, Ui.dp(getContext(), 5), paint);
            paint.setColor(Color.HSVToColor(hsv));
            canvas.drawCircle(x, y, Ui.dp(getContext(), 3), paint);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_CANCEL) return true;
            if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP)
                return super.onTouchEvent(event);
            float x = event.getX() - centerX, y = event.getY() - centerY;
            hsv[0] = ((float) Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
            hsv[1] = Math.min(1, (float) Math.hypot(x, y) / radius);
            changed.run();
            if (action == MotionEvent.ACTION_UP) performClick();
            return true;
        }

        @Override public boolean performClick() { super.performClick(); return true; }
    }
}
