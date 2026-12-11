package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

public final class StackUi {
    static android.content.Intent attach(android.content.Intent intent, List<Long> ids, LibraryQuery query) {
        StackSelection.Targets selection = targets(ids);
        if (selection != null) {
            intent.putExtra("stackIds", selection.stacks.stream().mapToLong(Long::longValue).toArray());
            intent.putExtra("stackQuery", query.json()).putExtra("stackCount", selection.expandedSize);
        }
        return intent;
    }

    public static CheckBox intentRange(Activity activity, boolean wholeGroup) {
        int count = activity.getIntent().getIntExtra("stackCount",0);
        if (count <= 0) return null;
        CheckBox range = new CheckBox(activity);
        range.setText("整组可见版本（" + count + " 张）");
        range.setChecked(wholeGroup);
        return range;
    }

    public static List<Long> intentSelection(Activity activity, List<Long> ids, boolean wholeGroup) {
        long[] stacks = activity.getIntent().getLongArrayExtra("stackIds");
        if (!wholeGroup || stacks == null || stacks.length == 0) return ids;
        LibraryQuery source = LibraryQuery.parse(activity.getIntent().getStringExtra("stackQuery"));
        return new StackRepository(AppDatabase.get(activity)).expand(ids,
                java.util.Arrays.stream(stacks).boxed().collect(java.util.stream.Collectors.toList()), source);
    }

    static CheckBox copyOption(Activity activity) {
        CheckBox toggle = new CheckBox(activity);
        toggle.setText("与原图组成版本堆叠");
        toggle.setChecked(activity.getSharedPreferences("display",0).getBoolean("stackEditedCopy",false));
        return toggle;
    }

    static boolean copyPreference(Activity a, CheckBox toggle) {
        boolean group = toggle.getVisibility() == View.VISIBLE && toggle.isChecked();
        a.getSharedPreferences("display",0).edit().putBoolean("stackEditedCopy",toggle.isChecked()).apply();
        return group;
    }

