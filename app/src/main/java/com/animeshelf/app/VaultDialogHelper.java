package com.animeshelf.app;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import com.animeshelf.app.security.AppLockActivity;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Owns FLAG_SECURE dialogs, menus, credential prompts, preview and metadata editors for the vault. */
final class VaultDialogHelper {
    private static final int IMPORT_PAGE_SIZE = 40;

    interface CredentialAction { void run(char[] secret, boolean code); }

    private final VaultActivity activity;
    private final VaultStateHolder state;
    private final VaultController controller;
    private VaultTransferCoordinator transfer;
    private Dialog activeDialog;
    private PopupWindow toolbarMenu;

    VaultDialogHelper(VaultActivity activity, VaultStateHolder state, VaultController controller) {
        this.activity = activity;
        this.state = state;
        this.controller = controller;
    }

    void attachTransfer(VaultTransferCoordinator transfer) {
        this.transfer = transfer;
    }

    void dismissAll() {
        dismissMenu();
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
    }

    void dismissMenu() {
        if (toolbarMenu != null) {
            toolbarMenu.dismiss();
            toolbarMenu = null;
        }
    }

    void setToolbarMenu(PopupWindow popup) {
        toolbarMenu = popup;
    }

    AlertDialog show(AlertDialog.Builder builder) {
        AlertDialog shown = builder.create();
        shown.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        shown.show();
        DisplayOptions.plain(shown);
        activeDialog = shown;
        return shown;
    }

