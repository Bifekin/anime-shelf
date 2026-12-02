package com.animeshelf.app;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.util.LruCache;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import com.animeshelf.app.security.AppLockActivity;
import com.animeshelf.app.security.AppLockManager;
import com.animeshelf.app.security.VaultDeviceKey;
import org.json.*;

/** Secure UI for the external vault.  */
public final class VaultActivity extends BaseGalleryActivity {
    private static final int IMPORT_PAGE_SIZE = 40;
    private static final long MEMORY_PREVIEW_LIMIT = 16L * 1024 * 1024;
    private static final int ASYNC_VIEW_THRESHOLD = 200;
    private static final int CREATE=101, OPEN=102, FOLDER=103, BACKUP=106,
            ARCHIVE=107, ARCHIVE_TARGET=108, EXPORT=109, ORIGINAL=112;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor previews = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(24), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final ExecutorService viewSorter = Executors.newSingleThreadExecutor();
    private volatile long viewGeneration;
    private final LruCache<String,Bitmap> thumbnails = new LruCache<String,Bitmap>(12*1024*1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private VaultRepository vault;
    private LinearLayout page;
    private TextView title;
    private ImageButton back;
    private VaultGrid grid;
    private List<MediaSections.Row> gridRows=Collections.emptyList();
    private List<String> rowIds=Collections.emptyList();
    private boolean groupedByAdded;
    private String resumeMove,shownMove;
    private TextView moveStatus;
    private TextView progressNote;
    private String progressText="";
    private final android.os.Handler moveHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable movePoll=new Runnable(){public void run(){
        if(foreground&&!isFinishing()){showMoveProgress();moveHandler.postDelayed(this,1000);}
    }};
    private boolean screenOffRegistered;
    private final BroadcastReceiver screenOffReceiver=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(!Intent.ACTION_SCREEN_OFF.equals(intent==null?null:intent.getAction()))return;
            picker=0;
            if(busy)lockAfterWork=true;
            lock();
        }
    };
    private TextView empty;
    private View sort;
    private MediaBrowseUi browse;
    private String filename="";
    private boolean searchExpanded;
    private String gallerySelection;
    private int picker;
    private boolean busy, foreground, lockAfterWork;
    private Dialog dialog;
    private PopupWindow toolbarMenu;
    private Uri archiveUri;
    private JSONObject restoring;
    private List<VaultRepository.Source> cleanupSources = Collections.emptyList();
    private List<JSONObject> assets=Collections.emptyList(), rows = Collections.emptyList(), exporting = Collections.emptyList();
    private final Set<String> selected = new LinkedHashSet<>();

    private interface ProgressJob<T> { T run(Consumer<String> progress) throws Exception; }
    private record SortEntry(JSONObject asset, String id, String name, long added, long modified, long size) {}

    private static final class WipeableByteArrayOutputStream extends ByteArrayOutputStream {
        WipeableByteArrayOutputStream(int size) { super(size); }
        byte[] rawBuffer() { return buf; }
        int rawCount() { return count; }
        void wipe() {
            Arrays.fill(buf, (byte) 0);
            count = 0;
        }
    }

    static void fromGallery(Activity activity, List<Long> ids) {
        if (!ids.isEmpty()) activity.startActivity(new Intent(activity, VaultActivity.class)
                .putExtra("selection", SelectionStore.save(activity, ids)));
    }

    @Override protected void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        IntentFilter screenOffFilter=new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(screenOffReceiver,screenOffFilter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenOffReceiver,screenOffFilter);
        screenOffRegistered=true;
        gallerySelection = state == null ? getIntent().getStringExtra("selection") : state.getString("selection");
        picker = state == null ? 0 : state.getInt("picker");
        resumeMove=state==null?getIntent().getStringExtra(VaultMoveJobs.EXTRA):state.getString(VaultMoveJobs.EXTRA);
        shownMove=state==null?resumeMove:state.getString("shownMove");
        if(state!=null&&state.containsKey("archiveUri"))archiveUri=Uri.parse(state.getString("archiveUri"));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setFitsSystemWindows(true);
        setContentView(page);
        SettingsUi.chrome(this, page);
        WORK.execute(()->{
            File[] leftovers=getCacheDir().listFiles((directory,name)->name.startsWith("vault-preview-"));
            if(leftovers!=null)for(File leftover:leftovers)if(leftover.isFile())leftover.delete();
        });
        render();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("selection", gallerySelection);
        state.putInt("picker", picker);
        state.putString(VaultMoveJobs.EXTRA,resumeMove);
        state.putString("shownMove",shownMove);
        if(archiveUri!=null)state.putString("archiveUri",archiveUri.toString());
        super.onSaveInstanceState(state);
    }

    @Override protected void onStart() { super.onStart(); foreground = true; moveHandler.post(movePoll); }
    @Override protected void onStop() {
        foreground = false;
        moveHandler.removeCallbacks(movePoll);
        if (picker == 0) {
            if (busy) lockAfterWork = true;
            else lock();
        }
        super.onStop();
    }
    @Override protected void onDestroy() {
        if(screenOffRegistered){
            try{unregisterReceiver(screenOffReceiver);}catch(IllegalArgumentException ignored){}
            screenOffRegistered=false;
        }
        lock();
        previews.shutdownNow();
        viewSorter.shutdownNow();
        super.onDestroy();
    }
    @Override public void onBackPressed() {
        if (!selected.isEmpty()) clearSelection();
        else if(browse!=null&&browse.expanded())browse.toggle();
        else super.onBackPressed();
    }

    private void lock() {
        viewGeneration++;
        VaultRepository old = vault;
        vault = null;
        assets = Collections.emptyList();
        rows = Collections.emptyList();
        gridRows=Collections.emptyList();
        rowIds=Collections.emptyList();
        filename="";
        searchExpanded=false;
        progressText="";
        progressNote=null;
        exporting = Collections.emptyList();
        selected.clear();
        restoring = null;
        cleanupSources = Collections.emptyList();
        previews.getQueue().clear();
        thumbnails.evictAll();
        if (dialog != null) dialog.dismiss();
        if (old != null) WORK.execute(old::close);
        if (!isDestroyed() && page != null) render();
    }

    private void render() {
        if(toolbarMenu!=null){toolbarMenu.dismiss();toolbarMenu=null;}
        if(browse!=null){searchExpanded=vault!=null&&browse.expanded();browse.close();browse=null;}
        page.removeAllViews();
        grid = null;
        sort=null;
        progressNote=null;
        LinearLayout bar = SettingsUi.toolbar(this, "加密保险箱");
        back = (ImageButton)bar.getChildAt(0);
        back.setOnClickListener(v -> onBackPressed());
        title = (TextView)bar.getChildAt(1);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.getLayoutParams().height = ViewGroup.LayoutParams.MATCH_PARENT;
        page.addView(bar);
        moveStatus=SettingsUi.note(this,"");
        page.addView(moveStatus);
        showMoveProgress();
        updateSelection();
        if (busy) {
            progressNote = SettingsUi.note(this, progressText.isEmpty() ? "正在处理并验证数据…" : progressText);
            page.addView(progressNote);
            return;
        }
        ImageButton more=ToolbarIcons.button(this,"more","保险箱操作",()->{});
        more.setOnClickListener(v->{if(vault==null)lockedActions(v);else actions(v);});
        bar.addView(more);
        if (vault == null) {
            String saved = getSharedPreferences("vault", 0).getString("tree", "");
            page.addView(SettingsUi.note(this, saved.isEmpty()
                    ?"点击右上角更多菜单创建或恢复保险箱。"
                    :"保险箱正本存放在独立目录。重装后，重新授权原目录并输入恢复密码或恢复码即可读取。"));
            if(resumeMove!=null)page.addView(SettingsUi.note(this,"解锁原保险箱后继续移入任务。"));
            if (!saved.isEmpty()) {
                Uri tree = Uri.parse(saved);
                if (VaultDeviceKey.configured(this, tree)) button(page, "使用生物识别快速解锁", () -> fastUnlock(tree));
                button(page, "使用恢复凭证解锁", () -> credentials("输入恢复凭证", (secret, code) -> open(tree, secret, code, false)));
            }
            button(page, AppLockManager.isEnabled(this) ? "应用锁与隐私保护（已开启）" : "应用锁与隐私保护",
                    () -> AppLockActivity.showSettingsDialog(this));
            return;
        }
        ImageButton search=ToolbarIcons.button(this,"search","搜索文件名",()->{});
        ImageButton order=ToolbarIcons.button(this,"sort","排序",()->{});
        order.setOnClickListener(v->toolbarMenu=ToolbarChoices.sort(this,order,"vault",
                new String[]{"added","name","size","modified"},new String[]{"加入保险箱时间","文件名","文件大小","原始修改时间"},false,this::applyView));
        sort=order;
        bar.addView(search,2);
        bar.addView(order,3);
        browse=new MediaBrowseUi(this,title,search,filename,searchExpanded,value->{filename=value;applyView();});
        if (vault.fallback()) page.addView(SettingsUi.note(this, "最新索引未通过认证，正在显示较早的只读快照。"));
        empty=SettingsUi.note(this,"");
        page.addView(empty);
        grid = new VaultGrid();
        grid.setItemsCanFocus(true);
        grid.setDivider(null);
        grid.setDividerHeight(0);
        grid.setAdapter(new VaultAdapter());
        page.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));
        applyView();
    }

    private void toggle(int position) {
        String id=rowIds.get(position);
        grid.anchor=id;
        if (!selected.add(id)) selected.remove(id);
        updateSelection();
    }

    private void clearSelection() {
        selected.clear();
        if(grid!=null)grid.anchor=null;
        updateSelection();
    }

    private void toggleAll() {
        if (selected.size() == rows.size()) selected.clear();
        else for (JSONObject row : rows) selected.add(row.optString("id"));
        updateSelection();
    }

    private void updateSelection() {
        boolean active = !selected.isEmpty();
        if (active) SelectionUi.count(title, selected.size(), rows.size());
        else {
            title.setText("加密保险箱");
            title.setContentDescription(null);
        }
        title.setOnClickListener(active && !busy ? v -> toggleAll() : null);
        title.setClickable(active && !busy);
        back.setImageDrawable(new ToolbarIcons.Icon(active ? "close" : "back", Color.WHITE));
        back.setContentDescription(active ? "退出选择" : "返回");
        back.setTooltipText(active ? "退出选择" : "返回");
        if(browse!=null)browse.selecting(active);
        if(sort!=null)sort.setVisibility(active?View.GONE:View.VISIBLE);
        if (grid == null) return;
        for (int i = 0; i < grid.getChildCount(); i++) {
            if(!(grid.getChildAt(i) instanceof LinearLayout row)||row instanceof MediaGroupHeader)continue;
            for(int column=0;column<row.getChildCount();column++){
                View tile=row.getChildAt(column);
                updateChecked(tile,selected.contains(tile.getTag()));
            }
        }
    }

    private static void updateChecked(View tile, boolean checked) {
        tile.setActivated(checked);
        View overlay=tile.findViewById(R.id.selectionOverlay);
        if(overlay!=null)overlay.setVisibility(checked?View.VISIBLE:View.GONE);
    }

    private void button(LinearLayout parent, String name, Runnable action) {
        parent.addView(SettingsUi.row(this, name, null, action));
        SettingsUi.divider(parent);
    }

    private void actions(View anchor) {
        if (vault == null || busy) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (!selected.isEmpty()) {
            if(!vault.fallback()){
                labels.add("移出所选媒体");
                actions.add(()->askRemove(rows.stream().filter(row->selected.contains(row.optString("id")))
                        .collect(java.util.stream.Collectors.toList()),true));
            }
            labels.add("导出所选媒体");
            actions.add(() -> askExport(rows.stream().filter(row -> selected.contains(row.optString("id")))
                    .collect(java.util.stream.Collectors.toList())));
        } else if (!vault.fallback()) {
            labels.add("从文件夹批量导入"); actions.add(this::askFolderImport);
            if(!cleanupSources.isEmpty()){labels.add("清理上次导入的源文件");actions.add(this::confirmCleanup);}
        }
        labels.add("保险箱备份"); actions.add(this::askBackup);
        labels.add("检查全部对象完整性"); actions.add(() -> {
            VaultRepository current = vault;
            work(current::health, report -> message("完整性报告", report));
        });
        if (!vault.fallback()) { labels.add("设置本机生物识别解锁"); actions.add(this::enableFastUnlock); }
        labels.add("应用锁与隐私保护"); actions.add(() -> AppLockActivity.showSettingsDialog(this));
        toolbarMenu=ToolbarChoices.choose(this,anchor,labels.toArray(new String[0]),-1,Gravity.END,null,n->actions.get(n).run());
    }

    private void lockedActions(View anchor) {
        ToolbarChoices.Submenu recovery=new ToolbarChoices.Submenu(1,
                new String[]{"恢复或重新授权现有保险箱","从 .vaultpack 恢复"},-1,index->{
                    if(index==0){
                        explain("恢复或重新授权现有保险箱",
                                "适用于重装、换机或目录授权失效。选择含有完整保险箱文件的原目录或整目录副本，再输入恢复密码或恢复码。次元相册会核验保险箱并打开它。",
                                "选择保险箱文件夹",()->tree(OPEN,true));
                    }else{
                        explain("从 .vaultpack 恢复",
                                "选择 .vaultpack 备份文件，再选择一个专用空文件夹。输入该备份对应的恢复密码或恢复码后，次元相册会校验备份并在目标目录重建保险箱。",
                                "选择备份文件",()->document(ARCHIVE,"*/*"));
                    }
                });
        toolbarMenu=ToolbarChoices.choose(this,anchor,new String[]{"创建加密保险箱","恢复保险箱"},
                -1,Gravity.END,recovery,index->explain("创建加密保险箱",
                        "在本机共享存储中选择一个专用空文件夹。请勿用其他应用修改、删除或重命名保险箱内部文件。恢复密码和随机恢复码均可独立解锁，请离线保管恢复凭证。",
                        "选择空文件夹",()->tree(CREATE,true)));
    }

    private void explain(String title,String text,String button,Runnable proceed) {
        show(new AlertDialog.Builder(this).setTitle(title).setMessage(text)
                .setNegativeButton("取消",null).setPositiveButton(button,(d,n)->proceed.run()));
    }

    private void askFolderImport() {
        show(new AlertDialog.Builder(this).setTitle("从文件夹批量导入")
                .setMessage("选择一个文件夹。保险箱会检查该文件夹及其子文件夹，并导入支持的媒体及对应元数据。")
                .setNegativeButton("取消",null)
                .setPositiveButton("选择文件夹",(d,n)->tree(FOLDER,true)));
    }

    private void tree(int action, boolean write) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        if (write) intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        launch(action, intent);
    }

    private void document(int action, String type) {
        launch(action, new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION));
    }

    private void launch(int action, Intent intent) {
        picker = action;
        try { startActivityForResult(intent, action); }
        catch (ActivityNotFoundException unavailable) { picker = 0; message("无法打开", "设备没有提供相应的系统文件选择器。"); }
    }

    @Override protected void onActivityResult(int action, int result, Intent data) {
        super.onActivityResult(action, result, data);
        if (action != picker) return;
        picker = 0;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            if (action == CREATE || action == OPEN || action == ARCHIVE_TARGET || action == FOLDER || action == EXPORT || action == BACKUP) {
                VaultFiles.Saf directory = (VaultFiles.Saf)VaultFiles.tree(this, uri);
                VaultFiles.grant(this, data, action != FOLDER && action != OPEN);
                if (action == CREATE) create(uri, directory);
                else if (action == OPEN) credentials("输入恢复凭证", (secret, code) -> open(uri, secret, code, true));
                else if (action == FOLDER) {
                    if (vault == null) throw new IOException("请先解锁保险箱");
                    work(() -> VaultSources.folder(directory), this::review);
                } else if (action == ARCHIVE_TARGET) restoreArchive(uri, directory);
                else if (action == BACKUP) writeBackup(directory);
                else export(directory);
            } else if(action==ORIGINAL){
                JSONObject asset=restoring;
                restoring=null;
                VaultFiles.Saf directory=(VaultFiles.Saf)VaultFiles.tree(this,uri);
                VaultFiles.grant(this,data,true);
                if(asset==null||vault==null)throw new IOException("图片选择已失效，请重新选择");
                removeProtection(Collections.singletonList(asset),DocumentsContract.getDocumentId(directory.root));
            } else if (action == ARCHIVE) {
                archiveUri = uri;
                tree(ARCHIVE_TARGET, true);
            }
        } catch (Exception error) { message("操作未完成", SidecarManager.message(error)); }
    }

    private void create(Uri uri, VaultFiles files) {
        String code = VaultRepository.newCode();
        LinearLayout body = form();
        body.addView(SettingsUi.note(this, "长按下方恢复码即可复制，再粘贴到确认框。请另外离线保存恢复码。恢复密码和恢复码都能独立解锁。"));
        TextView display = Ui.title(this, code, 18);
        display.setTypeface(android.graphics.Typeface.MONOSPACE); body.addView(display);
        display.setContentDescription("长按复制完整恢复码");
        display.setOnLongClickListener(view->{copyRecoveryCode(this,code);return true;});
        EditText confirm = field(body, "粘贴或输入恢复码", false);
        EditText password = field(body, "恢复密码（至少 12 个字符）", true);
        EditText repeated = field(body, "再次输入恢复密码", true);
        AlertDialog confirmDialog = show(new AlertDialog.Builder(this).setTitle("创建加密保险箱")
                .setView(scroller(body)).setPositiveButton("创建", null).setNegativeButton("取消", null));
        confirmDialog.getButton(-1).setOnClickListener(v -> {
            if (!code.equals(confirm.getText().toString().trim())) { confirm.setError("恢复码不一致"); return; }
            String value = password.getText().toString();
            if (value.length() < 12 || value.length() > 256 || !value.equals(repeated.getText().toString())) {
                password.setError("请输入一致的 12–256 字符恢复密码"); return;
            }
            char[] secret = value.toCharArray();
            password.setText(""); repeated.setText(""); confirm.setText("");
            confirmDialog.dismiss();
            work(() -> {
                try { return VaultRepository.create(files, secret, code); }
                finally { Arrays.fill(secret, '\0'); }
            }, opened -> accept(uri, opened));
        });
    }

    static void copyRecoveryCode(Context context,String code){
        ClipboardManager clipboard=context.getSystemService(ClipboardManager.class);
        ClipData clip=ClipData.newPlainText("保险箱恢复码",code);
        android.os.PersistableBundle extras=new android.os.PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE,true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
        if(android.os.Build.VERSION.SDK_INT<33)Ui.toast(context,"恢复码已复制");
    }

    private interface CredentialAction { void run(char[] secret, boolean code); }

    private void credentials(String title, CredentialAction action) {
        LinearLayout body = form();
        CheckBox code = new CheckBox(this); code.setText("使用随机恢复码"); body.addView(code);
        EditText password = field(body, "恢复密码或恢复码", true);
        AlertDialog prompt = show(new AlertDialog.Builder(this).setTitle(title)
                .setView(body).setPositiveButton("验证", null).setNegativeButton("取消", null));
        prompt.getButton(-1).setOnClickListener(v -> {
            if (password.length() == 0 || password.length() > 256) { password.setError("请输入有效凭证"); return; }
            char[] secret = password.getText().toString().toCharArray();
            password.setText(""); prompt.dismiss();
            action.run(secret, code.isChecked());
        });
    }

    private static final class Recovered implements AutoCloseable {
        final VaultRepository repository;
        final String report;
        Recovered(VaultRepository repository, String report) { this.repository=repository; this.report=report; }
        @Override public void close() { repository.close(); }
    }

    private void open(Uri uri, char[] secret, boolean code, boolean verifyAll) {
        work(() -> {
            VaultRepository opened = null;
            try {
                opened = VaultRepository.open(VaultFiles.tree(this, uri), secret, code);
                return new Recovered(opened, verifyAll ? opened.health() : null);
            } catch (Exception error) { if (opened != null) opened.close(); throw error; }
            finally { Arrays.fill(secret, '\0'); }
        }, recovered -> {
            if (recovered.report == null) { accept(uri, recovered.repository); return; }
            boolean[] accepted = {false};
            AlertDialog report = show(new AlertDialog.Builder(this).setTitle("恢复核对")
                    .setMessage(recovered.report).setPositiveButton("打开", (d, n) -> {
                        accepted[0] = true; accept(uri, recovered.repository);
                    }).setNegativeButton("取消", null));
            report.setOnDismissListener(d -> { if (!accepted[0]) recovered.close(); });
        });
    }

    private void enableFastUnlock() {
        VaultRepository current = vault;
        Uri tree = Uri.parse(getSharedPreferences("vault", 0).getString("tree", ""));
        try { VaultDeviceKey.enroll(this, tree, current, text -> { if(foreground)message("本机快速解锁", text); }); }
        catch (Exception unavailable) { message("本机快速解锁", SidecarManager.message(unavailable)); }
    }

    private void fastUnlock(Uri tree) {
        try {
            VaultDeviceKey.unlock(this, tree, (id, key) -> {
                if (!foreground || busy) { Arrays.fill(key, (byte)0); return; }
                work(() -> {
                    try { return VaultRepository.openWithDevice(VaultFiles.tree(this, tree), id, key); }
                    finally { Arrays.fill(key, (byte)0); }
                }, opened -> accept(tree, opened));
            }, error -> { if(foreground)message("快速解锁未完成", error); });
        } catch (Exception unavailable) { message("快速解锁未完成", "请使用恢复密码或恢复码。"); }
    }

    private void accept(Uri uri, VaultRepository opened) {
        if(VaultMoveJobs.active(opened.id)){
            WORK.execute(opened::close);
            message("保险箱正在处理","移入任务运行中，可在文件任务中查看进度。");
            return;
        }
        if(resumeMove!=null){
            FileJobs store=FileJobs.get(this);
            FileJobs.Summary saved=store.summary(resumeMove);
            if(saved==null||"COMPLETE".equals(saved.status)||"LIBRARY_CHANGED".equals(saved.status))resumeMove=null;
            else if(opened.fallback()||!opened.id.equals(store.vaultDestination(resumeMove))){
                WORK.execute(opened::close);
                message("暂时无法继续移入","请选择并解锁原保险箱。");
                return;
            }
        }
        VaultRepository previous = vault;
        if (previous != null) WORK.execute(previous::close);
        vault = opened;
        selected.clear();
        thumbnails.evictAll();
        getSharedPreferences("vault", 0).edit().putString("tree", uri.toString()).apply();
        if(resumeMove!=null){
            try{launchMove(resumeMove,opened);}
            catch(RuntimeException error){refresh();message("暂时无法继续移入",SidecarManager.message(error));}
            return;
        }
        refresh();
        if (gallerySelection != null && !opened.fallback()) {
            String token = gallerySelection;
            gallerySelection = null;
            work(() -> VaultSources.gallery(this, SelectionStore.read(this, token)), this::review);
        }
    }

    private void review(VaultSources.Review review) {
        for (VaultSources.Row row : review.images) {
            if (!row.decisionRequired) continue;
            List<String> choices = new ArrayList<>();
            for (VaultSources.Candidate candidate : row.choices)
                choices.add(candidate.name + (review.images.stream().anyMatch(other -> other != row && other.selected == candidate)
                        ? "（已关联其他图片）" : ""));
            choices.add("仅导入图片，将未关联的 XMP 单独保管");
            show(new AlertDialog.Builder(this).setTitle("确认 XMP 归属 · " + row.name)
                    .setItems(choices.toArray(new String[0]), (d, n) -> {
                        if (n < row.choices.size()) {
                            VaultSources.Candidate choice = row.choices.get(n);
                            if (review.images.stream().anyMatch(other -> other != row && other.selected == choice)) {
                                review(review); return;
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
            showImportPreview(sources,review.images.size(),review.offerMove&&!review.images.isEmpty());
        } catch (Exception error) { message("无法导入", SidecarManager.message(error)); }
    }

    private void showImportPreview(List<VaultRepository.Source> sources,int mediaCount,boolean move) {
        long linked=sources.stream().filter(source->source.xmp!=null).count();
        LinearLayout body=form();
        body.addView(Ui.title(this,mediaCount+" 项媒体 · "+linked+" 个配对 XMP · 共 "+(sources.size()+linked)+" 个文件",15));
        TextView files=Ui.muted(this,"");
        files.setPadding(0,Ui.dp(this,8),0,Ui.dp(this,8));
        files.setLineSpacing(Ui.dp(this,4),1);
        int height=Ui.dp(this,Math.min(260,Math.max(100,getResources().getConfiguration().screenHeightDp/3)));
        ScrollView list=new ScrollView(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int limit=MeasureSpec.getMode(heightSpec)==MeasureSpec.UNSPECIFIED
                        ?height:Math.min(MeasureSpec.getSize(heightSpec),height);
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };
        list.addView(files);
        body.addView(list,new LinearLayout.LayoutParams(-1,-2));

        int pages=(sources.size()+IMPORT_PAGE_SIZE-1)/IMPORT_PAGE_SIZE;
        int[] page={0};
        LinearLayout nav=new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        Button previous=Ui.button(this,"上一页"),next=Ui.button(this,"下一页");
        TextView count=Ui.muted(this,"");
        count.setGravity(Gravity.CENTER);
        nav.addView(previous,new LinearLayout.LayoutParams(-2,-2));
        nav.addView(count,new LinearLayout.LayoutParams(0,-2,1));
        nav.addView(next,new LinearLayout.LayoutParams(-2,-2));
        if(pages>1)body.addView(nav);
        Runnable renderPage=()->{
            StringBuilder names=new StringBuilder();
            int start=page[0]*IMPORT_PAGE_SIZE,end=Math.min(start+IMPORT_PAGE_SIZE,sources.size());
            for(int i=start;i<end;i++){
                VaultRepository.Source source=sources.get(i);
                if(names.length()>0)names.append('\n');
                if(!source.directory.isEmpty())names.append(source.directory).append('/');
                names.append(source.name).append(" · ").append(state(source.status));
            }
            files.setText(names);
            list.scrollTo(0,0);
            count.setText("第 "+(page[0]+1)+" / "+pages+" 页");
            previous.setEnabled(page[0]>0);
            next.setEnabled(page[0]+1<pages);
        };
        previous.setOnClickListener(v->{page[0]--;renderPage.run();});
        next.setOnClickListener(v->{page[0]++;renderPage.run();});
        renderPage.run();
        TextView note=Ui.muted(this,move?"移入会先校验加密副本，再移除原媒体及已配对的 XMP。未配对的 XMP 保留在原处。":"复制会保留原文件。");
        note.setPadding(0,Ui.dp(this,8),0,0);
        body.addView(note);
        AlertDialog.Builder dialog=new AlertDialog.Builder(this).setTitle("导入预览").setView(body)
                .setNegativeButton("取消",null);
        if(move)dialog.setPositiveButton("移入保险箱",(d,n)->moveSources(sources))
                .setNeutralButton("仅复制",(d,n)->copySources(sources));
        else dialog.setPositiveButton("仅复制",(d,n)->copySources(sources));
        show(dialog);
    }

    private void copySources(List<VaultRepository.Source> sources){
        VaultRepository current=vault;
        if(current!=null)work(()->current.importSources(sources),count->{
            cleanupSources=sources.stream().filter(source->source.original!=null&&source.committedAsset!=null)
                    .collect(java.util.stream.Collectors.toList());
            refresh();message("复制完成","已提交并验证 "+count+" 项，原文件已保留。");
        });
    }

    private void moveSources(List<VaultRepository.Source> sources){
        VaultRepository current=vault;
        if(current==null)return;
        work(()->FileJobs.get(this).createVault(current,sources),task->{
            try{launchMove(task,current);}
            catch(RuntimeException failure){message("无法启动移入任务","可到文件任务中选择继续，再次解锁保险箱。");}
        });
    }

    private void launchMove(String task,VaultRepository repository){
        VaultMoveJobs.launch(this,task,repository);
        resumeMove=null;
        shownMove=task;
        vault=null;
        lock();
        TaskFeedback.requestNotifications(this);
    }

    private void showMoveProgress(){
        TextView note=moveStatus;
        if(note==null)return;
        String task=shownMove!=null?shownMove:VaultMoveJobs.current();
        if(task==null){note.setVisibility(View.GONE);return;}
        FileJobs.Summary summary=FileJobs.get(this).summary(task);
        if(summary==null){note.setVisibility(View.GONE);return;}
        note.setVisibility(View.VISIBLE);
        note.setText("移入保险箱 · "+summary.done+" / "+summary.total+" 已完成"
                +(summary.failed>0?" · "+summary.failed+" 项未完成":"")+"\n"+FileJobsActivity.status(summary.status)+" · 查看文件任务");
        note.setOnClickListener(v->startActivity(new Intent(this,FileJobsActivity.class).putExtra("task",task)));
    }

    private void confirmCleanup(){
        VaultRepository current=vault;
        List<VaultRepository.Source> sources=new ArrayList<>(cleanupSources);
        show(new AlertDialog.Builder(this).setTitle("永久清理源文件")
                .setMessage("将再次用恢复凭证独立打开保险箱，并核对这些源文件的原始内容。只有校验通过且关联明确的 "
                        +sources.size()+" 张图片及随行 XMP 才会从源目录删除。此操作不清除其他设备或云端的副本。")
                .setPositiveButton("验证并清理",(dialog,which)->credentials("验证恢复凭证",(secret,code)->work(progress->{
                    try(VaultRepository recovered=VaultRepository.open(current.files,secret,code)){
                        if(recovered.fallback())throw new IOException("保险箱已回退，未删除源文件");
                        Map<String,JSONObject> assets=new HashMap<>();
                        for(JSONObject row:recovered.assetsView())assets.put(row.getString("id"),row);
                        int done=0,processed=0,total=sources.size();
                        List<String> problems=new ArrayList<>();
                        progress.accept("已处理 0 / "+total);
                        for(VaultRepository.Source source:sources){
                            try{
                                JSONObject asset=assets.get(source.committedAsset);
                                if(asset==null)throw new IOException("未找到已提交资产，未删除");
                                VaultSources.cleanVerifiedOriginal(this,recovered,source,asset);done++;
                            }catch(Exception error){if(problems.size()<8)problems.add(source.name+" · "+SidecarManager.message(error));}
                            progress.accept("已处理 "+(++processed)+" / "+total);
                        }
                        return "已清理 "+done+" / "+total+" 组。"+(problems.isEmpty()?"":"\n\n"+String.join("\n",problems));
                    }finally{Arrays.fill(secret,'\0');}
                },report->{cleanupSources=Collections.emptyList();message("源文件清理结果",report);})))
                .setNegativeButton("取消",null));
    }

    private void askBackup() {
        explain("保险箱备份",
                "备份会把当前保险箱的媒体和元数据写成一个加密的 .vaultpack 文件，并读回校验。请选保险箱之外的文件夹，单独保管恢复密码或恢复码。还原时，在保险箱入口的「恢复保险箱」菜单选择「从 .vaultpack 恢复」。",
                "备份到文件夹",()->tree(BACKUP,true));
    }

    private void writeBackup(VaultFiles.Saf directory) throws IOException {
        VaultRepository current = vault;
        if (current == null) throw new IOException("请先解锁保险箱");
        String name="AnimeShelf-"+new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",Locale.ROOT).format(new Date());
        work(()->VaultArchive.backupTo(getCacheDir(),current,directory,name),
                filename->message("备份完成",filename+" 已读回并通过全部对象校验。恢复凭证须单独保管。"));
    }

    private void restoreArchive(Uri target, VaultFiles directory) throws IOException {
        Uri source = archiveUri;
        archiveUri = null;
        if (source == null) throw new IOException("备份文件选择已失效，请重新选择");
        credentials("输入恢复凭证", (secret, code) -> work(() -> {
            try (InputStream in = getContentResolver().openInputStream(source)) {
                if (in == null) throw new IOException("无法读取归档");
                try (VaultArchive archive = VaultArchive.read(getCacheDir(), in, secret, code)) {
                    archive.restore(directory, secret, code);
                    VaultRepository reopened = VaultRepository.open(directory, secret, code);
                    try { return new Recovered(reopened, reopened.health()); }
                    catch (Exception error) { reopened.close(); throw error; }
                }
            } finally { Arrays.fill(secret, '\0'); }
        }, recovered -> { accept(target, recovered.repository); message("归档恢复完成", recovered.report); }));
    }

    private void askExport(List<JSONObject> assets) {
        show(new AlertDialog.Builder(this).setTitle("导出媒体")
                .setMessage("导出为未加密状态的媒体。重名时，媒体和对应的元数据文件会一起编号。保险箱中的原媒体仍会保留。")
                .setPositiveButton("导出到文件夹", (d, n) -> { exporting = new ArrayList<>(assets); tree(EXPORT, true); })
                .setNegativeButton("取消", null));
    }

    private void askRemove(List<JSONObject> assets,boolean multi){
        if(assets.isEmpty()||vault==null||vault.fallback())return;
        boolean needsDirectory=assets.size()==1&&assets.get(0).optString("originalDirectory","").isEmpty();
        show(new AlertDialog.Builder(this).setTitle(multi?"从保险箱移出所选媒体":"从保险箱移出当前媒体")
                .setMessage((needsDirectory?"没有记录原目录。请手动选中当初的原目录。\n\n":"")
                        +"会在原目录恢复媒体和对应的元数据，并校验内容和原修改时间。已开启统一文件授权时，可重建缺失的原目录。遇到同名冲突时会保留保险箱副本。")
                .setPositiveButton(needsDirectory?"选择原目录":"还原到原目录",(d,n)->{
                    if(needsDirectory){restoring=assets.get(0);tree(ORIGINAL,true);}
                    else removeProtection(assets,null);
                }).setNegativeButton("取消",null));
    }

    private void removeProtection(List<JSONObject> assets,String directory){
        VaultRepository current=vault;
        if(current==null)return;
        work(()->VaultOriginal.restoreBatch(this,current,assets,directory),
                report->{refresh();message("移出结果",report);});
    }

    private void export(VaultFiles.Saf directory) throws IOException {
        VaultRepository current = vault;
        List<JSONObject> assets = exporting;
        exporting = Collections.emptyList();
        if (current == null || assets.isEmpty()) throw new IOException("请重新选择要导出的图片");
        work(progress -> {
            VaultExport.Session session = VaultExport.session(current, directory);
            int ok = 0, processed = 0, total = assets.size();
            List<String> problems = new ArrayList<>();
            progress.accept("已处理 0 / " + total);
            for (JSONObject asset : assets) {
                try { session.write(asset); ok++; }
                catch (Exception error) { if (problems.size() < 8) problems.add(asset.optString("name") + " · " + SidecarManager.message(error)); }
                progress.accept("已处理 " + (++processed) + " / " + total);
            }
            return "已校验 " + ok + " / " + total + " 项" + (problems.isEmpty() ? "" : "\n\n" + String.join("\n", problems));
        }, report -> message("导出结果", report));
    }

    private void view(int position) {
        JSONObject asset = rows.get(position);
        VaultRepository current = vault;
        LinearLayout body = form();
        ImageView image = new ImageView(this); image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        body.addView(image, new LinearLayout.LayoutParams(-1, Ui.dp(this, 320)));
        body.addView(SettingsUi.note(this, state(asset.optString("status"))));
        LinearLayout navigation = new LinearLayout(this);
        Button prev = new Button(this); prev.setText("上一张"); prev.setEnabled(position > 0);
        Button next = new Button(this); next.setText("下一张"); next.setEnabled(position+1 < rows.size());
        navigation.addView(prev, new LinearLayout.LayoutParams(0, -2, 1));
        navigation.addView(next, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(navigation);
        if(!current.fallback())button(body,"移出当前媒体",()->{dialog.dismiss();askRemove(Collections.singletonList(asset),false);});
        button(body,"导出当前媒体",()->{dialog.dismiss();askExport(Collections.singletonList(asset));});
        if(!current.fallback())button(body,"编辑元数据",()->{dialog.dismiss();edit(asset);});
        AlertDialog preview = show(new AlertDialog.Builder(this).setTitle(asset.optString("name"))
                .setView(scroller(body)).setPositiveButton("关闭", null));
        prev.setOnClickListener(v -> { preview.dismiss(); view(position-1); });
        next.setOnClickListener(v -> { preview.dismiss(); view(position+1); });
        preview.setOnDismissListener(d -> image.setImageDrawable(null));
        previews.execute(() -> {
            Bitmap bitmap = decode(current, asset, 1400);
            runOnUiThread(() -> {
                if (vault != current || !preview.isShowing()) return;
                if (bitmap != null) image.setImageBitmap(bitmap);
                else image.setContentDescription("此格式无法预览，可原样导出");
            });
        });
    }

    private void edit(JSONObject asset) {
        VaultRepository current = vault;
        work(() -> {
            JSONObject local = asset.optJSONObject("annotations");
            if (local != null) return local;
            byte[] bytes = current.xmp(asset);
            XmpCodec.Data data;
            try { data = bytes == null ? new XmpCodec.Data() : XmpCodec.read(bytes); }
            catch (Exception malformed) { return new JSONObject().put("readOnlyXmp", true); }
            return new JSONObject().put("tags", new JSONArray(data.tags)).put("rating", data.rating == null ? 0 : data.rating)
                    .put("favorite", Boolean.TRUE.equals(data.favorite));
        }, annotations -> editor(asset, annotations, !annotations.optBoolean("readOnlyXmp") && !"ORPHAN".equals(asset.optString("status"))));
    }

    private void editor(JSONObject asset, JSONObject annotations, boolean writable) {
        LinearLayout body = form();
        EditText name = field(body, "文件名", false); name.setText(asset.optString("name"));
        EditText tags = field(body, "标签，每行一个", false);
        tags.setSingleLine(false); tags.setMinLines(2);
        JSONArray values = annotations.optJSONArray("tags");
        if (values != null) {
            List<String> list = new ArrayList<>();
            for (int i=0;i<values.length();i++) list.add(values.optString(i));
            tags.setText(String.join("\n", list));
        }
        Spinner stars = DisplayOptions.choices(this, new String[]{"未评分","1 星","2 星","3 星","4 星","5 星"});
        stars.setSelection(Math.max(0, Math.min(5, annotations.optInt("rating")))); body.addView(stars);
        CheckBox favorite = new CheckBox(this); favorite.setText("收藏"); favorite.setChecked(annotations.optBoolean("favorite")); body.addView(favorite);
        tags.setEnabled(writable); stars.setEnabled(writable); favorite.setEnabled(writable);
        if(!writable)body.addView(SettingsUi.note(this,"XMP 无法编辑，原始字节会保留。仍可重命名或原样导出。"));
        VaultRepository current = vault;
        AlertDialog edit = show(new AlertDialog.Builder(this).setTitle("编辑元数据").setView(scroller(body))
                .setPositiveButton("保存", null).setNegativeButton("取消", null));
        edit.getButton(-1).setOnClickListener(v -> {
            try {
                String filename = name.getText().toString().trim();
                VaultRepository.validateName(filename);
                if (!NaturalNames.extension(filename).equals(NaturalNames.extension(asset.optString("name"))))
                    throw new IOException("请保留原扩展名");
                Set<String> labels = new LinkedHashSet<>();
                for (String tag : tags.getText().toString().split("\\R")) if (!tag.trim().isEmpty()) labels.add(tag.trim());
                boolean changed = writable && (annotations.optBoolean("pending")
                        || !new JSONArray(labels).toString().equals(values == null ? "[]" : values.toString())
                        || stars.getSelectedItemPosition() != annotations.optInt("rating")
                        || favorite.isChecked() != annotations.optBoolean("favorite"));
                JSONObject updated = changed ? new JSONObject().put("tags", new JSONArray(labels))
                        .put("rating", stars.getSelectedItemPosition()).put("favorite", favorite.isChecked()) : null;
                edit.dismiss();
                work(() -> { current.update(asset.getString("id"), filename, updated); return true; },
                        complete -> { refresh(); Ui.toast(this, "保险箱已保存"); });
            } catch (Exception error) { name.setError(SidecarManager.message(error)); }
        });
    }

    private Bitmap decode(VaultRepository current, JSONObject asset, int bound) {
        File file = null;
        WipeableByteArrayOutputStream memoryBuffer = null;
        try {
            JSONObject reference = asset.getJSONObject("primary");
            long length = reference.getLong("length");
            if ("ORPHAN".equals(asset.optString("status")) || length > 96L * 1024 * 1024) return null;
            if (length <= MEMORY_PREVIEW_LIMIT) {
                memoryBuffer = new WipeableByteArrayOutputStream((int) Math.max(0L, length));
                current.readObject(asset.getString("id"), "primary", reference, memoryBuffer);
                byte[] plain = memoryBuffer.rawBuffer();
                int plainLen = memoryBuffer.rawCount();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(plain, 0, plainLen, options);
                if (options.outWidth <= 0 || options.outHeight <= 0) return null;
                options.inSampleSize = 1;
                while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > bound * 2) options.inSampleSize *= 2;
                options.inJustDecodeBounds = false;
                return BitmapFactory.decodeByteArray(plain, 0, plainLen, options);
            }
            file = File.createTempFile("vault-preview-", ".tmp", getCacheDir());
            try (OutputStream out = new FileOutputStream(file)) { current.readObject(asset.getString("id"), "primary", reference, out); }
            BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight)/options.inSampleSize > bound*2) options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(file.getPath(), options);
        } catch (Exception | OutOfMemoryError unavailable) { return null; }
        finally {
            if (memoryBuffer != null) memoryBuffer.wipe();
            if (file != null) file.delete();
        }
    }

    private final class VaultGrid extends ListView {
        String anchor;
        private RangeSelection<String> range;
        private boolean touching;
        private float x,y;
        private int last=-1;
        private final Runnable edgeScroll=new Runnable(){
            @Override public void run(){
                if(range==null)return;
                int edge=Math.min(Ui.dp(VaultActivity.this,56),Math.max(1,getHeight()/3));
                int direction=y<edge?-1:y>getHeight()-edge?1:0;
                if(direction!=0){
                    smoothScrollBy(direction*Ui.dp(VaultActivity.this,22),32);
                    int at=tileAt();
                    extend(at>=0?at:edgeTile(direction));
                }
                postDelayed(this,40);
            }
        };

        VaultGrid(){super(VaultActivity.this);}

        void begin(int position){
            int start=selected.isEmpty()?-1:rowIds.indexOf(anchor);
            if(start<0)start=position;
            range=new RangeSelection<>(rowIds,selected,start,!selected.contains(rowIds.get(position)));
            extend(position);
            if(!touching){finishRange();return;}
            requestDisallowInterceptTouchEvent(true);
            post(edgeScroll);
        }

        void extend(int position){
            if(range==null||position<0||position>=rowIds.size())return;
            last=position;
            selected.clear();
            selected.addAll(range.at(position));
            updateSelection();
        }

        void finishRange(){
            if(range!=null&&last>=0&&last<rowIds.size())anchor=rowIds.get(last);
            range=null;
            last=-1;
            removeCallbacks(edgeScroll);
            requestDisallowInterceptTouchEvent(false);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event){
            x=event.getX();
            y=event.getY();
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                finishRange();
                touching=true;
            }
            if(range!=null&&action!=MotionEvent.ACTION_DOWN){
                if(action==MotionEvent.ACTION_MOVE)extend(tileAt());
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                    finishRange();
                    touching=false;
                }
                MotionEvent cancel=MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                return true;
            }
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)touching=false;
            return super.dispatchTouchEvent(event);
        }

        private int tileAt(){
            int position=pointToPosition((int)x,(int)y);
            if(position<0||position>=gridRows.size()||gridRows.get(position).header)return -1;
            View child=getChildAt(position-getFirstVisiblePosition());
            if(!(child instanceof LinearLayout line))return -1;
            MediaSections.Row row=gridRows.get(position);
            for(int column=0;column<row.end-row.start;column++){
                View tile=line.getChildAt(column);
                int left=line.getLeft()+tile.getLeft(),top=line.getTop()+tile.getTop();
                if(x>=left&&x<left+tile.getWidth()&&y>=top&&y<top+tile.getHeight())return row.start+column;
            }
            return -1;
        }

        private int edgeTile(int direction){
            int first=getFirstVisiblePosition(),end=Math.min(gridRows.size(),first+getChildCount());
            for(int at=direction<0?first:end-1;at>=first&&at<end;at-=direction){
                MediaSections.Row row=gridRows.get(at);
                if(!row.header)return direction<0?row.start:row.end-1;
            }
            return -1;
        }

        @Override protected void onDetachedFromWindow(){
            finishRange();
            touching=false;
            super.onDetachedFromWindow();
        }
    }

    private final class VaultAdapter extends BaseAdapter {
        @Override public int getCount(){return gridRows.size();}
        @Override public MediaSections.Row getItem(int position){return gridRows.get(position); }
        @Override public long getItemId(int position){return position;}
        @Override public int getViewTypeCount(){return 2;}
        @Override public int getItemViewType(int position){return getItem(position).header?0:1;}
        @Override public boolean areAllItemsEnabled(){return false;}
        @Override public boolean isEnabled(int position){return false;}
        @Override public View getView(int position,View recycled,ViewGroup parent){
            MediaSections.Row entry=getItem(position);
            if(entry.header){
                MediaGroupHeader header=recycled instanceof MediaGroupHeader?(MediaGroupHeader)recycled:new MediaGroupHeader(VaultActivity.this);
                String label=groupedByAdded&&entry.key.isEmpty()?"加入日期未知":entry.label;
                header.bind(label,entry.count,"");
                return header;
            }
            LinearLayout line=recycled instanceof LinearLayout?(LinearLayout)recycled:new LinearLayout(VaultActivity.this);
            int columns=columns(),gap=Ui.dp(VaultActivity.this,2);
            int width=parent.getWidth()>0?parent.getWidth():getResources().getDisplayMetrics().widthPixels;
            int side=Math.max(64,(width-gap*(columns-1))/columns);
            if(line.getChildCount()!=columns)line.removeAllViews();
            for(int column=0;column<columns;column++){
                int index=entry.start+column;
                FrameLayout tile=(FrameLayout)line.getChildAt(column);
                if(index<entry.end){
                    tile=tile(index,tile);
                    tile.setVisibility(View.VISIBLE);
                    tile.setOnClickListener(v->{if(selected.isEmpty())view(index);else toggle(index);});
                    tile.setOnLongClickListener(v->{grid.begin(index);return true;});
                }else{
                    if(tile==null)tile=new FrameLayout(VaultActivity.this);
                    tile.setVisibility(View.INVISIBLE);
                    tile.setOnClickListener(null);
                    tile.setOnLongClickListener(null);
                }
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,side,1);
                if(column>0)size.setMarginStart(gap);
                size.bottomMargin=gap;
                if(tile.getParent()==null)line.addView(tile,column,size);else tile.setLayoutParams(size);
            }
            return line;
        }

        private FrameLayout tile(int position,FrameLayout recycled){
            FrameLayout tile = recycled == null ? new FrameLayout(VaultActivity.this) : (FrameLayout)recycled;
            if (tile.getChildCount() == 0) {
                ImageView preview = new ImageView(VaultActivity.this); preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile.addView(preview, new FrameLayout.LayoutParams(-1, -1));
                TextView name = new TextView(VaultActivity.this); name.setTextColor(Color.WHITE); name.setBackgroundColor(0xa0000000);
                name.setMaxLines(2); tile.addView(name, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
                SelectionOverlay overlay = new SelectionOverlay(VaultActivity.this, null);
                overlay.setId(R.id.selectionOverlay);
                tile.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
            }
            JSONObject asset=rows.get(position);
            String id = asset.optString("id");
            ((TextView)tile.getChildAt(1)).setText(asset.optString("name"));
            tile.setTag(id);
            updateChecked(tile, selected.contains(id));
            tile.setContentDescription(asset.optString("name") + " · " + state(asset.optString("status")));
            ImageView image = (ImageView)tile.getChildAt(0);
            VaultRepository current = vault;
            String key = current.id + ":" + id;
            image.setTag(key);
            Bitmap existing = thumbnails.get(key);
            image.setImageBitmap(existing);
            if (existing == null && !"ORPHAN".equals(asset.optString("status"))) previews.execute(() -> {
                Bitmap bitmap = decode(current, asset, 220);
                runOnUiThread(() -> {
                    if (vault != current || bitmap == null) return;
                    thumbnails.put(key, bitmap);
                    if (key.equals(image.getTag())) image.setImageBitmap(bitmap);
                });
            });
            return tile;
        }
    }

    private void refresh() {
        try { assets = vault == null ? Collections.emptyList() : vault.assetsView(); }
        catch (Exception unavailable) { assets = Collections.emptyList(); }
        render();
    }

    private int columns(){
        return Math.max(2,Math.min(6,getSharedPreferences("display",0).getInt("columns",3)));
    }

    static List<MediaSections.Row> sections(List<JSONObject> assets,String sort,int columns,TimeZone zone){
        List<Models.MediaItem> display=new ArrayList<>(assets.size());
        for(JSONObject asset:assets){
            Models.MediaItem item=new Models.MediaItem();
            item.name=asset.optString("name");
            item.dateModified=asset.optLong("added".equals(sort)?"added":"modified");
            item.size=asset.optJSONObject("primary").optLong("length");
            display.add(item);
        }
        String groupingSort="name".equals(sort)||"size".equals(sort)?sort:"modified";
        return MediaSections.rows(display,columns,"day",groupingSort,1,Collections.emptyMap(),zone);
    }

    private void applyView(){
        if(grid==null)return;
        grid.finishRange();
        SharedPreferences prefs=getSharedPreferences("display",0);
        String sort=prefs.getString("vaultSort","added");
        boolean ascending=prefs.getBoolean("vaultAscending",false);
        int cols=columns();
        TimeZone zone=TimeZone.getDefault();
        String query=filename;
        List<JSONObject> snapshot=assets;
        VaultRepository current=vault;
        long generation=++viewGeneration;
        if(snapshot.size()<=ASYNC_VIEW_THRESHOLD){
            List<JSONObject> sorted=filterAndSort(snapshot,query,sort,ascending);
            List<String> ids=new ArrayList<>(sorted.size());
            for(JSONObject asset:sorted)ids.add(asset.optString("id"));
            List<MediaSections.Row> builtRows=sections(sorted,sort,cols,zone);
            commitView(generation,current,snapshot,sort,sorted,ids,builtRows);
            return;
        }
        if(viewSorter.isShutdown()||isDestroyed())return;
        List<SortEntry> entries=new ArrayList<>(snapshot.size());
        for(JSONObject asset:snapshot){
            JSONObject primary=asset.optJSONObject("primary");
            entries.add(new SortEntry(
                    asset,
                    asset.optString("id"),
                    asset.optString("name"),
                    asset.optLong("added"),
                    asset.optLong("modified"),
                    primary==null?0L:primary.optLong("length")));
        }
        viewSorter.execute(()->{
            if(generation!=viewGeneration)return;
            List<SortEntry> ordered=filterAndSortEntries(entries,query,sort,ascending);
            if(generation!=viewGeneration)return;
            List<JSONObject> sorted=new ArrayList<>(ordered.size());
            List<String> ids=new ArrayList<>(ordered.size());
            List<Models.MediaItem> display=new ArrayList<>(ordered.size());
            boolean byAdded="added".equals(sort);
            for(SortEntry entry:ordered){
                sorted.add(entry.asset);
                ids.add(entry.id);
                Models.MediaItem item=new Models.MediaItem();
                item.name=entry.name;
                item.dateModified=byAdded?entry.added:entry.modified;
                item.size=entry.size;
                display.add(item);
            }
            String groupingSort="name".equals(sort)||"size".equals(sort)?sort:"modified";
            List<MediaSections.Row> builtRows=MediaSections.rows(display,cols,"day",groupingSort,1,Collections.emptyMap(),zone);
            if(generation!=viewGeneration)return;
            runOnUiThread(()->commitView(generation,current,snapshot,sort,sorted,ids,builtRows));
        });
    }

    private void commitView(long generation,VaultRepository current,List<JSONObject> snapshot,String sort,
                            List<JSONObject> sorted,List<String> ids,List<MediaSections.Row> builtRows){
        if(generation!=viewGeneration||grid==null||vault!=current||isDestroyed()||isFinishing())return;
        rows=sorted;
        rowIds=ids;
        groupedByAdded="added".equals(sort);
        gridRows=builtRows;
        if(!selected.isEmpty()){
            Set<String> present=new HashSet<>(ids);
            selected.retainAll(present);
        }
        empty.setText(snapshot.isEmpty()?"":"没有匹配的媒体");
        empty.setVisibility(rows.isEmpty()?View.VISIBLE:View.GONE);
        ((BaseAdapter)grid.getAdapter()).notifyDataSetChanged();
        updateSelection();
    }

    private static List<SortEntry> filterAndSortEntries(List<SortEntry> entries,String filename,String field,boolean ascending){
        String search=filename.trim().toLowerCase(Locale.ROOT);
        List<SortEntry> result=new ArrayList<>();
        Map<SortEntry,String> names=new IdentityHashMap<>();
        for(SortEntry entry:entries){
            if(entry.name.toLowerCase(Locale.ROOT).contains(search)){
                result.add(entry);
                names.put(entry,NaturalNames.key(entry.name));
            }
        }
        Comparator<SortEntry> name=Comparator.comparing(names::get);
        Comparator<SortEntry> order;
        switch(field){
            case "added":order=Comparator.comparingLong(entry->entry.added);break;
            case "name":order=Comparator.<SortEntry,String>comparing(entry->MediaSections.prefix(entry.name,1)).thenComparing(name);break;
            case "size":order=Comparator.comparingLong(entry->entry.size);break;
            default:order=Comparator.comparingLong(entry->entry.modified);break;
        }
        if(!ascending)order=order.reversed();
        if("modified".equals(field)||"added".equals(field)){
            boolean byAdded="added".equals(field);
            order=Comparator.<SortEntry,Boolean>comparing(entry->(byAdded?entry.added:entry.modified)<=0).thenComparing(order);
        }
        result.sort(order.thenComparing(name).thenComparing(entry->entry.id));
        return result;
    }

    static List<JSONObject> filterAndSort(List<JSONObject> assets,String filename,String field,boolean ascending){
        String search=filename.trim().toLowerCase(Locale.ROOT);
        List<JSONObject> result=new ArrayList<>();
        Map<JSONObject,String> names=new IdentityHashMap<>();
        for(JSONObject asset:assets){
            String name=asset.optString("name");
            if(name.toLowerCase(Locale.ROOT).contains(search)){
                result.add(asset);
                names.put(asset,NaturalNames.key(name));
            }
        }
        Comparator<JSONObject> name=Comparator.comparing(names::get);
        Comparator<JSONObject> order;
        switch(field){
            case "added":order=Comparator.comparingLong(asset->asset.optLong("added"));break;
            case "name":order=Comparator.<JSONObject,String>comparing(asset->MediaSections.prefix(asset.optString("name"),1)).thenComparing(name);break;
            case "size":order=Comparator.comparingLong(asset->asset.optJSONObject("primary").optLong("length"));break;
            default:order=Comparator.comparingLong(asset->asset.optLong("modified"));break;
        }
        if(!ascending)order=order.reversed();
        if("modified".equals(field)||"added".equals(field))
            order=Comparator.<JSONObject,Boolean>comparing(asset->asset.optLong(field)<=0).thenComparing(order);
        result.sort(order.thenComparing(name).thenComparing(asset->asset.optString("id")));
        return result;
    }

    private <T> void work(TaskUi.Load<T> job, Consumer<T> done) {
        work(progress -> job.run(), done);
    }

    private <T> void work(ProgressJob<T> job, Consumer<T> done) {
        if (busy) return;
        busy = true;
        progressText = "";
        render();
        WORK.execute(() -> {
            T result = null;
            Exception failure = null;
            Consumer<String> reporter = text -> runOnUiThread(() -> {
                if (!busy || isDestroyed() || isFinishing()) return;
                progressText = text == null ? "" : text;
                if (progressNote != null) progressNote.setText(progressText.isEmpty() ? "正在处理并验证数据…" : progressText);
            });
            try { result = job.run(reporter); } catch (Exception error) { failure = error; }
            T value = result;
            Exception error = failure;
            runOnUiThread(() -> {
                busy = false;
                progressText = "";
                if (isDestroyed() || isFinishing() || lockAfterWork) {
                    lockAfterWork = false;
                    if (value instanceof AutoCloseable) WORK.execute(() -> {
                        try { ((AutoCloseable)value).close(); } catch (Exception ignored) {}
                    });
                    lock();
                    return;
                }
                render();
                if (error != null) message("操作未完成", SidecarManager.message(error));
                else done.accept(value);
            });
        });
    }

    private static String state(String value) {
        switch (value) {
            case "LINKED": return "含 XMP";
            case "ABSENT": return "无 XMP";
            case "ORPHAN": return "孤立 XMP";
            case "UNLINKED": return "未关联 XMP";
            default: return "XMP 未检查";
        }
    }

    private LinearLayout form() {
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 8));
        return body;
    }
    private EditText field(LinearLayout body, String hint, boolean password) {
        EditText field = new EditText(this); field.setHint(hint);
        field.setInputType(InputType.TYPE_CLASS_TEXT | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        body.addView(field);
        return field;
    }
    private ScrollView scroller(View content) { ScrollView scroll = new ScrollView(this); scroll.addView(content); return scroll; }
    private void message(String heading, String text) {
        if (!isFinishing() && !isDestroyed()) show(new AlertDialog.Builder(this).setTitle(heading).setMessage(text).setPositiveButton("关闭", null));
    }
    private AlertDialog show(AlertDialog.Builder builder) {
        AlertDialog shown = builder.create();
        shown.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        shown.show(); DisplayOptions.plain(shown); dialog = shown;
        return shown;
    }
}
