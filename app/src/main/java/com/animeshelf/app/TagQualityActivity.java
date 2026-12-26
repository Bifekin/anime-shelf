package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import com.animeshelf.app.TagQualityScan.*;
import com.animeshelf.app.security.AppLockManager;
import java.util.*;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;

/** User-initiated inspection. Never serialize names, media IDs or a write approval into a Bundle. */
public final class TagQualityActivity extends BaseGalleryActivity {
    private static final int PAGE=100;
    private static final String TICKET="tagScope";
    // A selection can exceed Binder's transaction buffer. Only the one-shot key crosses it.
    private static final Map<String,Scope> launches=new LinkedHashMap<>();
    private final Results adapter=new Results();
    private TagQualitySession session;
    private SearchStyle ui;
    private LinearLayout header;
    private SearchWrap footer,pager;
    private ListView list;
    private TagQualityDialogs dialogs;
    private boolean shown;
    private TextView stats;
    private ProgressBar busy;
    private long epoch;

    static void open(Activity owner,long group,List<Long> ids) {
        String key=UUID.randomUUID().toString();
        if (launches.size()>=4) launches.remove(launches.keySet().iterator().next());
        launches.put(key,new Scope(ids.isEmpty()?group:TagGroups.ALL,ids));
        owner.startActivity(new Intent(owner,TagQualityActivity.class).putExtra(TICKET,key)
                .putExtra("epoch",FileJobs.epoch(owner)));
    }

    @Override protected boolean themeArtRestricted() { return true; }
    @Override public Object onRetainNonConfigurationInstance() { return session; }

