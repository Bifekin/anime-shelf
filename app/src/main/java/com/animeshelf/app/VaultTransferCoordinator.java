package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.view.View;
import android.widget.TextView;
import com.animeshelf.app.security.VaultDeviceKey;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.json.JSONObject;

/** Coordinates background vault jobs, SAF pickers, unlock/recovery, import/export/move, and backup workflows. */
final class VaultTransferCoordinator {
    static final int CREATE = 101, OPEN = 102, FOLDER = 103, BACKUP = 106,
            ARCHIVE = 107, ARCHIVE_TARGET = 108, EXPORT = 109, ORIGINAL = 112;

    static final ExecutorService WORK = Executors.newSingleThreadExecutor();

    interface ProgressJob<T> { T run(Consumer<String> progress) throws Exception; }

    private static final class Recovered implements AutoCloseable {
        final VaultRepository repository;
        final String report;
        Recovered(VaultRepository repository, String report) { this.repository = repository; this.report = report; }
        @Override public void close() { repository.close(); }
    }

    private final VaultActivity activity;
    private final VaultStateHolder state;
    private final VaultDialogHelper dialogs;

    boolean busy;
    boolean lockAfterWork;
    String progressText = "";

    VaultTransferCoordinator(VaultActivity activity, VaultStateHolder state, VaultDialogHelper dialogs) {
        this.activity = activity;
        this.state = state;
        this.dialogs = dialogs;
    }

    void cleanPreviewLeftovers() {
        WORK.execute(() -> {
            File[] leftovers = activity.getCacheDir().listFiles((dir, name) -> name.startsWith("vault-preview-"));
            if (leftovers != null) {
                for (File leftover : leftovers) if (leftover.isFile()) leftover.delete();
            }
        });
    }

    void closeVaultAsync(VaultRepository repository) {
        if (repository != null) WORK.execute(repository::close);
    }

