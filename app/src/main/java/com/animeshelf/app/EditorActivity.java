package com.animeshelf.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;

/** Crop surface. Full-resolution pixels are decoded only after saving is confirmed. */
public class EditorActivity extends BaseGalleryActivity {
    private static final String[] RATIOS = {"自由", "原图", "1:1", "3:4", "4:3", "9:16", "16:9", "屏幕比例"};
    private static final float[] ASPECTS = {0, 0, 1, 3f / 4, 4f / 3, 9f / 16, 16f / 9, 0};

    private CropOverlayView canvas;
    private TextView size;
    private ImageTransformEngine.Source source;
    private Bitmap overview;
    private boolean saving;
    private final Button[] ratioButtons = new Button[RATIOS.length];
    private int selectedRatio;
    private boolean swappedRatio;

    private record Preview(ImageTransformEngine.Source source, Bitmap bitmap) {}

    private ShuffleGrant shuffleGrant;
    @Override public void onCreate(Bundle saved) {
        Ui.prepare(this);
        super.onCreate(saved);
        try { shuffleGrant = ShuffleGrant.claim(this); }
        catch (IllegalStateException stale) { Ui.toast(this, stale.getMessage()); finish(); return; }
        Models.MediaItem item = AppDatabase.get(this).getMedia(getIntent().getLongExtra("id", 0));
        if (item == null || item.video || item.offline) {
            finish();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(0xff0b0f17);
        root.addView(Ui.toolbar(this, "裁剪", "保存", this::showSave));
        Ui.blueChrome(this, root);

        size = new TextView(this);
        size.setText("正在读取图片…");
        size.setTextColor(0xffe5eaf3);
        size.setTextSize(13);
        size.setGravity(Gravity.CENTER);
        root.addView(size, new LinearLayout.LayoutParams(-1, Ui.dp(this, 32)));

        canvas = new CropOverlayView(this);
        root.addView(canvas, new LinearLayout.LayoutParams(-1, 0, 1));
        HorizontalScrollView scrolling = new HorizontalScrollView(this);
        scrolling.setHorizontalScrollBarEnabled(false);
        LinearLayout ratios = new LinearLayout(this);
        ratios.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        scrolling.addView(ratios);
        for (int i = 0; i < RATIOS.length; i++) {
            int index = i;
            Button button = Ui.button(this, RATIOS[i]);
            var lp = new LinearLayout.LayoutParams(-2, -2);
            if (index > 0) lp.setMarginStart(Ui.dp(this, 6));
            ratios.addView(button, lp);
            ratioButtons[index] = button;
            button.setOnClickListener(v -> selectRatio(index));
        }
        root.addView(scrolling, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout tools = new LinearLayout(this);
        addTool(tools,"左转 90°", () -> transform(ImageOrientation.LEFT));
        addTool(tools,"右转 90°", () -> transform(ImageOrientation.RIGHT));
        addTool(tools,"水平翻转", () -> transform(ImageOrientation.HORIZONTAL));
        addTool(tools,"重置", () -> {
            canvas.reset();
            selectedRatio = 0;
            swappedRatio = false;
            styleRatios();
        });
        root.addView(tools);
        styleRatios();
        setContentView(root);

        Context context = getApplicationContext();
        TaskUi.load(this,"读取图片",() -> {
            if (shuffleGrant != null) shuffleGrant.verify(context);
            ImageTransformEngine.Source opened = ImageTransformEngine.inspect(context, item);
            return new Preview(opened, ImageTransformEngine.preview(context, opened));
        }, loaded -> {
            source = loaded.source;
            overview = loaded.bitmap;
            canvas.setPreview(overview, this::updateSize);
        });
    }

    private void addTool(LinearLayout bar, String label, Runnable action) {
        Button button = Ui.button(this,label);
        button.setTextSize(13);
        button.setPadding(0, 0, 0, 0);
        bar.addView(button, new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1));
        button.setOnClickListener(v -> { if (source != null) action.run(); });
    }

    private void transform(ImageOrientation operation) {
        canvas.transform(operation);
        if (operation.swapsAxes() && selectedRatio > 0) {
            swappedRatio = !swappedRatio;
            styleRatios();
        }
    }

    private void selectRatio(int index) {
        if (source == null) return;
        swappedRatio = index > 0 && index == selectedRatio && !swappedRatio;
        selectedRatio = index;
        float ratio = index == 1 ? (float)source.width() / source.height()
                : index == 7 ? (float)getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().heightPixels : ASPECTS[index];
        canvas.setRatio(swappedRatio ? 1 / ratio : ratio);
        styleRatios();
    }

    private void styleRatios() {
        for (int i = 0; i < ratioButtons.length; i++) {
            boolean active = selectedRatio == i;
            ActionStyle.choice(ratioButtons[i],active);
            ratioButtons[i].setContentDescription(RATIOS[i] + (active && swappedRatio ? "，已交换横竖比例" : ""));
        }
    }

    private Size dimensions() {
        return ImageTransformEngine.outputSize(source, canvas.sourceSelection(), canvas.orientation());
    }

    private void updateSize() {
        if (source != null) {
            Size output = dimensions();
            size.setText(output.getWidth() + " × " + output.getHeight());
        }
    }

    private void showSave() {
        if (source == null || saving) return;
        RectF selection = canvas.sourceSelection();
        ImageOrientation transform = canvas.orientation();
        Size output = dimensions();
        ImageTransformEngine.Format nativeFormat = source.format();
        ImageTransformEngine.Format original = nativeFormat == null ? ImageTransformEngine.Format.PNG : nativeFormat;
        boolean canOverwrite = source.canOverwrite(original);

        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(Ui.dp(this, 22), Ui.dp(this, 8), Ui.dp(this, 22), Ui.dp(this, 8));
        TextView result = Ui.muted(this, "");
        options.addView(result);
        Spinner mode = spinner("保存方式", canOverwrite
                ? new String[]{"另存副本（默认）", "覆盖原图"} : new String[]{"另存副本"});
        Spinner format = spinner("输出格式", new String[]{
                nativeFormat == null ? "PNG（静态副本）" : "保留原格式（" + original.name() + "）", "PNG 无损", "JPEG (95%)"});
        options.addView(mode);
        options.addView(format);
        CheckBox privateCopy = new CheckBox(this);
        privateCopy.setText("副本保持隐藏");
        ActionStyle.toggle(privateCopy);
        privateCopy.setChecked(true);
        options.addView(privateCopy);
        CheckBox stackCopy = StackUi.copyOption(this);
        options.addView(stackCopy);
        Runnable labels = () -> {
            boolean overwrite = mode.getSelectedItemPosition() == 1;
            if (overwrite) format.setSelection(0);
            format.setEnabled(!overwrite);
            privateCopy.setVisibility(source.item().hidden && !overwrite ? View.VISIBLE : View.GONE);
            stackCopy.setVisibility(!overwrite && (!source.item().hidden || privateCopy.isChecked()) ? View.VISIBLE : View.GONE);
            result.setText(output.getWidth() + " × " + output.getHeight() + " · "
                    + format(original, format.getSelectedItemPosition()).name());
        };
        AdapterView.OnItemSelectedListener listener = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { labels.run(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
        privateCopy.setOnCheckedChangeListener((button, checked) -> labels.run());
        mode.setOnItemSelectedListener(listener);
        format.setOnItemSelectedListener(listener);
        labels.run();

        new GalleryDialogBuilder(this).setTitle("保存裁剪").setView(options).setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> {
                    boolean overwrite = mode.getSelectedItemPosition() == 1;
                    ImageTransformEngine.Format target = format(original,format.getSelectedItemPosition());
                    if (overwrite) {
                        Ui.confirmDanger(this, "覆盖原图", "将用当前裁剪结果替换原图，保留原修改时间和图库标注。",
                                () -> save(selection, transform, original, true, false, false));
                    } else {
                        save(selection, transform, target, false, privateCopy.isChecked(), StackUi.copyPreference(this, stackCopy));
                    }
                }).show();
    }

    private Spinner spinner(String label, String[] entries) {
        Spinner control = new Spinner(this);
        control.setContentDescription(label);
        control.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)));
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, entries);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        control.setAdapter(adapter);
        return control;
    }

    private static ImageTransformEngine.Format format(ImageTransformEngine.Format original, int selection) {
        return selection == 1 ? ImageTransformEngine.Format.PNG
                : selection == 2 ? ImageTransformEngine.Format.JPEG : original;
    }

    private void save(RectF rectangle, ImageOrientation transform, ImageTransformEngine.Format format,
                      boolean overwrite, boolean privateCopy, boolean stack) {
        saving = true;
        Context context = getApplicationContext();
        ImageTransformEngine.Source opened = source;
        TaskUi.result(this, "保存裁剪", progress -> {
            try {
                if (shuffleGrant != null) {
                    shuffleGrant.verify(context);
                    if (stack) shuffleGrant.requireCompleteStacks(context);
                }
                ImageTransformEngine.Result result = ImageTransformEngine.save(context, opened, rectangle, transform, format, overwrite,
                        privateCopy, false, "crop", progress);
                if(stack)StackUi.groupEditedCopy(context,opened.item(),result.media());
                return result;
            } finally {
                runOnUiThread(() -> saving = false);
            }
        }, result -> {
            Ui.toast(context, result.message(overwrite));
            finish();
        });
    }

    static Models.MediaItem saveCopy(Context context, Models.MediaItem original, long epoch, String proof,
                                     Bitmap bitmap, TaskUi.Progress progress) throws Exception {
        synchronized (SidecarManager.LOCK) {
            progress.check();
            Models.MediaItem current = ImageEditStorage.requireCurrent(context, original, epoch, proof);
            File stage = ImageEditStorage.stage(context, null);
            try {
                ImageTransformEngine.writeBitmap(stage, bitmap, ImageTransformEngine.Format.PNG, false);
                FileOperations files = new FileOperations(context);
                files.requireSourceSnapshot(current, proof);
                return ImageEditStorage.saveCopy(context, files, current, stage, bitmap.getWidth(), bitmap.getHeight(),
                        ImageTransformEngine.Format.PNG, current.hidden, "crop", progress);
            } finally {
                ImageEditStorage.removeStageUnlessJournaled(context, stage);
            }
        }
    }

    @Override protected void onDestroy() {
        if (overview != null) overview.recycle();
        super.onDestroy();
    }
}
