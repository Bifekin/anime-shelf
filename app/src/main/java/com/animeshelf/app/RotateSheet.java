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
    private final CheckBox copy, compatible, stackCopy;
    private ImageOrientation transform = ImageOrientation.NORMAL;
    private float visualRotation;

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
            refreshPreview(null);
        });
        sheet.addView(flips);

        copy = new CheckBox(activity);
        copy.setText(source.item().hidden ? "另存隐藏副本" : "另存副本");
        copy.setChecked(!source.canOverwrite(source.format()));
        copy.setEnabled(source.canOverwrite(source.format()));
        copy.setOnCheckedChangeListener((button, checked) -> refreshStatus());
        sheet.addView(copy);
        stackCopy = StackUi.copyOption(activity);
        sheet.addView(stackCopy);
        compatible = new CheckBox(activity);
        compatible.setText("兼容模式：重写像素");
        compatible.setOnCheckedChangeListener((button, checked) -> refreshStatus());
        if (source.jpeg()) {
            sheet.addView(compatible);
            TextView hint = Ui.muted(activity, "默认只改 JPEG 方向标记，无损且更快。外部软件仍显示歪斜时可勾选。");
            hint.setPadding(Ui.dp(activity, 8), 0, Ui.dp(activity, 8), Ui.dp(activity, 8));
            sheet.addView(hint);
        }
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
        refreshPreview(action);
    }

    private void refreshStatus() {
        stackCopy.setVisibility(copy.isChecked() ? android.view.View.VISIBLE : android.view.View.GONE);
        String save = copy.isChecked() ? "另存副本" : "覆盖原图";
        String encoding = source.jpeg() ? (compatible.isChecked() ? " · 重写像素" : " · EXIF 无损") : "";
        status.setText("旋转与翻转 · " + save + encoding);
    }

    static float shortestDelta(float current, int target, ImageOrientation action) {
        float normalized = ((current % 360f) + 360f) % 360f;
        float delta = target - normalized;
        if (delta > 180f) delta -= 360f;
        else if (delta < -180f) delta += 360f;
        if (action == ImageOrientation.HALF && delta == -180f) return 180f;
        return delta;
    }

    private void refreshPreview(ImageOrientation action) {
        float fit = 1;
        Drawable drawable = preview.getDrawable();
        if (transform.swapsAxes() && drawable != null && preview.getWidth() > 0 && preview.getHeight() > 0
                && drawable.getIntrinsicWidth() > 0 && drawable.getIntrinsicHeight() > 0) {
            RectF image = new RectF(0, 0, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
            preview.getImageMatrix().mapRect(image);
            if (image.width() > 0 && image.height() > 0)
                fit = Math.min(1, Math.min(preview.getWidth() / image.height(), preview.getHeight() / image.width()));
        }
        visualRotation += shortestDelta(visualRotation, transform.degrees(), action);
        float rendered = preview.getRotation();
        if (Math.abs(visualRotation - rendered) > 180f)
            visualRotation = rendered + shortestDelta(rendered, transform.degrees(), action);
        preview.animate().rotation(visualRotation).scaleX(transform.mirrored() ? -fit : fit)
                .scaleY(fit).setDuration(160).start();
        refreshStatus();
    }

    private void resetPreview() {
        preview.animate().cancel();
        visualRotation = 0f;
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
        boolean stack = !overwrite && StackUi.copyPreference(activity, stackCopy);
        dialog.dismiss();
        TaskUi.result(activity, "保存旋转", progress -> {
            ImageTransformEngine.Result result = ImageTransformEngine.save(context, source,
                    new RectF(ImageTransformEngine.FULL), operation, format, overwrite, source.item().hidden,
                    lossless, "rotate", progress);
            if (stack) StackUi.groupEditedCopy(context, source.item(), result.media());
            return result;
        }, result -> {
            updated.run();
            Ui.toast(context, result.message(overwrite));
        });
    }

    static void batch(Activity activity, List<Long> ids, Runnable updated) {
        batch(activity,ids,new LibraryQuery(),updated);
    }

    static void batch(Activity activity, List<Long> ids, LibraryQuery query, Runnable updated) {
        String[] labels = {"向左旋转 90°", "向右旋转 90°", "旋转 180°"};
        ImageOrientation[] actions = {ImageOrientation.LEFT, ImageOrientation.RIGHT, ImageOrientation.HALF};
        CheckBox scope=StackUi.range(activity,ids,false);
        if(scope!=null){
            LinearLayout body=StackUi.column(activity);
            body.addView(scope);
            AlertDialog rotations=new AlertDialog.Builder(activity).setTitle("旋转所选图片（覆盖原图）")
                    .setView(body).setNegativeButton("取消",null).create();
            for(int i=0;i<labels.length;i++){
                ImageOrientation direction=actions[i];
                body.addView(StackUi.action(activity,labels[i],()->{
                    rotations.dismiss();
                    StackUi.resolve(activity,ids,query,scope.isChecked(),chosen->rotateBatch(activity,chosen,direction,updated));
                }));
            }
            rotations.show();
            return;
        }
        new AlertDialog.Builder(activity).setTitle("旋转所选图片（覆盖原图）")
                .setItems(labels, (dialog, which) -> rotateBatch(activity, ids, actions[which], updated))
                .setNegativeButton("取消", null).show();
    }

    private static void rotateBatch(Activity activity, List<Long> ids, ImageOrientation operation, Runnable updated) {
        Context context = activity.getApplicationContext();
        List<Long> selected = new ArrayList<>(ids);
        TaskUi.run(activity, "批量旋转",
                progress -> ImageTransformEngine.rotateBatch(context, selected, operation, progress), updated);
    }
}
