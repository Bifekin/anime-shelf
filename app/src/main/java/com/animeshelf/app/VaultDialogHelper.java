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
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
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
    private android.widget.PopupMenu actionMenu;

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
        if (actionMenu != null) { actionMenu.dismiss(); actionMenu = null; }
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
                new String[]{"打开已有保险箱文件夹", "从保险箱备份恢复"}, -1, index -> {
                    if (index == 0) {
                        explain("打开已有保险箱文件夹",
                                "适用于重装、换机或目录授权失效。选择含有完整保险箱文件的原目录或整目录副本，再输入恢复密码或恢复码。次元相册会核验保险箱并打开它。",
                                "选择保险箱文件夹", () -> transfer.tree(VaultTransferCoordinator.OPEN, true));
                    } else {
                        explain("从保险箱备份恢复",
                                "选择此前生成的 .vaultpack 加密备份，再选择一个专用空文件夹。输入该备份对应的恢复密码或恢复码后，次元相册会校验备份并在目标目录重建保险箱。",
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
        android.widget.PopupMenu menu=new android.widget.PopupMenu(activity,anchor);
        actionMenu=menu;
        android.view.Menu items=menu.getMenu();
        items.setGroupDividerEnabled(true);
        if(!vault.fallback()){
            var add=items.addSubMenu(1,0,0,"添加媒体");
            add.add("从普通图库选择").setOnMenuItemClickListener(item->{
                explain("从普通图库选择","返回图库并选择图片，在更多菜单中选择移入加密保险箱。",
                        "返回图库",()->{
                            activity.startActivity(new android.content.Intent(activity,MainActivity.class)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
                            activity.finish();
                        });return true;
            });
            add.add("从文件夹批量导入").setOnMenuItemClickListener(item->{askFolderImport();return true;});
            if(!state.cleanupSources.isEmpty())
                add.add("清理上次导入的源文件").setOnMenuItemClickListener(item->{confirmCleanup();return true;});
        }
        var out=items.addSubMenu(2,0,1,"移出与导出");
        List<JSONObject> selected=controller.selectedAssets();
        if(!vault.fallback())out.add("移出到普通图库").setOnMenuItemClickListener(item->{
            if(selected.isEmpty())Ui.toast(activity,"请先选择要移出的媒体");
            else askRemove(selected);
            return true;
        });
        out.add("另存明文副本").setOnMenuItemClickListener(item->{
            if(selected.isEmpty())Ui.toast(activity,"请先选择要另存的媒体");
            else askExport(selected);
            return true;
        });
        var backup=items.addSubMenu(3,0,2,"备份与换机");
        backup.add("备份整个保险箱").setOnMenuItemClickListener(item->{askBackup();return true;});
        backup.add("检查保险箱完整性").setOnMenuItemClickListener(item->{
            transfer.work(vault::health, report -> message("完整性报告",report));return true;
        });
        if(!vault.fallback())backup.add("设置本机生物识别解锁").setOnMenuItemClickListener(item->{
            transfer.enableFastUnlock();return true;
        });
        items.add(4,0,3,"立即锁定保险箱").setOnMenuItemClickListener(item->{activity.lock();return true;});
        menu.setOnDismissListener(dismissed->{if(actionMenu==dismissed)actionMenu=null;});
        menu.show();
    }

    void askFolderImport() {
        show(new AlertDialog.Builder(activity).setTitle("从文件夹批量导入")
                .setMessage("选择一个文件夹。保险箱会检查该文件夹及其子文件夹，并导入支持的媒体及对应元数据。")
                .setNegativeButton("取消", null)
                .setPositiveButton("选择文件夹", (d, n) -> transfer.tree(VaultTransferCoordinator.FOLDER, true)));
    }

    void askBackup() {
        explain("备份整个保险箱","先选保险箱外的文件夹，再验证恢复密码或恢复码。备份包含加密媒体和标注。",
                "选择备份目录", () -> transfer.tree(VaultTransferCoordinator.BACKUP, true));
    }

    void askExport(List<JSONObject> assets) {
        show(new AlertDialog.Builder(activity).setTitle("另存明文副本")
                .setMessage("导出为未加密状态的媒体。重名时，媒体和对应的元数据文件会一起编号。保险箱中的原媒体仍会保留。")
                .setPositiveButton("导出到文件夹", (d, n) -> {
                    state.exporting = new ArrayList<>(assets);
                    transfer.tree(VaultTransferCoordinator.EXPORT, true);
                })
                .setNegativeButton("取消", null));
    }

    void askRemove(List<JSONObject> assets) {
        VaultRepository vault = activity.currentVault();
        if (assets.isEmpty() || vault == null || vault.fallback()) return;
        boolean allHaveOrigin=assets.stream().noneMatch(asset->asset.optString("originalDirectory","").isEmpty());
        AlertDialog.Builder confirm=new AlertDialog.Builder(activity).setTitle("移出到普通图库")
                .setMessage("恢复原件与随行元数据。核对成功后从保险箱移除，对应图片会重新进入普通图库。")
                .setNegativeButton("取消",null)
                .setNeutralButton("选择目标文件夹",(dialog,which)->{
                    state.restoringSelection=new ArrayList<>(assets);
                    transfer.tree(VaultTransferCoordinator.ORIGINAL,true);
                });
        if(allHaveOrigin)confirm.setPositiveButton("还原到原目录",(dialog,which)->transfer.removeProtection(assets,null));
        show(confirm);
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

    boolean galleryScope;

    void showImportPreview(List<VaultRepository.Source> sources, int mediaCount, boolean move) {
        android.widget.CheckBox range=galleryScope?StackUi.intentRange(activity,true):null;
        galleryScope=false;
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
        if(range!=null)body.addView(range);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("导入预览").setView(body)
                .setNegativeButton("取消", null);
        Runnable copy = () -> {
            if(range!=null&&range.isChecked())transfer.transferGalleryStack(false);
            else transfer.copySources(sources);
        };
        if (move) builder.setPositiveButton("移入保险箱", (d, n) -> {
            if(range!=null&&range.isChecked())transfer.transferGalleryStack(true);
            else transfer.moveSources(sources);
        }).setNeutralButton("仅复制", (d, n) -> copy.run());
        else builder.setPositiveButton("仅复制", (d, n) -> copy.run());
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
        VaultRepository current=activity.currentVault();
        if(current==null||position<0||position>=controller.rows.size())return;
        List<JSONObject> snapshot=new ArrayList<>(controller.rows);
        LinearLayout body=form();
        ZoomImageView image=new ZoomImageView(activity);
        body.addView(image,new LinearLayout.LayoutParams(-1,Ui.dp(activity,320)));
        TextView status=SettingsUi.note(activity,"");
        body.addView(status);
        LinearLayout navigation=new LinearLayout(activity);
        Button prev=new Button(activity);prev.setText("上一张");
        Button next=new Button(activity);next.setText("下一张");
        navigation.addView(prev,new LinearLayout.LayoutParams(0,-2,1));
        navigation.addView(next,new LinearLayout.LayoutParams(0,-2,1));
        body.addView(navigation);
        final int[] selected={position};
        if(!current.fallback())addButton(body,"移出到普通图库",()->{
            if(activeDialog!=null)activeDialog.dismiss();
            askRemove(Collections.singletonList(snapshot.get(selected[0])));
        });
        addButton(body,"另存明文副本",()->{
            if(activeDialog!=null)activeDialog.dismiss();
            askExport(Collections.singletonList(snapshot.get(selected[0])));
        });
        if(!current.fallback())addButton(body,"编辑元数据",()->{
            if(activeDialog!=null)activeDialog.dismiss();
            edit(snapshot.get(selected[0]));
        });
        AlertDialog dialog=show(new AlertDialog.Builder(activity).setView(scroller(body)).setPositiveButton("关闭",null));

        class Preview {
            final java.util.Map<Integer,Bitmap> cache=new java.util.HashMap<>();
            final Set<Integer> requested=new java.util.HashSet<>();
            volatile Set<Integer> window=Set.of();

            void show(int index){
                if(index<0||index>=snapshot.size()||!dialog.isShowing())return;
                image.setImageDrawable(null);
                selected[0]=index;
                JSONObject asset=snapshot.get(index);
                image.setContentDescription(asset.optString("name"));
                dialog.setTitle(asset.optString("name"));
                status.setText(VaultController.stateLabel(asset.optString("status")));
                prev.setEnabled(index>0);
                next.setEnabled(index+1<snapshot.size());
                Set<Integer> wanted=new LinkedHashSet<>();
                wanted.add(index);
                if(index>0)wanted.add(index-1);
                if(index+1<snapshot.size())wanted.add(index+1);
                window=Set.copyOf(wanted);
                var iterator=cache.entrySet().iterator();
                while(iterator.hasNext()){
                    var entry=iterator.next();
                    if(!wanted.contains(entry.getKey())){entry.getValue().recycle();iterator.remove();}
                }
                Bitmap cached=cache.get(index);
                if(cached!=null)image.setImageBitmap(cached);
                for(int page:wanted)load(page);
            }

            void load(int index){
                if(cache.containsKey(index)||!requested.add(index))return;
                controller.fullPreviews.execute(()->{
                    boolean skipped=!window.contains(index)||current.isClosed();
                    Bitmap decoded=skipped?null:current.thumbnails.preview(snapshot.get(index),1400);
                    activity.runOnUiThread(()->{
                        requested.remove(index);
                        if(!window.contains(index)||activity.currentVault()!=current||!dialog.isShowing()){
                            if(decoded!=null)decoded.recycle();
                            return;
                        }
                        if(skipped){load(index);return;}
                        if(decoded!=null){
                            cache.put(index,decoded);
                            if(selected[0]==index)image.setImageBitmap(decoded);
                        }else if(selected[0]==index){
                            image.setContentDescription("此格式无法预览，可另存原件");
                        }
                    });
                });
            }

            void close(){
                window=Set.of();
                image.setImageDrawable(null);
                for(Bitmap bitmap:cache.values())bitmap.recycle();
                cache.clear();
            }
        }
        Preview preview=new Preview();
        prev.setOnClickListener(v->preview.show(selected[0]-1));
        next.setOnClickListener(v->preview.show(selected[0]+1));
        image.setOnSwipeListener(new ZoomImageView.OnSwipeListener(){
            @Override public void onSwipeLeft(){preview.show(selected[0]+1);}
            @Override public void onSwipeRight(){preview.show(selected[0]-1);}
        });
        dialog.setOnDismissListener(dismissed->preview.close());
        preview.show(position);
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
