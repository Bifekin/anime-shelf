package com.animeshelf.app;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.animeshelf.app.security.VaultDeviceKey;
import java.util.List;
import java.util.TimeZone;
import org.json.JSONObject;

/** Thin secure UI shell for the external vault delegating to controller, dialogs, and transfer coordinator. */
public final class VaultActivity extends BaseGalleryActivity {
    VaultStateHolder state;
    private VaultController controller;
    private VaultDialogHelper dialogs;
    private VaultTransferCoordinator transfer;

    private VaultRepository vault;
    private LinearLayout page;
    private TextView title;
    private VaultController.VaultGrid grid;
    private TextView moveStatus;
    private TextView progressNote;
    private MediaBrowseUi browse;
    private boolean foreground;
    private boolean screenOffRegistered;

    private final Handler moveHandler = new Handler(Looper.getMainLooper());
    private final Runnable movePoll = new Runnable() {
        @Override public void run() {
            if (foreground && !isFinishing()) {
                transfer.showMoveProgress(moveStatus);
                moveHandler.postDelayed(this, 1000);
            }
        }
    };

    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!Intent.ACTION_SCREEN_OFF.equals(intent == null ? null : intent.getAction())) return;
            state.picker = 0;
            if (transfer.busy) transfer.lockAfterWork = true;
            lock();
        }
    };

    static void fromGallery(Activity activity, List<Long> ids) {
        if (ids.isEmpty()) return;
        Intent intent = new Intent(activity, VaultActivity.class);
        if (ids instanceof ShuffleGrant) ShuffleGrant.attach(intent.putExtra("selection","shuffle"), ids);
        else intent.putExtra("selection",SelectionStore.save(activity,ids));
        activity.startActivity(intent);
    }

    static void copyRecoveryCode(Context context, String code) {
        VaultDialogHelper.copyRecoveryCode(context, code);
    }

    static List<MediaSections.Row> sections(List<JSONObject> assets, String sort, int columns, TimeZone zone) {
        return VaultController.sections(assets, sort, columns, zone);
    }

    static List<JSONObject> filterAndSort(List<JSONObject> assets, String filename, String field, boolean ascending) {
        return VaultController.filterAndSort(assets, filename, field, ascending);
    }

    @Override
    protected void onCreate(Bundle savedState) {
        Ui.prepare(this);
        super.onCreate(savedState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        Object retained = getLastNonConfigurationInstance();
        if (retained instanceof VaultStateHolder holder) {
            state = holder;
            vault = holder.retainedVault;
            holder.retainedVault = null;
        } else {
            state = new VaultStateHolder();
            state.restoreFrom(savedState, getIntent());
        }

        controller = new VaultController(this, state);
        dialogs = new VaultDialogHelper(this, state, controller);
        try { state.shuffleGrant = ShuffleGrant.claim(this); }
        catch (IllegalStateException stale) {
            state.gallerySelection = null;
            Ui.toast(this, stale.getMessage());
        }
        transfer = new VaultTransferCoordinator(this, state, dialogs);
        dialogs.attachTransfer(transfer);

        IntentFilter screenOffFilter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOffReceiver, screenOffFilter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenOffReceiver, screenOffFilter);
        screenOffRegistered = true;

        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        setContentView(page);
        SettingsUi.chrome(this, page);
        transfer.cleanPreviewLeftovers();
        if (vault != null) controller.refreshAssets(vault);
        render();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        state.retainedVault = vault;
        return state;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        if (browse != null) state.searchExpanded = vault != null && browse.expanded();
        state.saveTo(out);
        super.onSaveInstanceState(out);
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        moveHandler.post(movePoll);
    }

    @Override
    protected void onStop() {
        foreground = false;
        moveHandler.removeCallbacks(movePoll);
        if (!isChangingConfigurations() && state.picker == 0) {
            if (transfer.busy) transfer.lockAfterWork = true;
            else lock();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (screenOffRegistered) {
            try { unregisterReceiver(screenOffReceiver); } catch (IllegalArgumentException ignored) {}
            screenOffRegistered = false;
        }
        dialogs.dismissAll();
        if (!isChangingConfigurations()) {
            lock();
        }
        controller.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (!state.selected.isEmpty()) controller.clearSelection();
        else if (browse != null && browse.expanded()) browse.toggle();
        else super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int action, int result, Intent data) {
        super.onActivityResult(action, result, data);
        transfer.onActivityResult(action, result, data);
    }

    VaultRepository currentVault() { return vault; }
    void setCurrentVault(VaultRepository repository) { this.vault = repository; }
    boolean isBusy() { return transfer != null && transfer.busy; }
    boolean isForeground() { return foreground; }
    VaultStateHolder stateHolder() { return state; }

    void updateProgressNote(String text) {
        if (progressNote != null) {
            progressNote.setText(text == null || text.isEmpty() ? "正在处理并验证数据…" : text);
        }
    }

    void lock() {
        VaultRepository old = vault;
        vault = null;
        controller.clearUnlocked();
        state.clearUnlockedSession();
        transfer.progressText = "";
        progressNote = null;
        dialogs.dismissAll();
        transfer.closeVaultAsync(old);
        if (!isDestroyed() && page != null) render();
    }

    void refresh() {
        controller.refreshAssets(vault);
        render();
    }

    void render() {
        dialogs.dismissMenu();
        if (browse != null) {
            state.searchExpanded = vault != null && browse.expanded();
            browse.close();
            browse = null;
        }
        page.removeAllViews();
        grid = null;
        progressNote = null;

        LinearLayout bar = SettingsUi.toolbar(this, "加密保险箱");
        ImageButton back = (ImageButton) bar.getChildAt(0);
        back.setOnClickListener(v -> onBackPressed());
        title = (TextView) bar.getChildAt(1);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.getLayoutParams().height = ViewGroup.LayoutParams.MATCH_PARENT;
        page.addView(bar);
        controller.bindToolbar(title, back);

        moveStatus = SettingsUi.note(this, "");
        page.addView(moveStatus);
        transfer.showMoveProgress(moveStatus);
        controller.updateSelection(transfer.busy);

        if (transfer.busy) {
            String note = transfer.progressText.isEmpty() ? "正在处理并验证数据…" : transfer.progressText;
            progressNote = SettingsUi.note(this, note);
            page.addView(progressNote);
            return;
        }

        ImageButton more = ToolbarIcons.button(this, "more", "保险箱操作", () -> {});
        more.setOnClickListener(v -> {
            if (vault == null) dialogs.lockedActions(v);
            else dialogs.actions(v);
        });
        bar.addView(more);

        if (vault == null) {
            String saved = getSharedPreferences("vault", 0).getString("tree", "");
            page.addView(SettingsUi.note(this, saved.isEmpty()
                    ? "点击右上角更多菜单创建或恢复保险箱。"
                    : "保险箱正本存放在独立目录。重装后，重新授权原目录并输入恢复密码或恢复码即可读取。"));
            if (state.resumeMove != null) page.addView(SettingsUi.note(this, "解锁原保险箱后继续移入任务。"));
            if (!saved.isEmpty()) {
                Uri tree = Uri.parse(saved);
                if (VaultDeviceKey.configured(this, tree)) {
                    dialogs.addButton(page, "使用生物识别快速解锁", () -> transfer.fastUnlock(tree));
                }
                dialogs.addButton(page, "使用恢复凭证解锁",
                        () -> dialogs.credentials("输入恢复凭证", (secret, code) -> transfer.open(tree, secret, code, false)));
            }

            return;
        }

        ImageButton search = ToolbarIcons.button(this, "search", "搜索文件名", () -> {});
        ImageButton order = ToolbarIcons.button(this, "sort", "排序", () -> {});
        order.setOnClickListener(v -> dialogs.setToolbarMenu(ToolbarChoices.sort(this, order, "vault",
                new String[]{"added", "name", "size", "modified"},
                new String[]{"加入保险箱时间", "文件名", "文件大小", "原始修改时间"},
                false, () -> controller.applyView(vault))));
        bar.addView(search, 2);
        bar.addView(order, 3);
        browse = new MediaBrowseUi(this, title, search, state.filename, state.searchExpanded,
                value -> { state.filename = value; controller.applyView(vault); });
        if (vault.fallback()) {
            page.addView(SettingsUi.note(this, "最新索引未通过认证，正在显示较早的只读快照。"));
        }
        TextView empty = SettingsUi.note(this, "");
        page.addView(empty);
        controller.bindUnlockedControls(order, browse, empty);
        grid = controller.createGrid(dialogs::view);
        page.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        controller.applyView(vault);
    }

    // Preserved package-private entry points used by regression tests
    void showImportPreview(List<VaultRepository.Source> sources, int mediaCount, boolean move) {
        dialogs.showImportPreview(sources, mediaCount, move);
    }

    void askBackup() {
        dialogs.askBackup();
    }
}
