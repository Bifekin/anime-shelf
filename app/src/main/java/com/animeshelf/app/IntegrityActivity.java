package com.animeshelf.app;

import android.app.Dialog;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.security.AppLockManager;

import java.util.List;

/** Manual inspection only. Never open an importer, writer or the library-wide conflict queue. */
public final class IntegrityActivity extends BaseGalleryActivity {
    private IntegritySession session;
    private SearchStyle ui;
    private LinearLayout header;
    private SearchWrap actions, pager;
    private ProgressBar progress;
    private TextView status, progressNote, message;
    private ListView list;
    private final Issues rows = new Issues();
    private final Runnable changed = this::onSessionChanged;
    private Dialog dialog;
    private boolean visible, loadingPage;
    private Scope namedReport;
    private int generation;
    private Phase showing;

    // Kept across window changes only. Never serialize picker names or large ID arrays.
    private static final class Draft {
        Scope scope = Scope.all();
        boolean standard = true, expand;
        String code = "", folder = "";
        int page;
        void noFilters() { code = folder = ""; page = 0; }
    }
    private Draft draft;

    @Override protected boolean themeArtRestricted() { return true; }
    @Override public Object onRetainNonConfigurationInstance() { return draft; }

    @Override protected void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        ui = new SearchStyle(this);
        session = IntegritySession.get(this);
        boolean retained = getLastNonConfigurationInstance() instanceof Draft;
        draft = retained ? (Draft) getLastNonConfigurationInstance() : new Draft();
        Progress existing = session.progress();
        // Reopening a finished or paused report must not expand an earlier selection.
        // Reuse only its scope keys. Labels can be stale after the window lost focus.
        if (!retained && existing.phase() != Phase.IDLE) {
            draft.scope = anonymous(existing.scope());
            draft.standard = existing.standard();
        }

        var root = TagUi.column(this);
        root.setFitsSystemWindows(true);
        var bar = SettingsUi.toolbar(this, "元数据完整性检查");
        ui.icon(bar, "help", "检查说明", Color.WHITE, this::help);
        root.addView(bar);

