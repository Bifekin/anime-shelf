package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import com.animeshelf.app.Integrity.*;

import java.util.function.BooleanSupplier;

/** Review only the snapshot supplied by this page or the user's explicit selection.
 * The queue holds IDs and codes, never field values or write approvals. */
final class IntegrityReviewUi {
    static final String FROM_REVIEW = "integrityReview";
    private final IntegrityActivity owner;
    private final IntegritySession session;
    private final SearchStyle ui;
    private final IntegrityReviewQueue review;
    private final BooleanSupplier current;
    private final AlertDialog dialog;
    private final LinearLayout top, body;
    private final ScrollView scroll;
    private final SearchWrap controls;
    private int request;
    private Issue displayed;

    IntegrityReviewUi(IntegrityActivity owner, IntegritySession session, SearchStyle ui,
                      IntegrityReviewQueue review, BooleanSupplier current) {
        this.owner = owner;
        this.session = session;
        this.ui = ui;
        this.review=review;
        review.attach(this);
        this.current = current;

        var root = TagUi.column(owner);
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        root.setSaveFromParentEnabled(false);
        top = ui.row();
        top.setPadding(ui.dp(14), 0, 0, 0);
        root.addView(top);
        ui.line(root, 0);
        scroll = new ScrollView(owner);
        body = TagUi.column(owner);
        body.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(10));
        scroll.addView(body);
        root.addView(scroll, Ui.lp(-1, -2, 1));
        ui.line(root, 0);
        controls = new SearchWrap(owner, Gravity.END);
        controls.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        root.addView(controls, Ui.lp(-1, -2));
        dialog = new GalleryDialogBuilder(owner).setView(root).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d -> {
            request++;
            displayed = null;
            if (current.getAsBoolean()) {
                session.detachQueries();
                owner.closeReview(review);
            }
            reset();
        });
    }

    AlertDialog open(Issue first) {
        if (first!=null) render(first,false);
        else if (review.submitting) waiting();
        dialog.show();
        ui.centeredPanel(dialog);
        if (first==null && !review.submitting) afterSubmit();
        return dialog;
    }

    private void reset() {
        top.removeAllViews();
        body.removeAllViews();
        controls.removeAllViews();
        scroll.scrollTo(0, 0);
    }

    private boolean live() {
        return current.getAsBoolean() && dialog.isShowing() && !review.submitting;
    }

    private void load(int index) {
        if (!live() || index < 0 || index >= review.items.size() || review.solved(index)) return;
        if (index!=review.at) review.notice="";
        displayed = null;
        review.at = index;
        int ticket = ++request;
        reset();
        heading("重新核实中…", false);
        note("正在读取当前记录", ui.muted);
        Issue target = review.items.get(index);
        session.detail(target, item -> {
            if (ticket != request || !live()) return;
            if (item == null) item = unavailable(target);
            render(item, false);
        });
    }

    private void recheck(Issue item) {
        if (!live() || item==null || displayed!=item || review.solved(review.at)) return;
        displayed=null;
        review.notice="";
        int ticket=++request;
        reset();
        heading("正在复查此项…",false);
        session.recheckOne(item,checked->{
            if (ticket!=request || !live()) return;
            if (checked==null) {
                review.notice="未更新清单，请复查异常。";
                render(unavailable(review.items.get(review.at)),false);
                return;
            }
            if (!IntegrityScan.independent(checked.item())) {
                render(checked.item(),false);
                return;
            }
            review.rechecked(checked.clean());
            if (checked.clean()) solved();
            else render(checked.item(),false);
        });
    }

    // A read-only refresh never moves the user's cursor or counts as a write.
    private void solved() {
        displayed=null;
        reset();
        heading("复查完成",false);
        body.addView(ui.text("已解决 · 已从清单移除",16,SettingsUi.doneColor(owner),true));
        note("本次复查未写入任何标注。",ui.muted);
        int previous=review.seek(-1), next=review.seek(1);
        if (previous>=0) ui.action(controls,"上一项",()->load(previous));
        if (next<review.items.size()) ui.action(controls,"下一项",()->load(next));
        ui.footerAction(controls,"返回清单",true,dialog::dismiss);
    }

    static Issue unavailable(Issue item) {
        if (IntegrityRelationReview.isRelation(item.id()))
            return new Issue(item.id(),"关系已变化","图库关系","","请复查异常，确认当前对象。",State.BLOCKED,Flag.RELATION);
        if (item.state() == State.BLOCKED)
            return new Issue(item.id(),item.code(),"受限项目","",item.detail(),State.BLOCKED,item.flags());
        return new Issue(item.id(),"暂无法核实","受限项目","","检查存储和访问权限后重试。",State.BLOCKED);
    }

    private void heading(String caption, boolean reload) {
        var title = ui.text(caption, 15, ui.ink, true);
        title.setAccessibilityHeading(true);
        top.addView(title, Ui.lp(0,-2,1));
        if (reload) {
            Issue item=displayed;
            ui.action(top,"复查此项",()->recheck(item));
        }
        if (!review.submitting) ui.icon(top, "close", "关闭", ui.muted, dialog::dismiss);
    }

    private void note(String text, int color) {
        if (TextUtils.isEmpty(text)) return;
        var label = ui.text(text,13,color,false);
        label.setLineSpacing(ui.dp(2),1);
        label.setPadding(0,ui.dp(4),0,ui.dp(4));
        body.addView(label);
    }

    private void identify(Issue item) {
        if (item.state() == State.BLOCKED) {
            if ((item.flags() & Flag.ORPHAN)!=0) body.addView(ui.text(item.title(),16,ui.ink,true));
            body.addView(ui.text(item.code(),16,SettingsUi.skippedColor(owner),true));
            return;
        }
        var name = ui.text(item.title(),16,ui.ink,true);
        body.addView(name);
        if (!IntegrityRelationReview.isRelation(item.id())) note(item.folder(),ui.muted);
        note(reasons(item), item.state() == State.REVIEW ? SettingsUi.skippedColor(owner) : ui.accent);
    }

    private void links(Issue item) {
        if (item.state() == State.BLOCKED || item.id() == 0) return;
        var row = new SearchWrap(owner);
        if (IntegrityRelationReview.isRelation(item.id())) {
            if (!TextUtils.isEmpty(item.folder())) ui.action(row,item.folder(),()->{
                if (!live() || displayed!=item) return;
                int ticket=++request;
                displayed=null;
                reset();
                heading("核实访问权限…",false);
                session.destination(item,intent->{
                    if (ticket!=request || !live()) return;
                    dialog.dismiss();
                    if (intent==null) Ui.toast(owner,"对象或权限已变化，请复查异常");
                    else owner.startActivity(intent);
                });
            });
            if (row.getChildCount()!=0) body.addView(row);
            return;
        }
        if (item.id() > 0)
            ui.action(row, "查看图片", () -> locate(item, false));
        if (!TextUtils.isEmpty(item.folder()) && !FolderUtils.normalize(item.folder()).isEmpty())
            ui.action(row, "定位目录", () -> locate(item, true));
        if (row.getChildCount() != 0) body.addView(row);
    }

    private void locate(Issue item, boolean folder) {
        if (!live() || item != displayed || !folder && item.id() <= 0) return;
        int ticket = ++request;
        displayed = null;
        reset();
        heading("核实访问权限…", false);
        session.location(item, key -> {
            if (ticket != request || !live()) return;
            // Navigation consumes this comparison. Returning always requires a fresh read.
            dialog.dismiss();
            int split = key == null ? -1 : key.indexOf('|');
            String path = split < 1 ? "" : FolderUtils.normalize(key.substring(split + 1));
            if (split < 1 || !path.equals(FolderUtils.normalize(item.folder())) || folder && path.isEmpty()) {
                Ui.toast(owner, "权限或目录已变化，请重新核对");
                return;
            }
            if (folder) {
                owner.startActivity(new Intent(owner, GalleryActivity.class)
                        .putExtra(FROM_REVIEW, true)
                        .putExtra("mode", "folder").putExtra("folderPath", key.substring(0,split+1)+path)
                        .putExtra(GalleryActivity.NESTED_FOLDER, false)
                        .putExtra("title", FolderUtils.name(path)));
            } else {
                owner.startActivity(new Intent(owner, ViewerActivity.class)
                        .putExtra(FROM_REVIEW, true)
                        .putExtra("ids", new long[]{item.id()}).putExtra("selectedId", item.id())
                        .putExtra("readOnlyReview", true));
            }
        });
    }

    private void render(Issue item, boolean reveal) {
        request++;
        reset();
        displayed = item;
        String caption = review.items.size()==1 ? "单项核对" :
                (review.selected ? "已选 " : "本页 ") + (review.at + 1) + " / " + review.items.size();
        boolean independent=IntegrityScan.independent(item) && IntegrityScan.independent(review.items.get(review.at));
        heading(caption, independent);
        note(review.notice,SettingsUi.skippedColor(owner));
        identify(item);
        boolean relation=IntegrityRelationReview.isRelation(item.id());
        if (!relation) links(item);
        if (item.state()!=State.BLOCKED && !item.fields().isEmpty()) fields(item,reveal);
        note(item.detail(),ui.muted);
        if (relation) links(item);
        if (!independent && !item.detail().contains("复查异常") && !item.detail().contains("重新检查此文件夹"))
            note(item.id()<0 && !IntegrityRelationReview.isRelation(item.id()) ?
                    "请重新检查此文件夹以核实归属。" : "请用「复查异常」核实。",ui.muted);
        if (review.items.size()>1) {
            int previous=review.seek(-1), next=review.seek(1);
            ui.action(controls, "上一项", () -> load(previous)).setEnabled(previous>=0);
            ui.action(controls, "跳过", () -> {
                if (!live() || item!=displayed) return;
                review.skip();
                afterSubmit();
            });
            ui.action(controls, "下一项", () -> load(next)).setEnabled(next<review.items.size());
        }
        if (canProcess(item)) owner.primary(controls, "处理此项", () -> options(item));
        else if (review.items.size()==1) ui.footerAction(controls, "关闭", false, dialog::dismiss);
    }

    private void waiting() {
        displayed=null;
        dialog.setCancelable(false);
        reset();
        heading("正在处理…",false);
        note("正在核实当前图片与 XMP。",ui.muted);
    }

    // A background commit can finish after the previous window was detached.
    // Never reuse a comparison or a confirmation when a window becomes visible again.
    void afterSubmit() {
        if (!live()) return;
        dialog.setCancelable(true);
        if (!review.finished()) {
            if (review.solved(review.at)) solved();
            else load(review.at);
            return;
        }
        displayed=null;
        reset();
        heading("核对结束",false);
        var total=review.totals();
        var grid=TagUi.column(owner);
        grid.setPadding(ui.dp(10),ui.dp(6),ui.dp(10),ui.dp(6));
        grid.setBackground(ui.shape(ui.tone,4,0));
        body.addView(grid);
        counts(grid,"已解决 "+total.solved(),SettingsUi.doneColor(owner),"跳过 "+total.skipped(),ui.ink);
        counts(grid,"失败 "+total.failed(),total.failed()>0?SettingsUi.dangerColor(owner):ui.ink,
                "未处理 "+total.open(),ui.ink);
        if (total.solved()<review.items.size()) note("未解决的项目仍在问题清单中。",ui.muted);
        owner.primary(controls,"返回清单",dialog::dismiss);
    }

    private void counts(LinearLayout grid,String first,int ink,String second,int secondInk) {
        var line=ui.row();
        line.setPadding(0,ui.dp(5),0,ui.dp(5));
        line.addView(ui.text(first,14,ink,true),Ui.lp(0,-2,1));
        line.addView(ui.text(second,14,secondInk,true),Ui.lp(0,-2,1));
        grid.addView(line);
    }

    private void fields(Issue item, boolean reveal) {
        int equal = 0;
        String section = "";
        boolean first = true, onlyDifferent = false;
        for (var f : item.fields()) {
            if (f.same()) {
                equal++;
                if (!reveal) continue;
            }
            int split = f.label().lastIndexOf(" · ");
            String prefix = split < 0 ? "" : f.label().substring(0,split);
            if (first || !prefix.equals(section)) {
                first = false;
                section = prefix;
                note(section,ui.accent);
                line("字段", "图库", "磁盘 XMP", true, false);
            }
            String label = split < 0 ? f.label() : f.label().substring(split + 3);
            if ("标签差异".equals(label)) onlyDifferent = true;
            if ((ui.narrow || ui.large) && label.length() == 4)
                label = label.substring(0, 2) + "\n" + label.substring(2);
            line(label, f.local(), f.external(), false, !f.same());
        }
        if (onlyDifferent) note("标签差异仅列各自独有的标签。",ui.muted);
        if (equal > 0) {
            String text = reveal ? "收起相同字段" : "展开相同字段（" + equal + "）";
            ui.action(body,text,()->{
                if (live() && item == displayed) render(item,!reveal);
            }).setLayoutParams(Ui.lp(-2,-2));
        }
    }

    private void line(String field, String local, String external, boolean header, boolean differs) {
        var row = ui.row();
        row.setPadding(ui.dp(4),ui.dp(8),ui.dp(4),ui.dp(8));
        if (header) row.setBackground(ui.shape(ui.tone,3,0));
        cell(row,field,.7f,header,ui.muted);
        cell(row,local,1,header,header ? ui.muted : differs ? ui.accent : ui.ink);
        cell(row,external,1,header,header ? ui.muted : differs ? SettingsUi.skippedColor(owner) : ui.ink);
        body.addView(row);
        if (!header) ui.line(body,0);
    }

    private void cell(LinearLayout row, String text, float weight, boolean header, int color) {
        var view = ui.text(text,13,color,header);
        view.setPadding(ui.dp(3),0,ui.dp(3),0);
        row.addView(view, Ui.lp(0,-2,weight));
    }

    static String reasons(Issue item) {
        if (item.state()==State.BLOCKED || IntegrityRelationReview.isRelation(item.id())) return item.code();
        StringBuilder out = new StringBuilder(item.code());
        int flags = item.flags();
        append(out,flags,Flag.CONFLICT,"冲突","已有冲突");
        append(out,flags,Flag.MISSING,"缺失","XMP 缺失");
        append(out,flags,Flag.DUAL,"双份","双份 XMP");
        append(out,flags,Flag.SHARED,"共享","共享 XMP");
        append(out,flags,Flag.INVALID,"无法解析","无法解析");
        append(out,flags,Flag.EMPTY,"为空","XMP 为空");
        append(out,flags,Flag.LEGACY,"旧命名","旧命名");
        append(out,flags,Flag.ORPHAN,"未配对","疑似未配对");
        append(out,flags,Flag.RELATION,"关系","图库关系");
        append(out,flags,Flag.PARTIAL,"字段不全","字段不全");
        append(out,flags,Flag.PENDING,"待保存","待保存");
        append(out,flags,Flag.FAILED,"保存失败","保存失败");
        append(out,flags,Flag.DIFFERENT,"不一致","标注不一致");
        append(out,flags,Flag.CHANGED,"变化","摘要变化");
        return out.toString();
    }

    private static void append(StringBuilder out, int flags, int bit, String needle, String label) {
        if ((flags & bit) == 0 || out.indexOf(needle) >= 0) return;
        if (out.length() > 0) out.append(" · ");
        out.append(label);
    }

    private static boolean canProcess(Issue item) {
        int forbidden = Flag.SHARED | Flag.DUAL | Flag.INVALID | Flag.EMPTY | Flag.LEGACY | Flag.OFFLINE | Flag.BUSY
                | Flag.DENIED | Flag.ORPHAN | Flag.RELATION;
        return item.id() > 0 && item.decision()!=null && item.state()!=State.BLOCKED
                && (item.flags() & forbidden)==0;
    }

    private void options(Issue item) {
        if (!live() || item != displayed || !canProcess(item)) return;
        if (item.decision().missing()) {
            confirm(item, "library", "用图库重建", "使用本图的标签、评分和收藏重新创建缺失的 XMP。");
            return;
        }
        reset();
        heading("处理当前图片", false);
        identify(item);
        note("仅处理这一张。选择后还需确认。",ui.muted);
        var menu = new SearchWrap(owner);
        body.addView(menu);
        option(menu,item,"library","用图库","使用图库当前的标签、评分和收藏覆盖这份 XMP 中的对应字段。");
        if (item.decision().externalAvailable())
            option(menu,item,"external","用外部","将 XMP 明确提供的标注应用到图库。外部明确为空的字段会清空本地值。");
        option(menu,item,"merge","合并保留","标签合并去重，保留较高评分和任一方的收藏，并同步图库与 XMP。");
        if (!item.decision().externalAvailable()) note("XMP 中没有可采用的标注。",ui.muted);
        ui.footerAction(controls,"返回核对",false,()->{
            if (live() && item == displayed) render(item,false);
        });
    }

    private void option(SearchWrap menu, Issue item, String mode, String label, String effect) {
        ui.footerAction(menu,label,false,()->confirm(item,mode,label,effect));
    }

    private void confirm(Issue item, String mode, String label, String effect) {
        if (!live() || item != displayed || !canProcess(item)) return;
        int ticket = ++request;
        reset();
        heading("确认" + label + "？", false);
        identify(item);
        note("仅此图 · " + effect,ui.ink);
        ui.footerAction(controls,"取消",false,()->{
            if (live() && item == displayed) render(item,false);
        });
        owner.primary(controls,"确认" + label,()->{
            if (!live() || ticket != request || item != displayed || !canProcess(item)) return;
            review.submitting=true;
            waiting();
            session.resolveReview(item,mode,review::completed);
        });
    }
}
