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

/** Inspection is read-only. A single explicit decision is always revalidated separately. */
public final class IntegrityActivity extends BaseGalleryActivity {
    private IntegritySession session;
    private SearchStyle ui;
    private LinearLayout header;
    private SearchWrap actions, pager;
    private ProgressBar progress;
    private TextView status, progressNote, message;
    private ListView list;
    private final Issues rows = new Issues();
    private int returnRow = -1, returnTop;
    private long returnAnchor;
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
        long reportGeneration=-1;
        final java.util.LinkedHashMap<Long,Issue> picks=new java.util.LinkedHashMap<>();
        IntegrityReviewQueue review;
        void noFilters() { code = folder = ""; page = 0; picks.clear(); }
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
            draft.scope = selectionAfterExit(existing.scope());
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
            if (!(parent.getItemAtPosition(position) instanceof Issue issue)) return;
            if (draft.picks.isEmpty()) {
                var queue = new java.util.ArrayList<Issue>(rows.items.size());
                for (Issue item : rows.items) queue.add(IntegrityReviewQueue.target(item));
                review(queue, position - list.getHeaderViewsCount(), false);
            } else toggle(issue);
        });
        list.setOnItemLongClickListener((parent, row, position, id) -> {
            if (!(parent.getItemAtPosition(position) instanceof Issue issue)) return false;
            toggle(issue);
            return true;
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
        returnRow = -1;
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
        draft.scope = selectionAfterExit(draft.scope);
        // Drop typed paths before leaving the foreground. A review can only resume by
        // its original, anonymous targets and within the very same report generation.
        if (draft.review==null && draft.picks.isEmpty()) draft.noFilters();
        else if (!draft.folder.isEmpty()) {
            draft.folder="";
            draft.page=0;
            if (draft.review!=null) {
                draft.review.firstRow=0;
                draft.review.anchor=0;
            }
        }
        namedReport = null;
    }

    // A previous result can report directory-wide discovery, but cannot approve a new one.
    private static Scope selectionAfterExit(Scope scope) {
        Scope s = anonymous(scope);
        return new Scope(s.kind(), s.key(), s.recursive(), s.ids(), s.label(), s.deep(), false, s.album());
    }

    private static Scope anonymous(Scope scope) {
        String label = switch (scope.kind()) {
            case ALL -> "全部图库";
            case PICKS -> "已选 " + Ui.integer(scope.ids().length) + " 张";
            case FOLDER -> "所选文件夹";
            case ALBUM -> "所选相册";
        };
        return new Scope(scope.kind(), scope.key(), scope.recursive(), scope.ids(), label,
                scope.deep(), scope.orphans(), scope.album());
    }

    @Override protected void onFilesChanged(long source) {
        if (source!=IntegritySession.CHANGE_SOURCE) onFilesChanged();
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
        long report=session.reportGeneration();
        if (draft.reportGeneration!=report) {
            draft.reportGeneration=report;
            draft.review=null;
            draft.picks.clear();
            returnRow=-1;
        }
        if (draft.review!=null) {
            returnRow=draft.review.firstRow;
            returnTop=draft.review.top;
            returnAnchor=draft.review.anchor;
        }
        render(session.progress());
        if (draft.review!=null && !loadingPage) {
            draft.review.refreshList=true;
            showReview(draft.review,null);
        }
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
                String next = mode(draft.scope, draft.standard).title + " · " + scopeName(draft.scope);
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
            actionsFor(p);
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
                var recursive = option("包含子目录", s.recursive());
                recursive.setOnCheckedChangeListener((v, include) -> {
                    // Unpaired discovery requires an explicit choice on a single directory.
                    draft.scope = new Scope(s.kind(), s.key(), include, s.ids(), s.label(), s.deep(), false);
                    refresh();
                });
            }
        }
        heading("检查方式");
        var modes = new SearchWrap(this);
        header.addView(modes);
        CheckMode current = mode(draft.scope, draft.standard);
        for (CheckMode check : CheckMode.values()) {
            var button = ui.action(modes, check.title + "检查", () -> {
                if (check == current) return;
                draft.standard = check != CheckMode.QUICK;
                draft.scope = new Scope(s.kind(), s.key(), s.recursive(), s.ids(), s.label(),
                        check == CheckMode.DEEP, draft.standard && s.orphans(), s.album());
                refresh();
            });
            ActionStyle.choice(button, current == check);
        }
        notice(current.hint, ui.muted);
        if (draft.standard && s.kind() == Kind.FOLDER) {
            if (s.recursive() || s.key().endsWith("|")) {
                notice("未配对 XMP 检查仅限单个非根目录，不含子目录。", ui.muted);
                return;
            }
            var orphans = option("检查目录内未配对 XMP", s.orphans());
            orphans.setOnCheckedChangeListener((v, include) -> {
                draft.scope = new Scope(s.kind(), s.key(), s.recursive(), s.ids(), s.label(), s.deep(), include);
                refresh();
            });
            if (s.orphans()) notice("仅核对有入库图片且可完整读取的当前目录。疑似未配对的文件只能查看。", ui.muted);
        }
    }

    private CheckBox option(String title, boolean checked) {
        var box = new CheckBox(this);
        box.setText(title);
        ActionStyle.toggle(box);
        ActionStyle.compactSize(box, 0, 36);
        box.setChecked(checked);
        header.addView(box);
        return box;
    }

    private enum CheckMode {
        QUICK("快速", "只核对图库记录，不读文件"),
        STANDARD("标准", "核对目录，仅按需读取 XMP"),
        DEEP("深度", "逐份读取并核对 XMP，耗时较长");
        final String title, hint;
        CheckMode(String title, String hint) { this.title=title; this.hint=hint; }
    }

    private static CheckMode mode(Scope scope, boolean standard) {
        return !standard ? CheckMode.QUICK : scope.deep() ? CheckMode.DEEP : CheckMode.STANDARD;
    }

    private void choose(Scope scope) {
        if (!ready()) return;
        draft.scope = new Scope(scope.kind(), scope.key(), scope.recursive(), scope.ids(), scope.label(),
                draft.scope.deep(), false, scope.album());
        refresh();
    }

    private void tips() {
        heading("检查内容");
        tip("collection", "图库关系", "标签、相册、堆叠及元数据任务");
        if (draft.standard) {
            tip("folder", "文件配对", "原图、共享 XMP 和重复命名");
            tip("file", "标注变化", draft.scope.deep() ? "逐份核对标签、评分和收藏" : "核对有疑点的标签、评分和收藏");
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
        return s.label() + (s.recursive() ? "（含子目录）" : "（直属）") + (s.orphans() ? " · 含未配对 XMP" : "");
    }

    private String scopeOf(Progress p) {
        Scope s = namedReport == p.scope() ? p.scope() : anonymous(p.scope());
        return mode(p.scope(), p.standard()).title + "检查 · " + scopeName(s);
    }

    // An explicit opaque face keeps the primary action legible on bright surfaces.
    android.widget.Button primary(SearchWrap bar, String title, Runnable action) {
        var b = ui.footerAction(bar, title, true, action);
        stylePrimary(ui,b);
        return b;
    }

    static void stylePrimary(SearchStyle ui,android.widget.Button b) {
        b.setBackgroundTintList(null);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(Ui.alpha(ui.onFill, 54)), ui.shape(ui.fill, 4, 0), null));
        b.setTextColor(new android.content.res.ColorStateList(
                new int[][]{{-android.R.attr.state_enabled},{}}, new int[]{Ui.alpha(ui.onFill, 130),ui.onFill}));
        b.setPadding(ui.dp(10), 0, ui.dp(10), 0);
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
            primary(actions, "继续", session::resume);
        } else if (p.phase() != Phase.STOPPING) {
            ui.footerAction(actions, "停止", false, session::stop);
            primary(actions, "暂停", session::pause).setEnabled(p.phase() != Phase.PAUSING);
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
        Extras extra=p.extras();
        if (p.phase()==Phase.DONE && p.total()<0) title+=" · 仅核对关系";
        if (p.phase()==Phase.DONE && (p.blocked()>0 || extra.incomplete()))
            title+=" · 部分未核实";
        heading((p.recheck() ? "仅上次异常 · " : "上一轮 · ") + title);
        notice(scopeOf(p) + (p.time() > 0 ? "\n" + Ui.date(p.time()) : ""), ui.muted);
        if (!TextUtils.isEmpty(p.message())) notice(p.message(), ui.ink);
        if (p.total() >= 0) {
            notice("已检查 " + Ui.integer(p.processed()) + " / " + Ui.integer(p.total()) + " 张"
                    + (p.standard() ? (ui.large || ui.narrow ? "\n" : " · ")
                    + "检查时发现 " + Ui.integer(p.files()) + " 份 XMP" : ""), ui.ink);
            var grid = TagUi.column(this);
            grid.setBackground(ui.shape(ui.tone, 5, 0));
            grid.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(6));
            metric(grid, "需要核对", p.review(), SettingsUi.dangerColor(this));
            metric(grid, "暂无法检查", p.blocked(), SettingsUi.skippedColor(this));
            metric(grid, "待保存", p.pending(), ui.ink);
            metric(grid, "待确认", p.unknown(), ui.ink);
            metric(grid, "尚未检查", Math.max(0, p.total() - p.processed()), ui.ink);
            if (p.standard()) {
                metric(grid, "逐项核实", p.verified(), SettingsUi.doneColor(this));
                metric(grid, "仅状态未变", p.unchanged(), ui.ink);
            }
            metric(grid, p.standard() ? "无需侧车" : "记录无异常", p.normal(), ui.ink);
            if (grid.getChildCount()>0) header.addView(grid);
            if (p.unchanged() > 0) notice("仅状态未变的 XMP 大小和时间相同，未逐项核实。", ui.muted);
        }
        if (extra.relations()>0 || extra.orphans()>0) {
            String relations=extra.relations()>0 ? "图库关系异常 " + Ui.integer(extra.relations()) + " 项" : "";
            String orphans=extra.orphans()>0 ? "疑似未配对 XMP " + Ui.integer(extra.orphans()) + " 份" : "";
            String separator=ui.large || ui.narrow ? "\n" : " · ";
            notice(relations + (!relations.isEmpty() && !orphans.isEmpty() ? separator : "") + orphans,ui.ink);
        }
        if (extra.limited()>0) notice("其中 " + Ui.integer(extra.limited()) + " 份正文未核实，详见清单。",
                SettingsUi.skippedColor(this));
        if (!extra.directoryNote().isEmpty()) notice(extra.directoryNote()+"。请核对目录范围和访问权限后重试。",
                SettingsUi.skippedColor(this));
        if (p.issues() <= 0) {
            if (p.phase()==Phase.DONE && (!draft.folder.isEmpty() || !draft.code.isEmpty()))
                notice("当前筛选下没有剩余问题", ui.muted);
            return;
        }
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
        notice("点按核对本页，长按可跨页选择图片", ui.muted);
        message = notice("", ui.muted);
        if (draft.review==null || !draft.review.submitting && !draft.review.finished()) loadPage(false);
    }

    private void metric(LinearLayout grid, String label, int count, int color) {
        if (count==0) return;
        int n = grid.getChildCount();
        LinearLayout pair = n == 0 ? null : (LinearLayout) grid.getChildAt(n - 1);
        if (pair == null || pair.getChildCount() >= 2 || ui.large || ui.narrow) {
            pair = ui.row();
            grid.addView(pair);
        }
        var line = ui.row();
        line.setPadding(0, ui.dp(4), 0, ui.dp(4));
        line.addView(ui.text(label, 13, ui.muted, false), Ui.lp(0, -2, 1));
        line.addView(ui.text(Ui.integer(count), 14, color, true));
        var lp = Ui.lp(0, -2, 1);
        if (pair.getChildCount() > 0) lp.setMarginStart(ui.dp(18));
        pair.addView(line, lp);
    }

    private void loadPage(boolean jump) {
        int ticket = ++generation;
        loadingPage = true;
        if (!draft.picks.isEmpty()) actionsFor(session.progress());
        rows.replace(List.of());
        pager.removeAllViews();
        message.setVisibility(View.VISIBLE);
        message.setText("正在读取清单…");
        session.page(draft.code, draft.folder, draft.page, returnRow>=0 ? returnAnchor : 0, page -> {
            if (ticket != generation || !ready()) return;
            bindPage(page, jump);
            if (!page.failed() && draft.review!=null && dialog==null) showReview(draft.review,null);
        });
    }

    void bindPage(Page page, boolean jump) {
        loadingPage = false;
        if (!draft.picks.isEmpty()) actionsFor(session.progress());
        pager.removeAllViews();
        rows.replace(page.items());
        if (page.failed()) {
            message.setText("清单暂不可用，请重新读取。");
            message.setVisibility(View.VISIBLE);
            ui.footerAction(pager,"重新读取",false,()->loadPage(jump));
            return;
        }
        draft.page=page.index();
        message.setText(!draft.code.isEmpty() || !draft.folder.isEmpty()
                ? "当前筛选下没有剩余问题" : "没有可显示的记录，请复查。");
        message.setVisibility(page.items().isEmpty() ? View.VISIBLE : View.GONE);
        if (draft.page > 0)
            ui.footerAction(pager, "上一页", false, () -> { draft.page--; loadPage(true); });
        if (draft.page > 0 || page.more())
            pager.addView(ui.text("第 " + (draft.page + 1) + " 页", 13, ui.muted, false));
        if (page.more())
            ui.footerAction(pager, "下一页", false, () -> { draft.page++; loadPage(true); });
        if (returnRow >= 0) {
            // Resolving a selection before the visible row can shift an entire page.
            if (returnAnchor!=0) {
                for (int i=0;i<page.items().size();i++)
                    if (page.items().get(i).id()==returnAnchor) {
                        returnRow=list.getHeaderViewsCount()+i;
                        break;
                    }
            }
            list.setSelectionFromTop(Math.min(returnRow, page.items().size()), returnTop);
            returnAnchor=0;
            returnRow = -1;
        } else if (jump) list.setSelection(page.items().isEmpty() ? 0 : 1);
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
        String[] selected = {draft.code};
        var options = new java.util.LinkedHashMap<String, TextView>();
        radioFilters(body, options, selected, "检查结果", new String[][]{
                {"", "全部"}, {"REVIEW","需要核对"}, {"BLOCKED","暂无法检查"},
                {"PENDING","待保存"}, {"UNKNOWN","待确认"}, {"RELATION","图库关系"}
        });
        radioFilters(body, options, selected, "状态与访问", new String[][]{
                {"CONFLICT","已有冲突"}, {"FAILED","保存失败"}, {"OFFLINE","存储离线"},
                {"BUSY","任务占用"}, {"DENIED","权限不足"}
        });
        if (session.progress().standard()) {
            radioFilters(body, options, selected, "XMP 问题", new String[][]{
                    {"OPTIONAL","可选整理"}, {"MISSING","XMP 缺失"}, {"DUAL","双份 XMP"},
                    {"SHARED","共享 XMP"}, {"EMPTY","空文件"}, {"INVALID","无法解析"}, {"LEGACY","旧命名"},
                    {"PARTIAL","字段不全"}, {"DIFFERENT","标注不一致"}, {"CHANGED","摘要变化"}
            });
            if (session.progress().scope().orphans()) {
                radioFilters(body, options, selected, "目录核对", new String[][]{{"ORPHAN","疑似未配对"}});
            }
        }
        var scroll = new android.widget.ScrollView(this);
        scroll.addView(body);
        var filterDialog = new GalleryDialogBuilder(this).setTitle("筛选检查结果").setView(scroll)
                .setNegativeButton("取消", null).setPositiveButton("应用", (d, w) -> {
                    if (!ready()) return;
                    draft.picks.clear();
                    draft.code = selected[0];
                    draft.folder = input.getText().toString().trim();
                    draft.page = 0;
                    refresh();
                }).show();
        stylePrimary(ui,filterDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE));
        dialog=filterDialog;
    }

    private void radioFilters(LinearLayout body, java.util.Map<String, TextView> options,
                              String[] selected, String title, String[][] filters) {
        var caption = ui.text(title, 13, ui.muted, false);
        caption.setPadding(0, ui.dp(10), 0, ui.dp(6));
        caption.setAccessibilityHeading(true);
        body.addView(caption);
        var group = new SearchWrap(this);
        body.addView(group);
        for (var option : filters) {
            String code = option[0];
            var b = ui.action(group, option[1], () -> {
                selected[0] = code;
                options.forEach((key, button) -> ActionStyle.choice(button, key.equals(code)));
            });
            ActionStyle.choice(b, code.equals(selected[0]));
            options.put(code, b);
        }
    }

    private void actionsFor(Progress p) {
        actions.removeAllViews();
        if (!draft.picks.isEmpty()) {
            ui.footerAction(actions, "取消选择", false, () -> {
                draft.picks.clear();
                rows.notifyDataSetChanged();
                actionsFor(p);
            });
            primary(actions, "核对已选 " + Ui.integer(draft.picks.size()),
                    () -> review(new java.util.ArrayList<>(draft.picks.values()), 0, true)).setEnabled(!loadingPage);
            return;
        }
        if (p.issues() > 0) {
            ui.footerAction(actions, "复查异常", false, () -> {
                draft.expand = false;
                draft.noFilters();
                session.recheck();
            });
        }
        primary(actions, "开始检查", () -> {
            draft.expand = false;
            draft.noFilters();
            namedReport = draft.scope;
            session.start(draft.scope, draft.standard);
        });
    }

    private void toggle(Issue item) {
        if (item.id() <= 0 || item.state() == State.BLOCKED && !draft.picks.containsKey(item.id())) {
            Ui.toast(this, "请单独查看此项");
            return;
        }
        if (draft.picks.remove(item.id()) == null)
            draft.picks.put(item.id(), IntegrityReviewQueue.target(item));
        rows.notifyDataSetChanged();
        actionsFor(session.progress());
    }

    private void review(List<Issue> queue, int at, boolean explicit) {
        if (at < 0 || at >= queue.size() || draft.review!=null || session.resolving()) return;
        int ticket = ++generation;
        var original = queue.get(at);
        session.detail(original, item -> {
            if (ticket != generation || !ready() || dialog != null && dialog.isShowing()) return;
            showReview(new IntegrityReviewQueue(queue, at, explicit),
                    item == null ? IntegrityReviewUi.unavailable(original) : item);
        });
    }

    void showDetail(Issue item) {
        showReview(new IntegrityReviewQueue(List.of(IntegrityReviewQueue.target(item)),0,false),item);
    }

    private void showReview(IntegrityReviewQueue queue, Issue first) {
        if (queue!=draft.review) {
            queue.firstRow=list.getFirstVisiblePosition();
            if (queue.firstRow>0 && queue.firstRow<list.getCount()
                    && list.getItemAtPosition(queue.firstRow) instanceof Issue item) queue.anchor=item.id();
            queue.top=list.getChildCount()>0 ? list.getChildAt(0).getTop() : 0;
            draft.review=queue;
        }
        int ticket=++generation;
        dialog=new IntegrityReviewUi(this,session,ui,queue,
                () -> generation==ticket && ready()).open(first);
    }

    void closeReview(IntegrityReviewQueue queue) {
        if (queue!=draft.review || !ready()) return;
        dialog=null;
        draft.review=null;
        if (!draft.picks.isEmpty()) {
            for (int i=0;i<queue.items.size();i++)
                if (queue.solved(i)) draft.picks.remove(queue.items.get(i).id());
        }
        if (!queue.refreshList) return;
        returnRow=queue.firstRow;
        returnTop=queue.top;
        returnAnchor=queue.anchor;
        refresh();
    }

    private void help() {
        dialog = new GalleryDialogBuilder(this).setTitle("元数据完整性检查")
                .setMessage("快速检查核对图库记录。标准检查核对目录及有疑点的 XMP。深度检查会读取每份可核实的 XMP。"
                        + "\n\n隐藏、排除、回收站及保险箱内容不参与检查。仅在单个已授权的非根目录可选查找未配对 XMP，不含子目录。"
                        + "\n\n打开详情只查看。复查此项会更新当前图片的状态，已解决时移出清单，不会写入或自动跳转。复查异常只核对上轮尚未解决的项目，标准和深度检查会重新读取可核实的异常 XMP。"
                        + "\n\n长按可跨页选择图片。确认处理并核实一致后进入下一项，跳过保留问题。关闭后未解决的选项仍会保留。"
                        + "\n\n检查只读。只有点「处理此项」并确认才会更改当前图片的标注。共享、双份或归属不明的 XMP 只供核对。检查无法替代备份。")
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
                    if (i == 1) {
                        label.setSingleLine(false);
                        label.setMaxLines(3);
                        label.setEllipsize(TextUtils.TruncateAt.END);
                    }
                    label.setPadding(ui.dp(4), ui.dp(i == 0 ? 0 : 2), 0, 0);
                    group.addView(label);
                }
                row.addView(ui.glyph("next", ui.muted, 15, 26));
                row.addView(ui.glyph("check", ui.accent, 18, 26));
            }
            boolean checked = draft.picks.containsKey(item.id());
            row.getChildAt(2).setVisibility(checked ? View.GONE : View.VISIBLE);
            row.getChildAt(3).setVisibility(checked ? View.VISIBLE : View.GONE);
            row.setActivated(checked);
            row.setBackgroundColor(checked ? ui.tint : Color.TRANSPARENT);
            var group = (LinearLayout) row.getChildAt(1);
            boolean blocked = item.state() == State.BLOCKED;
            boolean relation=IntegrityRelationReview.isRelation(item.id());
            ((TextView)group.getChildAt(0)).setText(blocked && (item.flags()&Flag.ORPHAN)==0 ?
                    "暂无法检查" : item.title());
            var code = (TextView) group.getChildAt(1);
            code.setText(relation && !item.detail().isEmpty() ? item.detail() : IntegrityReviewUi.reasons(item));
            code.setTextColor(switch (item.state()) {
                case BLOCKED -> SettingsUi.skippedColor(IntegrityActivity.this);
                case REVIEW -> SettingsUi.dangerColor(IntegrityActivity.this);
                default -> ui.accent;
            });
            var path = (TextView) group.getChildAt(2);
            path.setVisibility(blocked || relation || TextUtils.isEmpty(item.folder()) ? View.GONE : View.VISIBLE);
            path.setText(blocked || relation ? "" : item.folder());
            return row;
        }
    }
}