    static void groupEditedCopy(android.content.Context context, Models.MediaItem source, Models.MediaItem copy) {
        try {
            LibraryQuery query = new LibraryQuery();
            if (source.hidden && copy.hidden) query.filter = "hidden";
            new StackRepository(AppDatabase.get(context)).group(List.of(source.id,copy.id),query);
            StackRepository.changed(context);
        } catch (Exception failure) {
            android.util.Log.w("AnimeShelf","Saved edit copy could not join stack",failure);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->Ui.toast(context,"副本已保存，版本堆叠未建立"));
        }
    }

    static void autoGroup(Activity a) {
        StackRepository repository = new StackRepository(AppDatabase.get(a));
        TaskUi.loadRead(a,"查找同名多格式图片",repository::sameNameCandidates, groups -> {
            CheckBox automatic = new CheckBox(a);
            automatic.setText("扫描图库时自动配对");
            var prefs = a.getSharedPreferences("display",0);
            automatic.setChecked(prefs.getBoolean("autoStackSameName",false));
            automatic.setOnCheckedChangeListener((b,checked)->prefs.edit().putBoolean("autoStackSameName",checked).apply());
            new AlertDialog.Builder(a).setTitle("同名多格式自动堆叠").setMessage("找到 "+groups.size()+" 组同目录同名图片。")
                    .setView(automatic).setNegativeButton("关闭",null).setPositiveButton("全部堆叠",(d,which)->{
                        if(groups.isEmpty()) return;
                        TaskUi.notice(a,"建立版本堆叠",progress->{
                            int added=repository.groupCandidates(groups,progress);
                            if(added>0)StackRepository.changed(a);
                            return "已处理 "+added+" 组";
                        },null);
                    }).show();
        });
    }

    static StackSelection.Targets targets(List<Long> ids) {
        return ids instanceof StackSelection.Targets targets ? targets : null;
    }

    static CheckBox range(Activity activity, List<Long> ids, boolean wholeGroup) {
        StackSelection.Targets targets = targets(ids);
        if (targets == null) return null;
        CheckBox range = new CheckBox(activity);
        range.setText("整组可见版本（" + targets.expandedSize + " 张）");
        range.setChecked(wholeGroup);
        range.setPadding(Ui.dp(activity, 20), 0, Ui.dp(activity, 12), 0);
        return range;
    }

    static void resolve(Activity a, List<Long> ids, LibraryQuery query, boolean all, Consumer<List<Long>> action) {
        StackSelection.Targets targets = targets(ids);
        if (!all || targets == null) {
            action.accept(ids);
            return;
        }
        LibraryQuery scope = LibraryQuery.parse(query.json());
        TaskUi.load(a, "读取所选版本", () -> {
            StackRepository repository = new StackRepository(AppDatabase.get(a));
            return repository.expand(ids, targets.stacks, scope);
        }, resolved -> {
            if (resolved.isEmpty()) Ui.toast(a, "所选版本已变化，请刷新后重试");
            else action.accept(resolved);
        });
    }

    static void confirm(Activity a, String title, String content, List<Long> ids, LibraryQuery query,
                        boolean defaultAll, Consumer<List<Long>> action) {
        CheckBox range = range(a, ids, defaultAll);
        if (range == null) {
            Ui.confirm(a, title, content, () -> action.accept(ids));
            return;
        }
        LinearLayout body = column(a);
        TextView message = Ui.muted(a, content + "\n仅所选代表图（" + ids.size() + " 张）");
        message.setPadding(Ui.dp(a, 24), Ui.dp(a, 12), Ui.dp(a, 24), 0);
        body.addView(message);
        body.addView(range);
        new AlertDialog.Builder(a).setTitle(title).setView(body).setNegativeButton("取消", null)
                .setPositiveButton("确认", (d, which) -> resolve(a, ids, query, range.isChecked(), action)).show();
    }

    static LinearLayout column(Activity a) {
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        return root;
    }

    static Button action(Activity a, String label, Runnable action) {
        Button button = Ui.button(a, label);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    static ImageView thumbnail(Activity a, Models.MediaItem image, int size) {
        ImageView view = new ImageView(a);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setContentDescription(image.name);
        ThumbnailLoader.get(a).load(image, view, size);
        return view;
    }

    static String description(Models.MediaItem image) {
        return image.name + "\n" + image.width + " × " + image.height + " · " + Ui.size(image.size)
                + "\n" + Ui.date(image.dateModified);
    }

    static void cover(Activity a, long stack, long image, LibraryQuery query, Runnable done) {
        TaskUi.worker.execute(() -> {
            try {
                new StackRepository(AppDatabase.get(a)).covers(Map.of(stack, image), query);
                StackRepository.changed(a);
                a.runOnUiThread(() -> {
                    if (a.isFinishing() || a.isDestroyed()) return;
                    Ui.toast(a, "已设置主图");
                    if (done != null) done.run();
                });
            } catch (Exception failure) {
                a.runOnUiThread(() -> { if (!a.isDestroyed()) Ui.toast(a, SidecarManager.message(failure)); });
            }
        });
    }

    static void form(Activity a, List<Long> ids, LibraryQuery query, Runnable done) {
        TaskUi.load(a, "堆叠为版本组", () -> {
            long stack = new StackRepository(AppDatabase.get(a)).group(ids, query);
            StackRepository.changed(a);
            return stack;
        }, result -> {
            Ui.toast(a, "已组成版本堆叠");
            if (done != null) done.run();
        });
    }

    static void remove(Activity a, List<Long> ids, LibraryQuery query, Runnable done) {
        TaskUi.load(a, "更新版本堆叠", () -> {
            new StackRepository(AppDatabase.get(a)).remove(ids, query);
            StackRepository.changed(a);
            return ids.size();
        }, result -> {
            Ui.toast(a, "已更新版本堆叠");
            if (done != null) done.run();
        });
    }
}