    @Override protected void onCreate(Bundle state) {
        Ui.prepare(this);
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        epoch=getIntent().getLongExtra("epoch",FileJobs.epoch(this));
        if (getLastNonConfigurationInstance() instanceof TagQualitySession previous) session=previous;
        else {
            String key=getIntent().getStringExtra(TICKET);
            Scope scope=key==null?new Scope(TagGroups.ALL,List.of()):launches.remove(key);
            if (scope==null || epoch!=FileJobs.epoch(this) || state!=null) {
                Ui.toast(this,"检查范围已失效，请重新选择");
                finish();
                return;
            }
            session=new TagQualitySession(this,scope,epoch);
        }
        ui=new SearchStyle(this);
        dialogs=new TagQualityDialogs(this,ui);
        var root=TagUi.column(this);
        root.setFitsSystemWindows(true);
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        var bar=SettingsUi.toolbar(this,"标签质量检查");
        bar.getChildAt(0).setOnClickListener(v->onBackPressed());
        ui.icon(bar,"help","检查说明",Color.WHITE,()->{ if (busy.getVisibility()!=View.VISIBLE) dialogs.help(); });
        root.addView(bar);
        var frame=new FrameLayout(this);
        root.addView(frame,Ui.lp(-1,0,1));
        var body=TagUi.column(this);
        frame.addView(body,new FrameLayout.LayoutParams(
                getResources().getConfiguration().screenWidthDp>800?ui.dp(800):MATCH_PARENT,MATCH_PARENT,Gravity.CENTER_HORIZONTAL));
        list=new ListView(this);
        list.setId(android.R.id.list);
        list.setDivider(null);
        list.setItemsCanFocus(true);
        list.setSaveEnabled(false);
        header=TagUi.column(this);
        header.setPadding(ui.side,ui.dp(12),ui.side,ui.dp(4));
        list.addHeaderView(header,null,false);
        pager=ui.footer();
        list.addFooterView(pager,null,false);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p,v,n,id)->{
            if (busy.getVisibility()==View.VISIBLE) return;
            Object entry=p.getItemAtPosition(n);
            session.cancelRead();
            session.notice="";
            if (entry instanceof Finding issue) {
                remember();
                session.focus=issue;
                session.memberPage=0;
                session.selected.clear();
                if (issue.ids().size()==1) session.selected.add(issue.ids().get(0));
                render();
                list.setSelection(0);
            } else if (entry instanceof Label tag) {
                if (!session.selected.remove(tag.id())) session.selected.add(tag.id());
                render();
                if (session.selected.size()==2) list.setSelection(0);
            }
        });
        list.setOnItemLongClickListener((p,v,n,id)->{
            if (busy.getVisibility()==View.VISIBLE) return true;
            Object entry=p.getItemAtPosition(n);
            if (entry instanceof Label tag) dialogs.fullName(tag);
            else if (entry instanceof Finding f && !f.ids().isEmpty()) dialogs.fullName(session.report.scan.label(f.ids().get(0)));
            else return false;
            return true;
        });
        body.addView(list,Ui.lp(-1,0,1));
        SettingsUi.divider(body);
        footer=ui.footer();
        footer.setPadding(ui.side,ui.dp(8),ui.side,ui.dp(8));
        body.addView(footer,Ui.lp(-1,-2));
        busy=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        busy.setIndeterminate(true);
        busy.setVisibility(View.GONE);
        frame.addView(busy,new FrameLayout.LayoutParams(-1,ui.dp(5),Gravity.TOP));
        setContentView(root);
        SettingsUi.chrome(this,root);
    }

    TagQualitySession session() { return session; }

    @Override protected void onResume() {
        super.onResume();
        if (themeRestarting() || isFinishing()) return;
        shown=true;
        session.attach(this::render);
    }

    @Override protected void onPause() {
        shown=false;
        if (session!=null) {
            if (session.focus==null && session.report!=null) remember();
            session.detach();
            dialogs.close();
            clear();
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (session!=null && !isChangingConfigurations()) session.close();
        super.onDestroy();
    }

    @Override void onThemePrivacyChanged() {
        super.onThemePrivacyChanged();
        if (session!=null && shown && !session.valid()) {
            dialogs.close();
            session.invalidate();
        }
    }

    @Override protected void onFilesChanged(long source) {
        if (source!=TagQualitySession.SOURCE && shown && session!=null && !session.saving) {
            dialogs.close();
            session.invalidate();
        }
    }

    @Override public void onBackPressed() {
        if (busy!=null && busy.getVisibility()==View.VISIBLE) {
            session.cancelRead();
            previewReady();
            return;
        }
        if (session!=null && session.focus!=null && !session.saving) {
            session.cancelRead();
            session.focus=null;
            session.selected.clear();
            render();
        } else super.onBackPressed();
    }

    private void remember() {
        session.first=list.getFirstVisiblePosition();
        session.offset=list.getChildCount()==0?0:list.getChildAt(0).getTop();
    }

    void changeScope(long group) {
        session.close();
        session=new TagQualitySession(this,new Scope(group,List.of()),epoch);
        session.attach(this::render);
    }

    void loadingPreview() {
        busy.setVisibility(View.VISIBLE);
        list.setEnabled(false);
        for (int i=0;i<footer.getChildCount();i++) footer.getChildAt(i).setEnabled(false);
    }

    void previewReady() {
        busy.setVisibility(View.GONE);
        list.setEnabled(true);
        for (int i=0;i<footer.getChildCount();i++) footer.getChildAt(i).setEnabled(true);
    }

    private void clear() {
        previewReady();
        header.removeAllViews();
        pager.removeAllViews();
        footer.removeAllViews();
        stats=null;
        adapter.replace(List.of());
    }

    private TextView note(LinearLayout parent,String text,int color) {
        var label=ui.text(text,13,color,false);
        label.setPadding(0,ui.dp(4),0,ui.dp(5));
        label.setLineSpacing(ui.dp(2),1);
        parent.addView(label);
        return label;
    }

    private LinearLayout section(String label) {
        var row=ui.row();
        var title=ui.text(label,16,ui.ink,true);
        title.setAccessibilityHeading(true);
        row.addView(title,Ui.lp(0,-2,1));
        row.setPadding(0,ui.dp(3),0,ui.dp(3));
        header.addView(row);
        return row;
    }

    static String category(Type type) {
        if (type==null) return "全部";
        return switch(type) {
            case NEAR->"名称近似";
            case FORMAT->"格式异常";
            case REFERENCE->"引用异常";
            case ALIAS->"别名冲突";
            case OPTIONAL->"待整理";
        };
    }

    private String range() {
        if (!session.scope.ids().isEmpty()) return "已选标签";
        if (session.scope.groupId()==TagGroups.ALL) return "全部正式标签";
        if (session.scope.groupId()==TagGroups.UNGROUPED) return "未分组标签";
        return session.group.isEmpty()?"当前正式组":session.group;
    }

    private void render() {
        if (!shown || isFinishing()) return;
        clear();
        if (AppLockManager.needsUnlock(this)) return;
        var s=session;
        if (s.saving || s.checking || s.scanning) {
            var r=section(s.saving?"正在保存并复查":s.scanning?(s.paused()?"检查已暂停":"正在检查"):"正在核实检查范围");
            if (!s.paused() || !s.scanning) r.addView(new ProgressBar(this),Ui.lp(ui.dp(22),ui.dp(22)));
            if (s.scanning) {
                note(header,range()+" · "+Ui.integer(s.count)+" 个标签",ui.accent);
                note(header,s.progress,ui.muted);
                ui.footerAction(footer,"取消检查",false,s::stop);
                ui.footerAction(footer,s.paused()?"继续":"暂停",true,()->s.pause(!s.paused()));
            }
            return;
        }
        if (!s.notice.isEmpty()) note(header,s.notice,s.notice.startsWith("已更新")?ui.accent:SettingsUi.skippedColor(this));
        if (s.count<0) {
            ui.footerAction(footer,"返回标签管理",true,this::finish);
            return;
        }
        if (s.focus!=null) { detail(s.focus); return; }
        var r=section(range()+" · "+Ui.integer(s.count)+" 个");
        if (s.scope.ids().isEmpty()) ui.tool(ui.action(r,"更改范围",dialogs::scope),null,false);
        if (s.report==null) {
            note(header,"只核对标签与关联，不读原图和 XMP，不跑模型。",ui.muted);
            ui.line(header,0);
            intro("tag","名称与别名","比较大小写、空格、下划线和全半角差异，检查别名占用。");
            intro("fields","格式与引用","定位多余空白、不可见字符和失效引用。");
            intro("folder","待整理","空标签、未分组标签单独列出，默认收起。");
            note(header,"同名角色、不同作品与差分版本可以共存。所有改动都需单独确认。",ui.muted);
        } else overview();
        if (s.report!=null && s.scope.ids().size()>1 && s.report.scan.checked()==s.scope.ids().size())
            ui.footerAction(footer,"已选标签入组",false,dialogs::join);
        if (s.report!=null && s.report.skipped()>0)
            ui.footerAction(footer,"恢复跳过 "+s.report.skipped(),false,()->{
                s.report.restore();
                filter(s.filter);
            });
        ui.footerAction(footer,s.report==null?"开始检查":"重新检查",true,s::scan);
        list.setSelectionFromTop(Math.min(s.first,adapter.getCount()),s.offset);
    }

    private void intro(String icon,String label,String description) {
        var row=ui.row();
        row.setPadding(0,ui.dp(12),0,ui.dp(8));
        row.addView(ui.glyph(icon,ui.accent,19,34));
        var column=TagUi.column(this);
        column.setPadding(ui.dp(6),0,0,0);
        column.addView(ui.text(label,15,ui.ink,true));
        note(column,description,ui.muted);
        row.addView(column,Ui.lp(0,-2,1));
        header.addView(row);
    }

    private void overview() {
        var s=session;
        var report=s.report;
        if (report.scan.limited()>0) note(header,"部分未核实 · 受限项目未展示，请核对权限或存储状态。",SettingsUi.skippedColor(this));
        var count=ui.row();
        count.setPadding(ui.dp(12),ui.dp(9),ui.dp(12),ui.dp(9));
        count.setBackground(ui.shape(ui.tone,4,0));
        header.addView(count);
        number(count,"已检查",report.scan.checked());
        number(count,"涉及标签",report.affected());
        number(count,"候选组",report.candidates());
        var line=section((s.filter==null?"建议核对":category(s.filter))+" · "+Ui.integer(s.items.size()));
        if (!report.scan.findings().isEmpty()) ui.tool(ui.action(line,"筛选",dialogs::filter),"filter",s.filter!=null);
        if (s.filter==null && !report.items(Type.OPTIONAL).isEmpty()) {
            var row=new SearchWrap(this);
            ui.tool(ui.action(row,"待整理 "+Ui.integer(report.items(Type.OPTIONAL).size()),()->filter(Type.OPTIONAL)),null,false);
            header.addView(row);
        }
        if (s.items.isEmpty()) note(header,s.filter!=null?"当前筛选下没有剩余项目。":
                report.skipped()>0?"本次剩余项目已跳过。":"已检查范围内没有需要核对的问题。",ui.muted);
        else note(header,"点按查看原因和对照，长按查看完整原名。",ui.muted);
        ui.line(header,0);
        slice(s.items,s.page,false);
    }

    private void number(LinearLayout row,String label,int value) {
        var box=TagUi.column(this);
        box.addView(ui.text(Ui.integer(value),19,ui.accent,true));
        box.addView(ui.text(label,12,ui.muted,false));
        row.addView(box,Ui.lp(0,-2,1));
    }

    void filter(Type type) {
        session.first=session.offset=session.page=0;
        session.notice="";
        refreshResults(type);
    }

    private void refreshResults(Type type) {
        var s=session;
        var report=s.report;
        s.read(signal->{
            if (!report.scan.current(signal)) throw TagQualityScan.stale();
            return report.remaining(type,signal);
        },items->{
            s.focus=null;
            s.selected.clear();
            s.filter=type;
            s.items=items;
            s.page=Math.max(0,Math.min(s.page,(items.size()-1)/PAGE));
            render();
        });
    }

    private void slice(List<?> values,int page,boolean detail) {
        int start=page*PAGE;
        int end=Math.min(start+PAGE,values.size());
        adapter.replace(values.subList(Math.min(start,end),end));
        if (start>0) ui.footerAction(pager,"上一页",false,()->move(page-1,detail));
        if (start>0 || end<values.size()) pager.addView(ui.text("第 "+(page+1)+" 页",13,ui.muted,false));
        if (end<values.size()) ui.footerAction(pager,"下一页",false,()->move(page+1,detail));
    }

    private void move(int page,boolean detail) {
        if (detail) session.memberPage=page;
        else session.page=page;
        render();
        list.setSelection(1);
    }

    private void detail(Finding f) {
        var s=session;
        var report=s.report;
        var scan=report.scan;
        var line=section(category(f.type()));
        ui.tool(ui.action(line,"本次跳过",()->{
            if (s.focus!=f) return;
            report.skip(f);
            refreshResults(s.filter);
        }),null,false);
        note(header,scan.description(f),ui.accent);
        if (f.ids().isEmpty()) {
            note(header,f.reason(),ui.ink);
            ui.footerAction(footer,"返回清单",true,this::onBackPressed);
            if (f.key().equals("ref:media_tags"))
                ui.footerAction(footer,"完整性检查",false,()->startActivity(new Intent(this,IntegrityActivity.class)));
            return;
        }
        int selected=s.selected.size();
        var choices=section("正式标签 · "+f.ids().size()+" 个");
        if (f.ids().size()>1) {
            if (selected>0) ui.action(choices,"清空选择",()->{s.cancelRead();s.notice="";s.selected.clear();render();});
            else ui.action(choices,"全选本组",()->{s.cancelRead();s.notice="";s.selected.addAll(f.ids());render();});
        }
        if (selected==0) note(header,"选择一项可编辑，选择两项可对照，多选可加入同一个正式组。",ui.muted);
        else if (selected<=2 && s.notice.isEmpty()) {
            var ids=List.copyOf(s.selected);
            stats=note(header,"正在核实可见关联…",ui.muted);
            var label=stats;
            s.read(signal->{
                if (!scan.current(signal)) throw TagQualityScan.stale();
                var values=TagQualityReport.compare(getApplicationContext(),ids,signal);
                if (!scan.current(signal)) throw TagQualityScan.stale();
                return values;
            },values->{
                if (label!=stats) return;
                var detail=new StringBuilder();
                for (int i=0;i<values.size();i++) {
                    var v=values.get(i);
                    detail.append(shortName(scan.label(ids.get(i)).name())).append("  ·  可见 ").append(Ui.integer(v.visible()))
                            .append("  ·  手动映射 ").append(v.manual());
                    if (v.personal()) detail.append("  ·  已配置个性化");
                    if (v.ignored()) detail.append("  ·  已忽略推荐");
                    detail.append('\n');
                }
                if (values.size()==2) detail.append("共同可见媒体 ").append(Ui.integer(values.get(0).overlap())).append(" 项");
                label.setText(detail.toString().trim());
            });
        } else if (selected>2) note(header,"已选 "+Ui.integer(selected)+" 个标签，仅调整分组关系。",ui.accent);
        ui.line(header,0);
        slice(f.ids(),s.memberPage,true);
        if (selected==1) {
            var item=scan.label(s.selected.iterator().next());
            ui.footerAction(footer,"定位",false,()->dialogs.locate(item));
            ui.footerAction(footer,"别名",false,()->dialogs.aliases(item));
            ui.footerAction(footer,"加入组",false,dialogs::join);
            ui.footerAction(footer,"改名",true,()->dialogs.edit(item,true));
        } else {
            ui.footerAction(footer,"返回清单",false,this::onBackPressed);
            if (selected>0) ui.footerAction(footer,"加入组",true,dialogs::join);
        }
    }

    private final class Results extends BaseAdapter {
        private List<?> values=List.of();
        void replace(List<?> next) { values=next; notifyDataSetChanged(); }
        @Override public int getCount() {return values.size();}
        @Override public long getItemId(int position) {return position;}
        @Override public Object getItem(int position) {
            Object row=values.get(position);
            return row instanceof Long id ? session.report.scan.label(id) : row;
        }

        @Override public View getView(int position,View old,ViewGroup parent) {
            var row=old instanceof LinearLayout view?view:ui.row();
            if (row.getChildCount()==0) {
                row.setPadding(ui.side,ui.dp(10),ui.dp(8),ui.dp(10));
                var words=TagUi.column(TagQualityActivity.this);
                var name=ui.text("",15,ui.ink,true);
                name.setMaxLines(2);
                name.setEllipsize(TextUtils.TruncateAt.END);
                words.addView(name);
                var hint=ui.text("",13,ui.muted,false);
                hint.setMaxLines(3);
                hint.setEllipsize(TextUtils.TruncateAt.END);
                hint.setPadding(0,ui.dp(3),0,0);
                words.addView(hint);
                row.addView(words,Ui.lp(0,-2,1));
                row.addView(ui.glyph("check",ui.accent,17,30));
            }
            var words=(LinearLayout)row.getChildAt(0);
            var name=(TextView)words.getChildAt(0);
            var hint=(TextView)words.getChildAt(1);
            var mark=(ImageView)row.getChildAt(1);
            Object entry=getItem(position);
            boolean checked=false;
            if (entry instanceof Finding f) {
                var scan=session.report.scan;
                String title=scan.title(f);
                if (f.ids().size()==2) title=scan.label(f.ids().get(0)).name()+"  ·  "+scan.label(f.ids().get(1)).name();
                name.setText(title);
                hint.setText(f.ids().isEmpty()?category(f.type()):category(f.type())+"  ·  "+f.reason());
                mark.setImageDrawable(ui.drawable("left",ui.muted));
                mark.setRotation(180);
            } else if (entry instanceof Label t) {
                checked=session.selected.contains(t.id());
                name.setText(t.name().isBlank()?"空白名称":t.name());
                hint.setText(getString(R.string.tag_quality_member_info,
                        brief(t.aliases(),"无"),brief(t.groups(),"未分组")));
                mark.setImageDrawable(ui.drawable(checked?"check":"unrated",checked?ui.accent:ui.outline));
                mark.setRotation(0);
            }
            mark.setVisibility(View.VISIBLE);
            row.setActivated(checked);
            row.setBackgroundColor(checked?ui.tint:Color.TRANSPARENT);
            return row;
        }
    }

    private static String shortName(String name) {
        if (name.length()<=64 || name.codePointCount(0,name.length())<=64) return name;
        return name.substring(0,name.offsetByCodePoints(0,64))+"…";
    }

    static String brief(List<String> entries,String fallback) {
        if (entries.isEmpty()) return fallback;
        StringJoiner names=new StringJoiner("、");
        for (int i=0;i<Math.min(entries.size(),3);i++) names.add(shortName(entries.get(i)));
        String joined=names.toString();
        return entries.size()<=3 ? joined : joined+" 等 "+entries.size()+" 项";
    }
}