    void message(String heading, String text) {
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            show(new AlertDialog.Builder(activity).setTitle(heading).setMessage(text).setPositiveButton("关闭", null));
        }
    }

    void explain(String title, String text, String button, Runnable proceed) {
        show(new AlertDialog.Builder(activity).setTitle(title).setMessage(text)
                .setNegativeButton("取消", null).setPositiveButton(button, (d, n) -> proceed.run()));
    }

    void lockedActions(View anchor) {
        ToolbarChoices.Submenu recovery = new ToolbarChoices.Submenu(1,
                new String[]{"恢复或重新授权现有保险箱", "从 .vaultpack 恢复"}, -1, index -> {
                    if (index == 0) {
                        explain("恢复或重新授权现有保险箱",
                                "适用于重装、换机或目录授权失效。选择含有完整保险箱文件的原目录或整目录副本，再输入恢复密码或恢复码。次元相册会核验保险箱并打开它。",
                                "选择保险箱文件夹", () -> transfer.tree(VaultTransferCoordinator.OPEN, true));
                    } else {
                        explain("从 .vaultpack 恢复",
                                "选择 .vaultpack 备份文件，再选择一个专用空文件夹。输入该备份对应的恢复密码或恢复码后，次元相册会校验备份并在目标目录重建保险箱。",
                                "选择备份文件", () -> transfer.document(VaultTransferCoordinator.ARCHIVE, "*/*"));
                    }
                });
        toolbarMenu = ToolbarChoices.choose(activity, anchor, new String[]{"创建加密保险箱", "恢复保险箱"},
                -1, Gravity.END, recovery, index -> explain("创建加密保险箱",
                        "在本机共享存储中选择一个专用空文件夹。请勿用其他应用修改、删除或重命名保险箱内部文件。恢复密码和随机恢复码均可独立解锁，请离线保管恢复凭证。",
                        "选择空文件夹", () -> transfer.tree(VaultTransferCoordinator.CREATE, true)));
    }

    void actions(View anchor) {
        VaultRepository vault = activity.currentVault();
        if (vault == null || activity.isBusy()) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (!state.selected.isEmpty()) {
            if (!vault.fallback()) {
                labels.add("移出所选媒体");
                actions.add(() -> askRemove(controller.selectedAssets(), true));
            }
            labels.add("导出所选媒体");
            actions.add(() -> askExport(controller.selectedAssets()));
        } else if (!vault.fallback()) {
            labels.add("从文件夹批量导入");
            actions.add(this::askFolderImport);
            if (!state.cleanupSources.isEmpty()) {
                labels.add("清理上次导入的源文件");
                actions.add(this::confirmCleanup);
            }
        }
        labels.add("保险箱备份");
        actions.add(this::askBackup);
        labels.add("检查全部对象完整性");
        actions.add(() -> {
            VaultRepository current = activity.currentVault();
            transfer.work(current::health, report -> message("完整性报告", report));
        });
        if (!vault.fallback()) {
            labels.add("设置本机生物识别解锁");
            actions.add(() -> transfer.enableFastUnlock());
        }
        labels.add("应用锁与隐私保护");
        actions.add(() -> AppLockActivity.showSettingsDialog(activity));
        toolbarMenu = ToolbarChoices.choose(activity, anchor, labels.toArray(new String[0]),
                -1, Gravity.END, null, n -> actions.get(n).run());
    }

    void askFolderImport() {
        show(new AlertDialog.Builder(activity).setTitle("从文件夹批量导入")
                .setMessage("选择一个文件夹。保险箱会检查该文件夹及其子文件夹，并导入支持的媒体及对应元数据。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择文件夹", (d, n) -> transfer.tree(VaultTransferCoordinator.FOLDER, true)));
    }

    void askBackup() {
        explain("保险箱备份",
                "备份会把当前保险箱的媒体和元数据写成一个加密的 .vaultpack 文件，并读回校验。请选保险箱之外的文件夹，单独保管恢复密码或恢复码。还原时，在保险箱入口的「恢复保险箱」菜单选择「从 .vaultpack 恢复」。",
                "备份到文件夹", () -> transfer.tree(VaultTransferCoordinator.BACKUP, true));
    }

    void askExport(List<JSONObject> assets) {
        show(new AlertDialog.Builder(activity).setTitle("导出媒体")
                .setMessage("导出为未加密状态的媒体。重名时，媒体和对应的元数据文件会一起编号。保险箱中的原媒体仍会保留。")
                .setPositiveButton("导出到文件夹", (d, n) -> {
                    state.exporting = new ArrayList<>(assets);
                    transfer.tree(VaultTransferCoordinator.EXPORT, true);
                })
                .setNegativeButton("取消", null));
    }

    void askRemove(List<JSONObject> assets, boolean multi) {
        VaultRepository vault = activity.currentVault();
        if (assets.isEmpty() || vault == null || vault.fallback()) return;
        boolean needsDirectory = assets.size() == 1 && assets.get(0).optString("originalDirectory", "").isEmpty();
        show(new AlertDialog.Builder(activity).setTitle(multi ? "从保险箱移出所选媒体" : "从保险箱移出当前媒体")
                .setMessage((needsDirectory ? "没有记录原目录。请手动选中当初的原目录。\n\n" : "")
                        + "会在原目录恢复媒体和对应的元数据，并校验内容和原修改时间。已开启统一文件授权时，可重建缺失的原目录。遇到同名冲突时会保留保险箱副本。")
                .setPositiveButton(needsDirectory ? "选择原目录" : "还原到原目录", (d, n) -> {
                    if (needsDirectory) {
                        state.restoring = assets.get(0);
                        transfer.tree(VaultTransferCoordinator.ORIGINAL, true);
                    } else {
                        transfer.removeProtection(assets, null);
                    }
                }).setNegativeButton("取消", null));
    }

    void create(Uri uri, VaultFiles files) {
        String code = VaultRepository.newCode();
        LinearLayout body = form();
        body.addView(SettingsUi.note(activity, "长按下方恢复码即可复制，再粘贴到确认框。请另外离线保存恢复码。恢复密码和恢复码都能独立解锁。"));
        TextView display = Ui.title(activity, code, 18);
        display.setTypeface(Typeface.MONOSPACE);
        body.addView(display);
        display.setContentDescription("长按复制完整恢复码");
        display.setOnLongClickListener(view -> { copyRecoveryCode(activity, code); return true; });
        EditText confirm = field(body, "粘贴或输入恢复码", false);
        EditText password = field(body, "恢复密码（至少 12 个字符）", true);
        EditText repeated = field(body, "再次输入恢复密码", true);
        AlertDialog confirmDialog = show(new AlertDialog.Builder(activity).setTitle("创建加密保险箱")
                .setView(scroller(body)).setPositiveButton("创建", null).setNegativeButton("取消", null));
        confirmDialog.getButton(-1).setOnClickListener(v -> {
            if (!code.equals(confirm.getText().toString().trim())) { confirm.setError("恢复码不一致"); return; }
            String value = password.getText().toString();
            if (value.length() < 12 || value.length() > 256 || !value.equals(repeated.getText().toString())) {
                password.setError("请输入一致的 12–256 字符恢复密码");
                return;
            }
            char[] secret = value.toCharArray();
            password.setText(""); repeated.setText(""); confirm.setText("");
            confirmDialog.dismiss();
            transfer.work(() -> {
                try { return VaultRepository.create(files, secret, code); }
                finally { Arrays.fill(secret, '\0'); }
            }, opened -> transfer.accept(uri, opened));
        });
    }

    static void copyRecoveryCode(Context context, String code) {
        ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
        ClipData clip = ClipData.newPlainText("保险箱恢复码", code);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
        if (Build.VERSION.SDK_INT < 33) Ui.toast(context, "恢复码已复制");
    }

    void credentials(String title, CredentialAction action) {
        LinearLayout body = form();
        CheckBox code = new CheckBox(activity);
        code.setText("使用随机恢复码");
        body.addView(code);
        EditText password = field(body, "恢复密码或恢复码", true);
        AlertDialog prompt = show(new AlertDialog.Builder(activity).setTitle(title)
                .setView(body).setPositiveButton("验证", null).setNegativeButton("取消", null));
        prompt.getButton(-1).setOnClickListener(v -> {
            if (password.length() == 0 || password.length() > 256) { password.setError("请输入有效凭证"); return; }
            char[] secret = password.getText().toString().toCharArray();
            password.setText("");
            prompt.dismiss();
            action.run(secret, code.isChecked());
        });
    }

    void review(VaultSources.Review review) {
        for (VaultSources.Row row : review.images) {
            if (!row.decisionRequired) continue;
            List<String> choices = new ArrayList<>();
            for (VaultSources.Candidate candidate : row.choices)
                choices.add(candidate.name + (review.images.stream().anyMatch(other -> other != row && other.selected == candidate)
                        ? "（已关联其他图片）" : ""));
            choices.add("仅导入图片，将未关联的 XMP 单独保管");
            show(new AlertDialog.Builder(activity).setTitle("确认 XMP 归属 · " + row.name)
                    .setItems(choices.toArray(new String[0]), (d, n) -> {
                        if (n < row.choices.size()) {
                            VaultSources.Candidate choice = row.choices.get(n);
                            if (review.images.stream().anyMatch(other -> other != row && other.selected == choice)) {
                                review(review);
                                return;
                            }
                            row.selected = choice;
                        }
                        row.decisionRequired = false;
                        review(review);
                    }).setNegativeButton("取消导入", null));
            return;
        }
        try {
            List<VaultRepository.Source> sources = review.sources();
            if (sources.isEmpty()) { message("导入预览", "没有找到可导入的图片或 XMP。"); return; }
            showImportPreview(sources, review.images.size(), review.offerMove && !review.images.isEmpty());
        } catch (Exception error) {
            message("无法导入", SidecarManager.message(error));
        }
    }

    void showImportPreview(List<VaultRepository.Source> sources, int mediaCount, boolean move) {
        long linked = sources.stream().filter(source -> source.xmp != null).count();
        LinearLayout body = form();
        body.addView(Ui.title(activity, mediaCount + " 项媒体 · " + linked + " 个配对 XMP · 共 " + (sources.size() + linked) + " 个文件", 15));
        TextView files = Ui.muted(activity, "");
        files.setPadding(0, Ui.dp(activity, 8), 0, Ui.dp(activity, 8));
        files.setLineSpacing(Ui.dp(activity, 4), 1);
        int height = Ui.dp(activity, Math.min(260, Math.max(100, activity.getResources().getConfiguration().screenHeightDp / 3)));
        ScrollView list = new ScrollView(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int limit = MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED
                        ? height : Math.min(MeasureSpec.getSize(heightSpec), height);
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
            }
        };
        list.addView(files);
        body.addView(list, new LinearLayout.LayoutParams(-1, -2));

        int pages = (sources.size() + IMPORT_PAGE_SIZE - 1) / IMPORT_PAGE_SIZE;
        int[] page = {0};
        LinearLayout nav = new LinearLayout(activity);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        Button previous = Ui.button(activity, "上一页"), next = Ui.button(activity, "下一页");
        TextView count = Ui.muted(activity, "");
        count.setGravity(Gravity.CENTER);
        nav.addView(previous, new LinearLayout.LayoutParams(-2, -2));
        nav.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
        nav.addView(next, new LinearLayout.LayoutParams(-2, -2));
        if (pages > 1) body.addView(nav);
        Runnable renderPage = () -> {
            StringBuilder names = new StringBuilder();
            int start = page[0] * IMPORT_PAGE_SIZE, end = Math.min(start + IMPORT_PAGE_SIZE, sources.size());
            for (int i = start; i < end; i++) {
                VaultRepository.Source source = sources.get(i);
                if (names.length() > 0) names.append('\n');
                if (!source.directory.isEmpty()) names.append(source.directory).append('/');
                names.append(source.name).append(" · ").append(VaultController.stateLabel(source.status));
            }
            files.setText(names);
            list.scrollTo(0, 0);
            count.setText("第 " + (page[0] + 1) + " / " + pages + " 页");
            previous.setEnabled(page[0] > 0);
            next.setEnabled(page[0] + 1 < pages);
        };
        previous.setOnClickListener(v -> { page[0]--; renderPage.run(); });
        next.setOnClickListener(v -> { page[0]++; renderPage.run(); });
        renderPage.run();
        TextView note = Ui.muted(activity, move
                ? "移入会先校验加密副本，再移除原媒体及已配对的 XMP。未配对的 XMP 保留在原处。"
                : "复制会保留原文件。");
        note.setPadding(0, Ui.dp(activity, 8), 0, 0);
        body.addView(note);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("导入预览").setView(body)
                .setNegativeButton("取消", null);
        if (move) builder.setPositiveButton("移入保险箱", (d, n) -> transfer.moveSources(sources))
                .setNeutralButton("仅复制", (d, n) -> transfer.copySources(sources));
        else builder.setPositiveButton("仅复制", (d, n) -> transfer.copySources(sources));
        show(builder);
    }

    void confirmCleanup() {
        VaultRepository current = activity.currentVault();
        List<VaultRepository.Source> sources = new ArrayList<>(state.cleanupSources);
        show(new AlertDialog.Builder(activity).setTitle("永久清理源文件")
                .setMessage("将再次用恢复凭证独立打开保险箱，并核对这些源文件的原始内容。只有校验通过且关联明确的 "
                        + sources.size() + " 张图片及随行 XMP 才会从源目录删除。此操作不清除其他设备或云端的副本。")
                .setPositiveButton("验证并清理", (d, which) -> credentials("验证恢复凭证",
                        (secret, code) -> transfer.cleanupVerifiedOriginals(current, sources, secret, code)))
                .setNegativeButton("取消", null));
    }

    void view(int position) {
        JSONObject asset = controller.rows.get(position);
        VaultRepository current = activity.currentVault();
        LinearLayout body = form();
        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        body.addView(image, new LinearLayout.LayoutParams(-1, Ui.dp(activity, 320)));
        body.addView(SettingsUi.note(activity, VaultController.stateLabel(asset.optString("status"))));
        LinearLayout navigation = new LinearLayout(activity);
        Button prev = new Button(activity); prev.setText("上一张"); prev.setEnabled(position > 0);
        Button next = new Button(activity); next.setText("下一张"); next.setEnabled(position + 1 < controller.rows.size());
        navigation.addView(prev, new LinearLayout.LayoutParams(0, -2, 1));
        navigation.addView(next, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(navigation);
        if (!current.fallback()) addButton(body, "移出当前媒体", () -> {
            if (activeDialog != null) activeDialog.dismiss();
            askRemove(Collections.singletonList(asset), false);
        });
        addButton(body, "导出当前媒体", () -> {
            if (activeDialog != null) activeDialog.dismiss();
            askExport(Collections.singletonList(asset));
        });
        if (!current.fallback()) addButton(body, "编辑元数据", () -> {
            if (activeDialog != null) activeDialog.dismiss();
            edit(asset);
        });
        AlertDialog preview = show(new AlertDialog.Builder(activity).setTitle(asset.optString("name"))
                .setView(scroller(body)).setPositiveButton("关闭", null));
        prev.setOnClickListener(v -> { preview.dismiss(); view(position - 1); });
        next.setOnClickListener(v -> { preview.dismiss(); view(position + 1); });
        preview.setOnDismissListener(d -> image.setImageDrawable(null));
        controller.previews.execute(() -> {
            Bitmap bitmap = controller.decode(current, asset, 1400);
            activity.runOnUiThread(() -> {
                if (activity.currentVault() != current || !preview.isShowing()) return;
                if (bitmap != null) image.setImageBitmap(bitmap);
                else image.setContentDescription("此格式无法预览，可原样导出");
            });
        });
    }

    private void edit(JSONObject asset) {
        VaultRepository current = activity.currentVault();
        transfer.work(() -> {
            JSONObject local = asset.optJSONObject("annotations");
            if (local != null) return local;
            byte[] bytes = current.xmp(asset);
            XmpCodec.Data data;
            try { data = bytes == null ? new XmpCodec.Data() : XmpCodec.read(bytes); }
            catch (Exception malformed) { return new JSONObject().put("readOnlyXmp", true); }
            return new JSONObject().put("tags", new JSONArray(data.tags))
                    .put("rating", data.rating == null ? 0 : data.rating)
                    .put("favorite", Boolean.TRUE.equals(data.favorite));
        }, annotations -> editor(asset, annotations,
                !annotations.optBoolean("readOnlyXmp") && !"ORPHAN".equals(asset.optString("status"))));
    }

    private void editor(JSONObject asset, JSONObject annotations, boolean writable) {
        LinearLayout body = form();
        EditText name = field(body, "文件名", false);
        name.setText(asset.optString("name"));
        EditText tags = field(body, "标签，每行一个", false);
        tags.setSingleLine(false);
        tags.setMinLines(2);
        JSONArray values = annotations.optJSONArray("tags");
        if (values != null) {
            List<String> list = new ArrayList<>();
            for (int i = 0; i < values.length(); i++) list.add(values.optString(i));
            tags.setText(String.join("\n", list));
        }
        Spinner stars = DisplayOptions.choices(activity, new String[]{"未评分", "1 星", "2 星", "3 星", "4 星", "5 星"});
        stars.setSelection(Math.max(0, Math.min(5, annotations.optInt("rating"))));
        body.addView(stars);
        CheckBox favorite = new CheckBox(activity);
        favorite.setText("收藏");
        favorite.setChecked(annotations.optBoolean("favorite"));
        body.addView(favorite);
        tags.setEnabled(writable);
        stars.setEnabled(writable);
        favorite.setEnabled(writable);
        if (!writable) body.addView(SettingsUi.note(activity, "XMP 无法编辑，原始字节会保留。仍可重命名或原样导出。"));
        VaultRepository current = activity.currentVault();
        AlertDialog editDialog = show(new AlertDialog.Builder(activity).setTitle("编辑元数据").setView(scroller(body))
                .setPositiveButton("保存", null).setNegativeButton("取消", null));
        editDialog.getButton(-1).setOnClickListener(v -> {
            try {
                String filename = name.getText().toString().trim();
                VaultRepository.validateName(filename);
                if (!NaturalNames.extension(filename).equals(NaturalNames.extension(asset.optString("name"))))
                    throw new IOException("请保留原扩展名");
                Set<String> labels = new LinkedHashSet<>();
                for (String tag : tags.getText().toString().split("\\R"))
                    if (!tag.trim().isEmpty()) labels.add(tag.trim());
                boolean changed = writable && (annotations.optBoolean("pending")
                        || !new JSONArray(labels).toString().equals(values == null ? "[]" : values.toString())
                        || stars.getSelectedItemPosition() != annotations.optInt("rating")
                        || favorite.isChecked() != annotations.optBoolean("favorite"));
                JSONObject updated = changed ? new JSONObject().put("tags", new JSONArray(labels))
                        .put("rating", stars.getSelectedItemPosition()).put("favorite", favorite.isChecked()) : null;
                editDialog.dismiss();
                transfer.work(() -> { current.update(asset.getString("id"), filename, updated); return true; },
                        complete -> { activity.refresh(); Ui.toast(activity, "保险箱已保存"); });
            } catch (Exception error) { name.setError(SidecarManager.message(error)); }
        });
    }

    void addButton(LinearLayout parent, String name, Runnable action) {
        parent.addView(SettingsUi.row(activity, name, null, action));
        SettingsUi.divider(parent);
    }

    private LinearLayout form() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(activity, 20), Ui.dp(activity, 8), Ui.dp(activity, 20), Ui.dp(activity, 8));
        return body;
    }

    private EditText field(LinearLayout body, String hint, boolean password) {
        EditText field = new EditText(activity);
        field.setHint(hint);
        field.setInputType(InputType.TYPE_CLASS_TEXT
                | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        body.addView(field);
        return field;
    }

    private ScrollView scroller(View content) {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        return scroll;
    }
}
