package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class RotateSheet {
    private final Activity activity;
    private final Dialog dialog;
    private final ZoomImageView preview;
    private final ImageTransformEngine.Source source;
    private final Runnable updated;
    private final TextView status;
    private final CheckBox copy, compatible;
    private ImageOrientation transform = ImageOrientation.NORMAL;

    static void show(Activity activity, Models.MediaItem item, ZoomImageView preview, Runnable updated) {
        Context context = activity.getApplicationContext();
        TaskUi.load(activity, "读取图片方向",
                () -> ImageTransformEngine.inspect(context, item),
                source -> new RotateSheet(activity, preview, source, updated).show());
    }

    private RotateSheet(Activity activity, ZoomImageView preview, ImageTransformEngine.Source source, Runnable updated) {
        this.activity = activity;
        this.preview = preview;
        this.source = source;
        this.updated = updated;
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 12), Ui.dp(activity, 12), Ui.dp(activity, 12));
        sheet.setBackgroundColor(activity.getColor(R.color.surface2));
        status = Ui.muted(activity, "旋转与翻转");
        status.setPadding(Ui.dp(activity, 6), 0, 0, Ui.dp(activity, 6));
        sheet.addView(status);
        LinearLayout turns = new LinearLayout(activity);
        add(turns, "左转 90°", () -> change(ImageOrientation.LEFT));
        add(turns, "右转 90°", () -> change(ImageOrientation.RIGHT));
        add(turns, "180°", () -> change(ImageOrientation.HALF));
        sheet.addView(turns);
        LinearLayout flips = new LinearLayout(activity);
        add(flips, "水平翻转", () -> change(ImageOrientation.HORIZONTAL));
        add(flips, "垂直翻转", () -> change(ImageOrientation.VERTICAL));
        add(flips, "重置", () -> {
            transform = ImageOrientation.NORMAL;
            refreshPreview();
        });
        sheet.addView(flips);

        copy = new CheckBox(activity);
        copy.setText(source.item().hidden ? "另存隐藏副本" : "另存副本");
        copy.setChecked(!source.canOverwrite(source.format()));
        copy.setEnabled(source.canOverwrite(source.format()));
        copy.setOnCheckedChangeListener((button, checked) -> refreshStatus());
        sheet.addView(copy);
        compatible = new CheckBox(activity);
        compatible.setText("兼容模式：重写像素");
        compatible.setOnCheckedChangeListener((button, checked) -> refreshStatus());
        if (source.jpeg()) sheet.addView(compatible);
        LinearLayout actions = new LinearLayout(activity);
        add(actions, "取消", dialog::dismiss);
        add(actions, "应用", this::apply);
        sheet.addView(actions);

        dialog.setContentView(sheet);
        dialog.setOnDismissListener(d -> resetPreview());
    }

    private void show() {
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        refreshStatus();
    }

    private void add(LinearLayout row, String label, Runnable action) {
        Button button = Ui.button(activity, label);
        row.addView(button, new LinearLayout.LayoutParams(0, Ui.dp(activity, 46), 1));
        button.setOnClickListener(v -> action.run());
    }

    private void change(ImageOrientation action) {
        transform = transform.then(action);
        refreshPreview();
    }

    private void refreshStatus() {
        String save = copy.isChecked() ? "另存副本" : "覆盖原图";
        String encoding = source.jpeg() ? (compatible.isChecked() ? " · 重写像素" : " · EXIF 无损") : "";
        status.setText("旋转与翻转 · " + save + encoding);
    }

    private void refreshPreview() {
        float fit = 1;
        Drawable drawable = preview.getDrawable();
        if (transform.swapsAxes() && drawable != null && preview.getWidth() > 0 && preview.getHeight() > 0
                && drawable.getIntrinsicWidth() > 0 && drawable.getIntrinsicHeight() > 0) {
            RectF image = new RectF(0, 0, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
            preview.getImageMatrix().mapRect(image);
            if (image.width() > 0 && image.height() > 0)
                fit = Math.min(1, Math.min(preview.getWidth() / image.height(), preview.getHeight() / image.width()));
        }
        preview.animate().rotation(transform.degrees()).scaleX(transform.mirrored() ? -fit : fit)
                .scaleY(fit).setDuration(160).start();
        refreshStatus();
    }

    private void resetPreview() {
        preview.animate().cancel();
        preview.setRotation(0);
        preview.setScaleX(1);
        preview.setScaleY(1);
    }

    private void apply() {
        if (transform == ImageOrientation.NORMAL) {
            Ui.toast(activity, "请选择旋转或翻转");
            return;
        }
        ImageOrientation operation = transform;
        boolean overwrite = !copy.isChecked(), lossless = !compatible.isChecked();
        ImageTransformEngine.Format format = source.format() == null
                ? ImageTransformEngine.Format.PNG : source.format();
        Context context = activity.getApplicationContext();
        dialog.dismiss();
        TaskUi.result(activity, "保存旋转", progress -> ImageTransformEngine.save(context, source,
                new RectF(ImageTransformEngine.FULL), operation, format, overwrite, source.item().hidden,
                lossless, "rotate", progress), result -> {
            updated.run();
            Ui.toast(context, result.message(overwrite));
        });
    }

    static void batch(Activity activity, List<Long> ids, Runnable updated) {
        String[] labels = {"向左旋转 90°", "向右旋转 90°", "旋转 180°"};
        ImageOrientation[] actions = {ImageOrientation.LEFT, ImageOrientation.RIGHT, ImageOrientation.HALF};
        new AlertDialog.Builder(activity).setTitle("旋转所选图片（覆盖原图）")
                .setItems(labels, (dialog, which) -> rotateBatch(activity, ids, actions[which], updated))
                .setNegativeButton("取消", null).show();
    }

    private static void rotateBatch(Activity activity, List<Long> ids, ImageOrientation operation, Runnable updated) {
        Context context = activity.getApplicationContext();
        List<Long> selected = new ArrayList<>(ids);
        TaskUi.run(activity, "批量旋转", progress -> {
            AppDatabase db = AppDatabase.get(context);
            int done = 0, skipped = 0;
            List<String> errors = new ArrayList<>();
            for (int i = 0; i < selected.size() && !progress.cancelled; i++) {
                Models.MediaItem item = db.getMedia(selected.get(i));
                progress.set("正在处理 " + (i + 1) + " / " + selected.size());
                if (item == null || item.offline || item.video || db.mediaState(item.id) != 0) {
                    skipped++;
                    continue;
                }
                try {
                    ImageTransformEngine.Source source = ImageTransformEngine.inspect(context, item);
                    if (!source.canOverwrite(source.format())) {
                        skipped++;
                        continue;
                    }
                    ImageTransformEngine.save(context, source, new RectF(ImageTransformEngine.FULL), operation,
                            source.format(), true, false, true, "rotate", progress);
                    done++;
                } catch (Exception error) {
                    if (progress.cancelled) break;
                    skipped++;
                    if (errors.size() < 3) errors.add(item.name + "：" + SidecarManager.message(error));
                }
            }
            String summary = "已旋转 " + done + " 张，跳过 " + skipped + " 项";
            if (progress.cancelled) summary += "，已停止";
            return errors.isEmpty() ? summary : summary + "\n" + String.join("\n", errors);
        }, updated);
    }
}
