package com.animeshelf.app.hidden;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.Models;
import com.animeshelf.app.TaskUi;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

public final class HiddenUi {
    private HiddenUi() {}

    public static void gallery(Activity activity, List<Long> ids, boolean hide, Runnable done) {
        String title = hide ? "隐藏所选媒体" : "取消隐藏（恢复外部可见）";
        confirm(activity, title, hide, () -> execute(activity, title, ids, hide, null, done, null));
    }

    public static void viewer(Activity activity, long id, boolean hide, boolean video,
                              Runnable beforeMove, Runnable done, Runnable failed) {
        String title = hide ? (video ? "隐藏此视频" : "隐藏此图片") : "取消隐藏（恢复外部可见）";
        Runnable start = () -> {
            beforeMove.run();
            execute(activity, title, List.of(id), hide, null, done, failed);
        };
        if (hide) start.run();
        else confirm(activity, title, false, start);
    }

    private static void confirm(Activity activity, String title, boolean hide, Runnable confirmed) {
        String message = hide
                ? "仅处理同卷可直访的图片和视频。隐藏后可从主菜单的「隐藏媒体」找回，图库标注会保留。"
                : "媒体将回到记录的目标文件夹并重新出现在系统相册。遇到同名文件时会另用编号名称。";
        new com.animeshelf.app.GalleryDialogBuilder(activity).setTitle(title).setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton("确认", (dialog, button) -> confirmed.run()).show();
    }

    public static void execute(Activity a, String title, List<Long> ids, boolean hide, Long rule,
                                Runnable done, Runnable failed) {
        Context context = a.getApplicationContext();
        HiddenRepository repository = new HiddenRepository(AppDatabase.get(context));
        if (ids.size() == 1) {
            TaskUi.worker.execute(() -> {
                try {
                    com.animeshelf.app.ShuffleGrant.require(context, ids);
                    HiddenRepository.Result result = execute(repository, ids, hide, rule, null, () -> false);
                    if (result.succeeded() > 0) changed(context);
                    a.runOnUiThread(() -> {
                        Toast.makeText(context, summary(hide, result), Toast.LENGTH_SHORT).show();
                        Runnable completion = result.succeeded() > 0 ? done : failed;
                        if (completion != null && !a.isFinishing() && !a.isDestroyed()) completion.run();
                    });
                } catch (RuntimeException failure) {
                    a.runOnUiThread(() -> {
                        Toast.makeText(context, failure.getMessage() == null ? title + "失败" : failure.getMessage(),
                                Toast.LENGTH_LONG).show();
                        if (failed != null && !a.isFinishing() && !a.isDestroyed()) failed.run();
                    });
                }
            });
            return;
        }
        TaskUi.result(a, title, p -> {
            com.animeshelf.app.ShuffleGrant.require(context, ids);
            HiddenRepository.Result result = execute(repository, ids, hide, rule,
                    count -> p.set("已处理 " + count + " / " + ids.size() + " 项"), () -> p.cancelled);
            if (result.succeeded() > 0) changed(context);
            return result;
        }, result -> {
            Toast.makeText(context, summary(hide, result), Toast.LENGTH_LONG).show();
            if (result.succeeded() > 0 && done != null) done.run();
        });
    }

    private static HiddenRepository.Result execute(HiddenRepository repository, List<Long> ids, boolean hide,
                                                    Long rule, IntConsumer progress, BooleanSupplier stop) {
        if (rule != null) return repository.hideByRule(rule, ids, progress, stop);
        return hide ? repository.hideMedia(ids, progress, stop) : repository.unhideMedia(ids, progress, stop);
    }

    private static String summary(boolean hide, HiddenRepository.Result result) {
        String text = (hide ? "已隐藏 " : "已恢复外部可见 ") + result.succeeded() + " 项";
        if (result.skipped() > 0) text += "，跳过 " + result.skipped() + " 项";
        if (result.unstarted() > 0) text += "，未开始 " + result.unstarted() + " 项";
        if (!result.reason().isEmpty()) text += "。"+result.reason();
        return text;
    }

    public static void toggle(Activity activity) {
        HiddenRepository.toggleInAppVisibility();
        changed(activity);
    }

    static void changed(Context context) {
        context.sendBroadcast(new Intent(context.getPackageName() + ".FILES_CHANGED").setPackage(context.getPackageName()));
    }

    public static void rules(Activity a) {
        AppDatabase db = AppDatabase.get(a);
        TaskUi.worker.execute(() -> {
            List<HiddenRules.Rule> rules = HiddenRules.rules(db);
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                AlertDialog dialog = new com.animeshelf.app.GalleryDialogBuilder(a).setTitle("按规则隐藏")
                        .setItems(rules.stream().map(HiddenRules.Rule::name).toArray(String[]::new),
                                (d, n) -> preview(a, db, rules.get(n)))
                        .setNeutralButton("添加标签规则", (d, n) -> chooseTag(a, db))
                        .setNegativeButton("关闭", null).show();
                dialog.getListView().setOnItemLongClickListener((list, row, position, id) -> {
                    HiddenRules.Rule rule = rules.get(position);
                    if (!"tag".equals(rule.type())) {
                        Toast.makeText(a, "内置规则不可删除", Toast.LENGTH_SHORT).show();
                    } else {
                        confirmDeleteRule(a, db, dialog, rule);
                    }
                    return true;
                });
            });
        });
    }

    private static void confirmDeleteRule(Activity a, AppDatabase db, AlertDialog list, HiddenRules.Rule rule) {
        new com.animeshelf.app.GalleryDialogBuilder(a,true).setTitle("删除标签规则")
                .setMessage("删除「" + rule.name() + "」？此操作只移除规则，已隐藏的媒体仍保留。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (d, n) -> TaskUi.worker.execute(() -> {
                    HiddenRules.deleteTagRule(db, rule.id());
                    a.runOnUiThread(() -> {
                        if (a.isFinishing() || a.isDestroyed()) return;
                        list.dismiss();
                        rules(a);
                    });
                })).show();
    }

    private static void chooseTag(Activity a, AppDatabase db) {
        TaskUi.worker.execute(() -> {
            List<Models.Tag> tags = db.getTags();
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                new com.animeshelf.app.GalleryDialogBuilder(a).setTitle("选择图库标签")
                        .setItems(tags.stream().map(t -> t.name).toArray(String[]::new), (d, n) -> {
                            Models.Tag tag = tags.get(n);
                            TaskUi.worker.execute(() -> preview(a, db,
                                    new HiddenRules.Rule(HiddenRules.addTagRule(db, tag.id, tag.name), tag.name, "tag")));
                        }).setNegativeButton("取消", null).show();
            });
        });
    }

    private static void preview(Activity a, AppDatabase db, HiddenRules.Rule rule) {
        TaskUi.worker.execute(() -> {
            HiddenRules.Match matches = HiddenRules.matchingMedia(db, rule.id());
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                AlertDialog dialog = new com.animeshelf.app.GalleryDialogBuilder(a).setTitle(rule.name())
                        .setMessage("将隐藏 " + matches.images() + " 张图片、" + matches.videos()
                                + " 个视频。仅处理可直接访问且支持同卷移动的媒体。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("隐藏", (d, n) -> execute(a, "按规则隐藏", matches.ids(), true, rule.id(), null, null)).show();
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!matches.ids().isEmpty());
            });
        });
    }
}