        var frame = new FrameLayout(this);
        var main = TagUi.column(this);
        int width = getResources().getConfiguration().screenWidthDp > 720 ? ui.dp(720) : -1;
        frame.addView(main, new FrameLayout.LayoutParams(width, -1, Gravity.CENTER_HORIZONTAL));
        root.addView(frame, Ui.lp(-1, 0, 1));
        list = new ListView(this);
        list.setDivider(null);
        list.setSaveEnabled(false);
        list.setItemsCanFocus(true);
        header = TagUi.column(this);
        header.setPadding(ui.side, 0, ui.side, ui.dp(6));
        list.addHeaderView(header, null, false);
        pager = new SearchWrap(this, Gravity.END);
        pager.setPadding(ui.side, ui.dp(4), ui.side, ui.dp(10));
        list.addFooterView(pager, null, false);
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, row, position, id) -> {
            if (parent.getItemAtPosition(position) instanceof Issue issue) detail(issue);
        });
        main.addView(list, Ui.lp(-1, 0, 1));
        SettingsUi.divider(main);
        actions = ui.footer();
        actions.setPadding(ui.side, ui.dp(10), ui.side, ui.dp(10));
        main.addView(actions, Ui.lp(-1, -2));
        setContentView(root);
        SettingsUi.chrome(this, root);
    }

    @Override protected void onResume() {
        super.onResume();
        if (themeRestarting()) return;
        visible = true;
        session.observe(changed, true);
        session.visible();
        refresh();
    }

    @Override protected void onPause() {
        visible = false;
        session.observe(changed, false);
        session.detachQueries();
        clear();
        super.onPause();
    }

    @Override protected void onStop() {
        if (!isChangingConfigurations()) redactScope();
        super.onStop();
    }

    private void redactScope() {
        draft.scope = anonymous(draft.scope);
        draft.noFilters();
        namedReport = null;
    }

    private static Scope anonymous(Scope scope) {
        String label = switch (scope.kind()) {
            case ALL -> "全部图库";
            case PICKS -> "已选 " + Ui.integer(scope.ids().length) + " 张";
            case FOLDER -> "所选文件夹";
            case ALBUM -> "所选相册";
        };
        return new Scope(scope.kind(), scope.key(), scope.recursive(), scope.ids(), label);
    }

    @Override protected void onFilesChanged() {
        redactScope();
        clear();
        session.refresh();
    }

    @Override void onThemePrivacyChanged() {
        super.onThemePrivacyChanged();
        if (!visible) return;
        clear();
        draft = new Draft();
        session.invalidate();
    }

    private boolean ready() {
        return visible && !isFinishing() && !isDestroyed() && !AppLockManager.needsUnlock(this);
    }

    private void clear() {
        ++generation;
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        loadingPage = false;
        rows.replace(List.of());
        header.removeAllViews();
        actions.removeAllViews();
        pager.removeAllViews();
        showing = null;
        list.setVisibility(View.INVISIBLE);
    }

    private void onSessionChanged() {
        Progress next = session.progress();
        if (next.phase() == Phase.IDLE && !TextUtils.isEmpty(next.message())) draft = new Draft();
        refresh();
    }

    private void refresh() {
        if (!ready()) { clear(); return; }
        render(session.progress());
    }

    void render(Progress p) {
        if (p.active() && showing == p.phase()) {
            updateRun(p);
            return;
        }
        clear();
        list.setVisibility(View.VISIBLE);
        showing = p.phase();
        if (p.active()) {
            running(p);
        } else {
            if (p.phase() == Phase.IDLE || p.phase() == Phase.FAILED || draft.expand) settings();
            else {
                var line = ui.row();
                line.setPadding(0, ui.dp(8), 0, 0);
                String next = (draft.standard ? "标准" : "快速") + " · " + scopeName(draft.scope);
                var name = ui.text("下次检查" + (ui.narrow || ui.large ? "\n" : " · ") + next, 14, ui.ink, false);
                name.setMaxLines(3);
                name.setEllipsize(TextUtils.TruncateAt.END);
                line.addView(name, Ui.lp(0, -2, 1));
                ui.action(line, "更改设置", () -> { draft.expand = true; refresh(); });
                header.addView(line);
                ui.line(header, 0);
            }
            if (p.phase() != Phase.IDLE) result(p);
            else {
                if (!TextUtils.isEmpty(p.message())) notice(p.message(), SettingsUi.skippedColor(this));
                tips();
            }
            if (p.issues() > 0) {
                ui.footerAction(actions, "复查异常", false, () -> {
                    draft.expand = false;
                    draft.noFilters();
                    session.recheck();
                });
            }
            ui.footerAction(actions, "开始检查", true, () -> {
                draft.expand = false;
                draft.noFilters();
                namedReport = draft.scope;
                session.start(draft.scope, draft.standard);
            });
        }
        list.setSelection(0);
    }

    private void heading(String title) {
        var label = SettingsUi.section(this, title);
        label.setPadding(0, ui.dp(16), 0, ui.dp(8));
        header.addView(label);
    }

    private TextView notice(String hint, int color) {
        TextView t = ui.text(hint, 13, color, false);
        t.setPadding(0, ui.dp(6), 0, ui.dp(4));
        t.setLineSpacing(ui.dp(2), 1);
        header.addView(t);
        return t;
    }

    private void settings() {
        heading("检查范围");
        var scopes = new SearchWrap(this);
        header.addView(scopes);
        for (Kind kind : Kind.values()) {
            String label = switch (kind) {
                case ALL -> "全部图库";
                case FOLDER -> "文件夹";
                case ALBUM -> "相册";
                case PICKS -> "选择图片";
            };
            var button = ui.action(scopes, label, () -> {
                if (kind == Kind.ALL) choose(Scope.all());
                else {
                    int ticket = ++generation;
                    // Picker and issue paging share one read. Reissue a superseded page on cancel.
                    dialog = IntegrityPicker.show(this, session, kind, draft.scope, this::choose, () -> {
                        if (ticket == generation && loadingPage && ready()) loadPage(false);
                    });
                }
            });
            ActionStyle.choice(button, kind == draft.scope.kind());
        }
        Scope s = draft.scope;
        if (s.kind() == Kind.ALL) notice("仅可见媒体，堆叠按成员计数", ui.muted);
        else {
            var name = notice(s.label(), ui.ink);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            if (s.kind() == Kind.FOLDER) {
                var recursive = new CheckBox(this);
                recursive.setText("包含子目录");
                ActionStyle.toggle(recursive);
                ActionStyle.compactSize(recursive, 0, 36);
                recursive.setChecked(s.recursive());
                recursive.setOnCheckedChangeListener((v, include) ->
                        draft.scope = new Scope(s.kind(), s.key(), include, s.ids(), s.label()));
                header.addView(recursive);
            }
        }
        heading("检查方式");
        var modes = new SearchWrap(this);
        header.addView(modes);
        for (boolean standard : new boolean[]{false, true}) {
            var button = ui.action(modes, standard ? "标准检查" : "快速检查", () -> {
                if (draft.standard == standard) return;
                draft.standard = standard;
                refresh();
            });
            ActionStyle.choice(button, draft.standard == standard);
        }
        notice(draft.standard ? "核对目录，仅按需读取 XMP"
                : "只核对图库记录，不读文件", ui.muted);
    }

    private void choose(Scope scope) {
        if (!ready()) return;
        draft.scope = scope;
        refresh();
    }

    private void tips() {
        heading("检查内容");
        tip("collection", "图库关系", "标签、相册、堆叠及元数据任务");
        if (draft.standard) {
            tip("folder", "文件配对", "原图、共享 XMP 和重复命名");
            tip("file", "标注变化", "核对有疑点的标签、评分和收藏");
        }
        notice("检查只读，不会修改图片、XMP 或图库标注。", ui.muted);
    }

    private void tip(String icon, String title, String description) {
        var row = ui.row();
        row.setPadding(0, ui.dp(6), 0, ui.dp(6));
        row.addView(ui.glyph(icon, ui.accent, 20, 34));
        var labels = TagUi.column(this);
        labels.setPadding(ui.dp(4), 0, 0, 0);
        labels.addView(ui.text(title, 15, ui.ink, false));
        var note = ui.text(description, 13, ui.muted, false);
        note.setPadding(0, ui.dp(3), 0, 0);
        labels.addView(note);
        row.addView(labels, Ui.lp(0, -2, 1));
        header.addView(row);
    }

    private static String scopeName(Scope s) {
        if (s.kind() != Kind.FOLDER) return s.label();
        return s.label() + (s.recursive() ? "（含子目录）" : "（直属）");
    }

    private String scopeOf(Progress p) {
        Scope s = namedReport == p.scope() ? p.scope() : anonymous(p.scope());
        return (p.standard() ? "标准检查" : "快速检查") + " · " + scopeName(s);
    }

    private void running(Progress p) {
        heading(p.recheck() ? "复查异常" : "本轮检查");
        notice(scopeOf(p), ui.muted);
        status = ui.text("", 20, ui.ink, true);
        status.setPadding(0, ui.dp(16), 0, ui.dp(8));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(status);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(ui.accent));
        header.addView(progress, Ui.lp(-1, ui.dp(14)));
        progressNote = notice("", ui.ink);
        message = notice("", ui.muted);
        updateRun(p);
        if (p.phase() == Phase.PAUSED) {
            ui.footerAction(actions, "结束检查", false, session::stop);
            ui.footerAction(actions, "继续", true, session::resume);
        } else if (p.phase() != Phase.STOPPING) {
            ui.footerAction(actions, "停止", false, session::stop);
            ui.footerAction(actions, "暂停", true, session::pause).setEnabled(p.phase() != Phase.PAUSING);
        }
    }

    private void updateRun(Progress p) {
        String title = switch (p.phase()) {
            case PAUSED -> "已暂停";
            case PAUSING -> "正在暂停…";
            case STOPPING -> "正在停止…";
            case PREPARING -> "正在确定检查范围…";
            default -> "正在检查";
        };
        if (!title.contentEquals(status.getText())) status.setText(title);
        boolean unknown = p.total() < 0;
        progress.setIndeterminate(unknown && p.phase() != Phase.PAUSED);
        if (!unknown) {
            progress.setMax(Math.max(1, p.total()));
            progress.setProgress(p.processed());
        }
        String total=unknown ? "" : getString(R.string.integrity_progress_media,
                Ui.integer(p.processed()),Ui.integer(p.total()));
        String summary=p.standard() ? getString(R.string.integrity_progress_files,
                Ui.integer(p.files()),Ui.integer(p.issues()))
                : getString(R.string.integrity_progress_records,Ui.integer(p.issues()));
        progressNote.setText(TextUtils.concat(total,summary));
        message.setText(p.phase() == Phase.PREPARING ? "" : p.message());
    }

    private void result(Progress p) {
        String title = switch (p.phase()) {
            case FAILED -> "检查未完成";
            case STOPPED -> "检查已停止";
            default -> p.recheck() ? "复查完成" : "检查完成";
        };
        heading((p.recheck() ? "仅上次异常 · " : "上一轮 · ") + title);
        notice(scopeOf(p) + (p.time() > 0 ? "\n" + Ui.date(p.time()) : ""), ui.muted);
        if (!TextUtils.isEmpty(p.message())) notice(p.message(), ui.ink);
        if (p.total() >= 0) {
            notice("已检查 " + Ui.integer(p.processed()) + " / " + Ui.integer(p.total()) + " 张"
                    + (p.standard() ? (ui.large || ui.narrow ? "\n" : " · ")
                    + Ui.integer(p.files()) + " 份 XMP" : ""), ui.ink);
            var grid = TagUi.column(this);
            grid.setBackground(ui.shape(ui.tone, 5, 0));
            grid.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
            header.addView(grid);
            if (p.standard()) {
                metric(grid, "逐项核实", p.verified(), SettingsUi.doneColor(this));
                metric(grid, "仅状态未变", p.unchanged(), ui.ink);
            }
            metric(grid, "需要核对", p.review(), SettingsUi.dangerColor(this));
            metric(grid, "暂无法检查", p.blocked(), SettingsUi.skippedColor(this));
            metric(grid, "待保存", p.pending(), ui.ink);
            metric(grid, "无保存依据", p.unknown(), ui.ink);
            metric(grid, p.standard() ? "无需侧车" : "记录无异常", p.normal(), ui.ink);
            metric(grid, "尚未检查", Math.max(0, p.total() - p.processed()), ui.ink);
            if (p.unchanged() > 0) notice("仅状态未变的 XMP 大小和时间相同，未逐项核实。", ui.muted);
        }
        if (p.issues() <= 0) return;
        var row = ui.row();
        var heading = ui.text("问题清单 · " + Ui.integer(p.issues()), 15, ui.ink, true);
        heading.setAccessibilityHeading(true);
        row.addView(heading, Ui.lp(0, -2, 1));
        boolean filtered = !draft.folder.isEmpty() || !draft.code.isEmpty();
        if (filtered) ui.action(row, "重置", () -> { draft.noFilters(); refresh(); });
        var filter = ui.action(row, filtered ? "已筛选" : "筛选", this::filter);
        ui.tool(filter, "filter", filtered);
        row.setPadding(0, ui.dp(12), 0, ui.dp(4));
        header.addView(row);
        message = notice("", ui.muted);
        loadPage(false);
    }

    private void metric(LinearLayout grid, String label, int count, int color) {
        int n = grid.getChildCount();
        LinearLayout pair = n == 0 ? null : (LinearLayout) grid.getChildAt(n - 1);
        if (pair == null || pair.getChildCount() >= 2 || ui.large || ui.narrow) {
            pair = ui.row();
            grid.addView(pair);
        }
        var line = ui.row();
        line.setPadding(0, ui.dp(4), 0, ui.dp(4));
        line.addView(ui.text(label, 13, ui.muted, false), Ui.lp(0, -2, 1));
        line.addView(ui.text(Ui.integer(count), 14, count > 0 ? color : ui.muted, true));
        var lp = Ui.lp(0, -2, 1);
        if (pair.getChildCount() > 0) lp.setMarginStart(ui.dp(18));
        pair.addView(line, lp);
    }

    private void loadPage(boolean jump) {
        int ticket = ++generation;
        loadingPage = true;
        rows.replace(List.of());
        pager.removeAllViews();
        message.setVisibility(View.VISIBLE);
        message.setText("正在读取清单…");
        session.page(draft.code, draft.folder, draft.page, page -> {
            if (ticket != generation || !ready()) return;
            bindPage(page, jump);
        });
    }

    void bindPage(Page page, boolean jump) {
        loadingPage = false;
        rows.replace(page.items());
        message.setText("没有可显示的记录，请更改筛选或复查。");
        message.setVisibility(page.items().isEmpty() ? View.VISIBLE : View.GONE);
        if (draft.page > 0)
            ui.footerAction(pager, "上一页", false, () -> { draft.page--; loadPage(true); });
        if (draft.page > 0 || page.more())
            pager.addView(ui.text("第 " + (draft.page + 1) + " 页", 13, ui.muted, false));
        if (page.more())
            ui.footerAction(pager, "下一页", false, () -> { draft.page++; loadPage(true); });
        if (jump) list.setSelection(page.items().isEmpty() ? 0 : 1);
    }

    private void filter() {
        var body = TagUi.column(this);
        body.setPadding(ui.side, 0, ui.side, 0);
        var input = new EditText(this);
        ui.searchField(input);
        input.setHint("文件夹名称或部分路径");
        input.setText(draft.folder);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        body.addView(input);
        var options = new SearchWrap(this);
        options.setPadding(0, ui.dp(12), 0, 0);
        body.addView(options);
        String[] names = {"全部", "需要核对", "暂无法检查", "待保存", "无保存依据", "图库关系", "可选整理",
                "XMP 缺失", "双份 XMP", "共享 XMP", "无法解析"};
        String[] codes = {"", "REVIEW", "BLOCKED", "PENDING", "UNKNOWN", "RELATION", "OPTIONAL",
                "XMP 缺失", "双份 XMP", "共享 XMP", "无法解析"};
        String[] selected = {draft.code};
        int count = session.progress().standard() ? codes.length : 6;
        for (int i = 0; i < count; i++) {
            String code = codes[i];
            var b = ui.action(options, names[i], () -> {
                selected[0] = code;
                for (int n = 0; n < options.getChildCount(); n++)
                    ActionStyle.choice((TextView)options.getChildAt(n), codes[n].equals(code));
            });
            ActionStyle.choice(b, selected[0].equals(code));
        }
        var scroll = new android.widget.ScrollView(this);
        scroll.addView(body);
        dialog = new GalleryDialogBuilder(this).setTitle("筛选检查结果").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("应用", (d, w) -> {
                    if (!ready()) return;
                    draft.code = selected[0];
                    draft.folder = input.getText().toString().trim();
                    draft.page = 0;
                    refresh();
                }).show();
    }

    private void detail(Issue original) {
        int ticket = ++generation;
        session.detail(original, item -> {
            if (ticket != generation || !ready() || dialog != null && dialog.isShowing()) return;
            if (item == null) {
                Ui.toast(this, "记录已变化，请重新核对");
                loadPage(false);
                return;
            }
            showDetail(item);
        });
    }

    void showDetail(Issue item) {
        String path = TextUtils.isEmpty(item.folder()) ? "" : "\n" + item.folder();
        var builder = new GalleryDialogBuilder(this).setTitle(item.code())
                .setMessage(item.title() + path + "\n\n" + item.detail().replace(" · ", "\n"))
                .setNegativeButton("关闭", null);
        if (item.id() > 0) builder.setPositiveButton("复查此项", (d, w) -> detail(item));
        dialog = builder.show();
    }

    private void help() {
        dialog = new GalleryDialogBuilder(this).setTitle("元数据完整性检查")
                .setMessage("快速检查核对图库记录。标准检查还会查看目录和文件配对，仅读取有疑点的 XMP。"
                        + "\n\n隐藏、排除、回收站及保险箱内容不参与检查。共享文件只核对所选范围，不改动其他图片。"
                        + "\n\n待保存表示本地有编辑。文件暂不可读时，请确认存储和权限后再复查。"
                        + "\n\n复查异常只核对上次清单。检查结果无法替代备份。")
                .setPositiveButton("知道了", null).show();
    }

    private final class Issues extends BaseAdapter {
        private List<Issue> items = List.of();
        void replace(List<Issue> next) { items = next; notifyDataSetChanged(); }
        @Override public int getCount() { return items.size(); }
        @Override public Issue getItem(int index) { return items.get(index); }
        @Override public long getItemId(int index) { return index; }
        @Override public View getView(int index, View recycled, ViewGroup parent) {
            Issue item = getItem(index);
            var row = recycled instanceof LinearLayout v ? v : ui.row();
            if (row.getChildCount() == 0) {
                row.setPaddingRelative(ui.side, ui.dp(7), ui.side, ui.dp(7));
                row.addView(ui.glyph("file", ui.muted, 18, 30));
                var group = TagUi.column(IntegrityActivity.this);
                row.addView(group, Ui.lp(0, -2, 1));
                for (int i=0; i<3; i++) {
                    var label = ui.text("", i == 0 ? 15 : 13, i == 0 ? ui.ink : ui.muted, false);
                    label.setSingleLine(true);
                    label.setEllipsize(i == 2 ? TextUtils.TruncateAt.START : TextUtils.TruncateAt.MIDDLE);
                    label.setPadding(ui.dp(4), ui.dp(i == 0 ? 0 : 2), 0, 0);
                    group.addView(label);
                }
                row.addView(ui.glyph("next", ui.muted, 15, 26));
            }
            var group = (LinearLayout) row.getChildAt(1);
            ((TextView)group.getChildAt(0)).setText(item.title());
            var code = (TextView) group.getChildAt(1);
            code.setText(item.code());
            code.setTextColor(switch (item.state()) {
                case BLOCKED -> SettingsUi.skippedColor(IntegrityActivity.this);
                case REVIEW -> SettingsUi.dangerColor(IntegrityActivity.this);
                default -> ui.accent;
            });
            var path = (TextView) group.getChildAt(2);
            path.setVisibility(TextUtils.isEmpty(item.folder()) ? View.GONE : View.VISIBLE);
            path.setText(item.folder());
            return row;
        }
    }
}