    void tree(int action, boolean write) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        if (write) intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        launch(action, intent);
    }

    void document(int action, String type) {
        launch(action, new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION));
    }

    private void launch(int action, Intent intent) {
        state.picker = action;
        try { activity.startActivityForResult(intent, action); }
        catch (ActivityNotFoundException unavailable) {
            state.picker = 0;
            dialogs.message("无法打开", "设备没有提供相应的系统文件选择器。");
        }
    }

    void onActivityResult(int action, int result, Intent data) {
        if (action != state.picker) return;
        state.picker = 0;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            if (action == CREATE || action == OPEN || action == ARCHIVE_TARGET
                    || action == FOLDER || action == EXPORT || action == BACKUP) {
                VaultFiles.Saf directory = (VaultFiles.Saf) VaultFiles.tree(activity, uri);
                VaultFiles.grant(activity, data, action != FOLDER && action != OPEN);
                if (action == CREATE) dialogs.create(uri, directory);
                else if (action == OPEN) dialogs.credentials("输入恢复凭证", (secret, code) -> open(uri, secret, code, true));
                else if (action == FOLDER) {
                    if (activity.currentVault() == null) throw new IOException("请先解锁保险箱");
                    work(() -> VaultSources.folder(directory), dialogs::review);
                } else if (action == ARCHIVE_TARGET) restoreArchive(uri, directory);
                else if (action == BACKUP) writeBackup(directory);
                else export(directory);
            } else if (action == ORIGINAL) {
                List<JSONObject> assets=state.restoringSelection;
                state.restoringSelection=Collections.emptyList();
                VaultFiles.Saf directory = (VaultFiles.Saf) VaultFiles.tree(activity, uri);
                VaultFiles.grant(activity, data, true);
                if (assets.isEmpty() || activity.currentVault() == null) throw new IOException("图片选择已失效，请重新选择");
                removeProtection(assets, DocumentsContract.getDocumentId(directory.root));
            } else if (action == ARCHIVE) {
                state.archiveUri = uri;
                tree(ARCHIVE_TARGET, true);
            }
        } catch (Exception error) {
            dialogs.message("操作未完成", SidecarManager.message(error));
        }
    }

    void open(Uri uri, char[] secret, boolean code, boolean verifyAll) {
        work(() -> {
            VaultRepository opened = null;
            try {
                opened = VaultRepository.open(VaultFiles.tree(activity, uri), secret, code);
                return new Recovered(opened, verifyAll ? opened.health() : null);
            } catch (Exception error) {
                if (opened != null) opened.close();
                throw error;
            } finally {
                Arrays.fill(secret, '\0');
            }
        }, recovered -> {
            if (recovered.report == null) { accept(uri, recovered.repository); return; }
            boolean[] accepted = {false};
            AlertDialog report = dialogs.show(new AlertDialog.Builder(activity).setTitle("恢复核对")
                    .setMessage(recovered.report).setPositiveButton("打开", (d, n) -> {
                        accepted[0] = true;
                        accept(uri, recovered.repository);
                    }).setNegativeButton("取消", null));
            report.setOnDismissListener(d -> { if (!accepted[0]) recovered.close(); });
        });
    }

    void enableFastUnlock() {
        VaultRepository current = activity.currentVault();
        Uri tree = Uri.parse(activity.getSharedPreferences("vault", 0).getString("tree", ""));
        try {
            VaultDeviceKey.enroll(activity, tree, current, text -> {
                if (activity.isForeground()) dialogs.message("本机快速解锁", text);
            });
        } catch (Exception unavailable) {
            dialogs.message("本机快速解锁", SidecarManager.message(unavailable));
        }
    }

    void fastUnlock(Uri tree) {
        try {
            VaultDeviceKey.unlock(activity, tree, (id, key) -> {
                if (!activity.isForeground() || busy) { Arrays.fill(key, (byte) 0); return; }
                work(() -> {
                    try { return VaultRepository.openWithDevice(VaultFiles.tree(activity, tree), id, key); }
                    finally { Arrays.fill(key, (byte) 0); }
                }, opened -> accept(tree, opened));
            }, error -> { if (activity.isForeground()) dialogs.message("快速解锁未完成", error); });
        } catch (Exception unavailable) {
            dialogs.message("快速解锁未完成", "请使用恢复密码或恢复码。");
        }
    }

    void accept(Uri uri, VaultRepository opened) {
        if (VaultMoveJobs.active(opened.id)) {
            WORK.execute(opened::close);
            dialogs.message("保险箱正在处理", "移入任务运行中，可在文件任务中查看进度。");
            return;
        }
        if (state.resumeMove != null) {
            FileJobs store = FileJobs.get(activity);
            FileJobs.Summary saved = store.summary(state.resumeMove);
            if (saved == null || "COMPLETE".equals(saved.status) || "LIBRARY_CHANGED".equals(saved.status)) {
                state.resumeMove = null;
            } else if (opened.fallback() || !opened.id.equals(store.vaultDestination(state.resumeMove))) {
                WORK.execute(opened::close);
                dialogs.message("暂时无法继续移入", "请选择并解锁原保险箱。");
                return;
            }
        }
        VaultRepository previous = activity.currentVault();
        if (previous != null) WORK.execute(previous::close);
        activity.setCurrentVault(opened);
        state.selected.clear();
        state.thumbnails.evictAll();
        activity.getSharedPreferences("vault", 0).edit().putString("tree", uri.toString()).apply();
        if (state.resumeMove != null) {
            try { launchMove(state.resumeMove, opened); }
            catch (RuntimeException error) {
                activity.refresh();
                dialogs.message("暂时无法继续移入", SidecarManager.message(error));
            }
            return;
        }
        activity.refresh();
        if (state.gallerySelection != null && !opened.fallback()) {
            String token = state.gallerySelection;
            state.gallerySelection = null;
            work(() -> VaultSources.gallery(activity, SelectionStore.read(activity, token)), review -> {
                dialogs.galleryScope = activity.getIntent().getIntExtra("stackCount",0)>0;
                dialogs.review(review);
            });
        }
    }

    void transferGalleryStack(boolean move) {
        work(() -> {
            List<Long> selected = SelectionStore.read(activity,activity.getIntent().getStringExtra("selection"));
            return VaultSources.gallery(activity,StackUi.intentSelection(activity,selected,true));
        }, review -> {
            try {
                if (review.images.stream().anyMatch(row->row.decisionRequired)) { dialogs.review(review); return; }
                List<VaultRepository.Source> sources = review.sources();
                if (sources.isEmpty()) { dialogs.message("导入","没有可导入的图片"); return; }
                if (move && review.offerMove) moveSources(sources); else copySources(sources);
            } catch (Exception error) { dialogs.message("无法导入",SidecarManager.message(error)); }
        });
    }

    void copySources(List<VaultRepository.Source> sources) {
        VaultRepository current = activity.currentVault();
        if(current!=null)work(progress->{
            try{
                int imported=current.importSources(sources,count->progress.accept("已验证并保存 "+count+" / "+sources.size()+" 项"));
                return "已提交并验证 "+imported+" 项，原文件已保留。";
            }catch(Exception interrupted){
                long imported=sources.stream().filter(source->source.committedAsset!=null).count();
                return "已提交 "+imported+" / "+sources.size()+" 项。"+SidecarManager.message(interrupted);
            }
        },report->{
            state.cleanupSources=sources.stream()
                    .filter(source->source.original!=null&&source.committedAsset!=null).collect(Collectors.toList());
            activity.refresh();
            dialogs.message("复制结果",report);
        });
    }

    void moveSources(List<VaultRepository.Source> sources) {
        VaultRepository current = activity.currentVault();
        if (current == null) return;
        work(() -> FileJobs.get(activity).createVault(current, sources), task -> {
            try { launchMove(task, current); }
            catch (RuntimeException failure) {
                dialogs.message("无法启动移入任务", "可到文件任务中选择继续，再次解锁保险箱。");
            }
        });
    }

    private void launchMove(String task, VaultRepository repository) {
        VaultMoveJobs.launch(activity, task, repository);
        state.resumeMove = null;
        state.shownMove = task;
        activity.setCurrentVault(null);
        activity.lock();
        TaskFeedback.requestNotifications(activity);
    }

    void showMoveProgress(TextView note) {
        if (note == null) return;
        String task = state.shownMove != null ? state.shownMove : VaultMoveJobs.current();
        if (task == null) { note.setVisibility(View.GONE); return; }
        FileJobs.Summary summary = FileJobs.get(activity).summary(task);
        if (summary == null) { note.setVisibility(View.GONE); return; }
        note.setVisibility(View.VISIBLE);
        note.setText("移入保险箱 · " + summary.done + " / " + summary.total + " 已完成"
                + (summary.failed > 0 ? " · " + summary.failed + " 项未完成" : "")
                + "\n" + FileJobsActivity.status(summary.status) + " · 查看文件任务");
        note.setOnClickListener(v -> activity.startActivity(new Intent(activity, FileJobsActivity.class).putExtra("task", task)));
    }

    void cleanupVerifiedOriginals(VaultRepository current, List<VaultRepository.Source> sources, char[] secret, boolean code) {
        work(progress -> {
            try (VaultRepository recovered = VaultRepository.open(current.files, secret, code)) {
                if (recovered.fallback()) throw new IOException("保险箱已回退，未删除源文件");
                Map<String, JSONObject> assets = new HashMap<>();
                for (JSONObject row : recovered.assetsView()) assets.put(row.getString("id"), row);
                int done = 0, processed = 0, total = sources.size();
                List<String> problems = new ArrayList<>();
                progress.accept("已处理 0 / " + total);
                for (VaultRepository.Source source : sources) {
                    try {
                        JSONObject asset = assets.get(source.committedAsset);
                        if (asset == null) throw new IOException("未找到已提交资产，未删除");
                        VaultSources.cleanVerifiedOriginal(activity, recovered, source, asset);
                        done++;
                    } catch (Exception error) {
                        if (problems.size() < 8) problems.add(source.name + " · " + SidecarManager.message(error));
                    }
                    progress.accept("已处理 " + (++processed) + " / " + total);
                }
                return "已清理 " + done + " / " + total + " 组。" + (problems.isEmpty() ? "" : "\n\n" + String.join("\n", problems));
            } finally {
                Arrays.fill(secret, '\0');
            }
        }, report -> {
            state.cleanupSources = Collections.emptyList();
            dialogs.message("源文件清理结果", report);
        });
    }

    private void writeBackup(VaultFiles.Saf directory) throws IOException {
        VaultRepository current = activity.currentVault();
        if (current == null) throw new IOException("请先解锁保险箱");
        String name = "AnimeShelf-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        dialogs.credentials("验证保险箱备份凭证",(secret,code)->work(progress->{
            try(VaultRepository verified=VaultRepository.open(current.files,secret,code)){
                if(!verified.id.equals(current.id))throw new IOException("保险箱文件夹已变化");
            }finally{Arrays.fill(secret,'\0');}
            progress.accept("正在写入并校验保险箱备份…");
            return VaultArchive.backupTo(activity.getCacheDir(),current,directory,name);
        },filename->dialogs.message("备份完成",filename+" 已读回并通过全部对象校验。请单独保管恢复凭证。")));
    }

    private void restoreArchive(Uri target, VaultFiles directory) throws IOException {
        Uri source = state.archiveUri;
        state.archiveUri = null;
        if (source == null) throw new IOException("备份文件选择已失效，请重新选择");
        dialogs.credentials("输入恢复凭证", (secret, code) -> work(() -> {
            try (InputStream in = activity.getContentResolver().openInputStream(source)) {
                if (in == null) throw new IOException("无法读取归档");
                try (VaultArchive archive = VaultArchive.read(activity.getCacheDir(), in, secret, code)) {
                    archive.restore(directory, secret, code);
                    VaultRepository reopened = VaultRepository.open(directory, secret, code);
                    try { return new Recovered(reopened, reopened.health()); }
                    catch (Exception error) { reopened.close(); throw error; }
                }
            } finally {
                Arrays.fill(secret, '\0');
            }
        }, recovered -> {
            accept(target, recovered.repository);
            dialogs.message("归档恢复完成", recovered.report);
        }));
    }

    void removeProtection(List<JSONObject> assets, String directory) {
        VaultRepository current = activity.currentVault();
        if (current == null) return;
        work(() -> VaultOriginal.restoreBatch(activity, current, assets, directory),
                report -> { activity.refresh(); dialogs.message("移出结果", report); });
    }

    private void export(VaultFiles.Saf directory) throws IOException {
        VaultRepository current = activity.currentVault();
        List<JSONObject> assets = state.exporting;
        state.exporting = Collections.emptyList();
        if (current == null || assets.isEmpty()) throw new IOException("请重新选择要导出的图片");
        work(progress -> {
            VaultExport.Session session = VaultExport.session(current, directory);
            int ok = 0, processed = 0, total = assets.size();
            List<String> problems = new ArrayList<>();
            progress.accept("已处理 0 / " + total);
            for(int start=0;start<assets.size();start+=VaultBatch.SIZE){
                List<JSONObject> batch=assets.subList(start,Math.min(assets.size(),start+VaultBatch.SIZE));
                List<VaultBatch.Result<String>> results=VaultBatch.run(batch,session::write);
                for(int index=0;index<results.size();index++){
                    Exception error=results.get(index).error();
                    if(error==null)ok++;
                    else if(problems.size()<8)
                        problems.add(batch.get(index).optString("name")+" · "+SidecarManager.message(error));
                    progress.accept("已处理 "+(++processed)+" / "+total);
                }
            }
            return "已校验 " + ok + " / " + total + " 项" + (problems.isEmpty() ? "" : "\n\n" + String.join("\n", problems));
        }, report -> dialogs.message("导出结果", report));
    }

    <T> void work(TaskUi.Load<T> job, Consumer<T> done) {
        work(progress -> job.run(), done);
    }

    <T> void work(ProgressJob<T> job, Consumer<T> done) {
        if (busy) return;
        busy = true;
        progressText = "";
        activity.render();
        WORK.execute(() -> {
            T result = null;
            Exception failure = null;
            Consumer<String> reporter = text -> activity.runOnUiThread(() -> {
                if (!busy || activity.isDestroyed() || activity.isFinishing()) return;
                progressText = text == null ? "" : text;
                activity.updateProgressNote(progressText);
            });
            try { result = job.run(reporter); }
            catch (Exception error) { failure = error; }
            T value = result;
            Exception error = failure;
            activity.runOnUiThread(() -> {
                busy = false;
                progressText = "";
                if (activity.isDestroyed() || activity.isFinishing() || lockAfterWork) {
                    lockAfterWork = false;
                    if (value instanceof AutoCloseable closeable) {
                        WORK.execute(() -> { try { closeable.close(); } catch (Exception ignored) {} });
                    }
                    activity.lock();
                    return;
                }
                activity.render();
                if (error != null) dialogs.message("操作未完成", SidecarManager.message(error));
                else done.accept(value);
            });
        });
    }
}
