package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.view.*;
import android.widget.*;
import com.animeshelf.app.TagQualityScan.*;
import com.animeshelf.app.TagQualityEdit.Kind;

import java.util.*;
import java.util.function.Consumer;

/** Every edit enters the same impact preview. Dialogs never keep an approval across onPause. */
final class TagQualityDialogs {
    private final TagQualityActivity owner;
    private final SearchStyle ui;
    private AlertDialog active;

    TagQualityDialogs(TagQualityActivity owner,SearchStyle ui) {
        this.owner=owner;
        this.ui=ui;
    }

    void close() {
        if (active!=null) {
            active.dismiss();
            owner.session().revoke();
            active=null;
        }
    }

    private SearchWrap panel(String title,Consumer<LinearLayout> populate) {
        close();
        var root=TagUi.column(owner);
        var bar=ui.row();
        bar.setPadding(ui.side,0,0,0);
        bar.addView(ui.text(title,16,ui.ink,true),Ui.lp(0,-2,1));
        ui.icon(bar,"close","关闭",ui.muted,this::close);
        root.addView(bar);
        ui.line(root,0);
        var scroll=new ScrollView(owner);
        var body=TagUi.column(owner);
        body.setPadding(ui.side,ui.dp(10),ui.side,ui.dp(10));
        populate.accept(body);
        scroll.addView(body);
        root.addView(scroll,Ui.lp(-1,-2,1));
        var actions=ui.footer();
        actions.setPadding(ui.side,0,ui.side,ui.dp(10));
        root.addView(actions);
        var dialog=new GalleryDialogBuilder(owner).setView(root).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(ignored->{
            if (active==dialog) {
                owner.session().revoke();
                active=null;
            }
        });
        active=dialog;
        dialog.show();
        ui.centeredPanel(dialog);
        return actions;
    }

    private void text(LinearLayout body,String label) {
        var value=ui.text(label,14,ui.ink,false);
        value.setPadding(0,ui.dp(3),0,ui.dp(6));
        value.setLineSpacing(ui.dp(2),1);
        body.addView(value);
    }

    void help() {
        panel("检查说明",body->{
            text(body,"只在点击开始后检查。近似名称仅供对照，作品限定、年份、角色和画师前缀都会保留。相同翻译不会单独触发建议。");
            text(body,"只可调整检查范围内的标签。范围外名称占用、无法确认归属的引用只作提示。待整理包含未分组或暂无关联的标签，可继续保留。");
            text(body,"改名后，关联图片需要另行保存元数据。保存前采用仍含旧名的 XMP 可能重新创建原标签。别名和分组调整不会写入 XMP。");
            text(body,"跳过只在本次检查中有效。取消检查会舍弃未完成的结果。");
        });
    }

    void fullName(Label tag) {
        panel("正式标签",body->{
            text(body,tag.name());
            if (!tag.aliases().isEmpty()) text(body,"别名\n"+TagQualityActivity.brief(tag.aliases(),"无"));
            if (!tag.groups().isEmpty()) text(body,"正式组\n"+TagQualityActivity.brief(tag.groups(),"未分组"));
        });
    }

    void filter() {
        var state=owner.session();
        panel("筛选检查结果",body->{
            var wrap=new SearchWrap(owner);
            body.addView(wrap);
            filterChoice(wrap,null,state);
            for (Type type:Type.values()) if (!state.report.items(type).isEmpty())
                filterChoice(wrap,type,state);
            text(body,"待整理单独查看，不计入异常。");
        });
    }

    private void filterChoice(SearchWrap row,Type type,TagQualitySession state) {
        String title=type==null?"全部异常":TagQualityActivity.category(type);
        ui.tool(ui.action(row,title,()->{
            close();
            owner.filter(type);
        }),null,state.filter==type);
    }

    private void choose(String title,String caption,List<TagUi.Choice> choices,Set<Long> initial,Consumer<Long> use) {
        close();
        var chooser=new TagUi.Chooser(owner,title,caption,choices,initial,false,"",ids->use.accept(ids.iterator().next()),null,null);
        active=chooser.dialog;
        active.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        chooser.showCompact(ui);
    }

    void scope() { groups(false); }
    void join() { groups(true); }

    private void groups(boolean join) {
        var s=owner.session();
        var focus=s.focus;
        List<Long> selected=focus==null?s.scope.ids():List.copyOf(s.selected);
        var report=s.report;
        owner.loadingPreview();
        s.read(signal->{
            if (join && (report==null || !report.scan.current(signal))) throw TagQualityScan.stale();
            List<TagUi.Choice> choices=new ArrayList<>();
            if (!join) {
                choices.add(new TagUi.Choice(TagGroups.ALL,"全部正式标签",""));
                choices.add(new TagUi.Choice(TagGroups.UNGROUPED,"未分组标签",""));
            }
            try (var c=AppDatabase.get(owner.getApplicationContext()).getReadableDatabase()
                    .rawQuery("SELECT id,name FROM tag_groups ORDER BY name COLLATE NOCASE,id",null,signal)) {
                while(c.moveToNext()) {
                    signal.throwIfCanceled();
                    choices.add(new TagUi.Choice(c.getLong(0),c.getString(1),""));
                }
            }
            return choices;
        },choices->{
            owner.previewReady();
            if (s.focus!=focus || (focus!=null && !selected.equals(List.copyOf(s.selected)))) return;
            if (choices.isEmpty()) {
                panel("暂无正式组",b->text(b,"请先在标签组管理中新建分组。"));
                return;
            }
            choose(join?"加入正式组":"选择检查范围",join?"已选 "+selected.size()+" 个标签 · 保留其他分组关系":"不含最近或常用的动态补充项",
                    choices,join?Set.of():Set.of(s.scope.groupId()),id->{
                        if (!join) owner.changeScope(id);
                        else if (s.focus==focus && (focus==null || selected.equals(List.copyOf(s.selected))))
                            request(Kind.JOIN,selected,"",false,id);
                    });
        });
    }

    void aliases(Label tag) {
        var bar=panel("管理别名",body->{
            text(body,tag.name());
            if (tag.aliases().isEmpty()) text(body,"暂无别名。");
            else text(body,"现有 "+tag.aliases().size()+" 个别名\n"+String.join("、",tag.aliases().subList(0,Math.min(12,tag.aliases().size()))));
        });
        if (!tag.aliases().isEmpty()) ui.footerAction(bar,"移除别名",false,()->{
            var choices=new ArrayList<TagUi.Choice>();
            for (int i=0;i<tag.aliases().size();i++)
                choices.add(new TagUi.Choice(i,tag.aliases().get(i),""));
            choose("选择要移除的别名","仅断开此名称的关联",choices,Set.of(),idx->
                    request(Kind.REMOVE_ALIAS,List.of(tag.id()),tag.aliases().get(idx.intValue()),false,0));
        });
        ui.footerAction(bar,"添加别名",true,()->edit(tag,false));
    }

    void edit(Label tag,boolean rename) {
        var input=TagUi.field(owner,rename?"正式名称":"新别名");
        ui.searchField(input);
        input.setSaveEnabled(false);
        if (rename) { input.setText(tag.name()); input.selectAll(); }
        var keep=new CheckBox(owner);
        keep.setText("保留旧名为别名");
        keep.setTextSize(14);
        keep.setChecked(true);
        keep.setTextColor(ui.ink);
        var bar=panel(rename?"更正标签名":"添加别名",body->{
            text(body,"当前名称  "+tag.name());
            body.addView(input,Ui.lp(-1,-2));
            if (rename) body.addView(keep);
        });
        active.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        ui.footerAction(bar,"取消",false,this::close);
        ui.footerAction(bar,"预览影响",true,()->{
            String value=input.getText().toString().trim();
            if (value.isEmpty() || rename && value.equals(tag.name())) {
                input.setError(value.isEmpty()?"请输入名称":"名称没有变化");
                return;
            }
            request(rename?Kind.RENAME:Kind.ADD_ALIAS,List.of(tag.id()),value,rename&&keep.isChecked(),0);
        });
    }

    private void request(Kind kind,List<Long> ids,String value,boolean keep,long group) {
        var s=owner.session();
        TagQualityEdit.Request request;
        try { request=new TagQualityEdit.Request(kind,ids,value,keep,group,s.scope.groupId()); }
        catch (IllegalArgumentException | IllegalStateException badInput) {
            panel("请核对名称",b->text(b,badInput.getMessage()));
            return;
        }
        close();
        owner.loadingPreview();
        s.preview(request,change->{
            owner.previewReady();
            confirm(change);
        });
    }

    private void confirm(TagQualityEdit.Preview change) {
        var s=owner.session();
        var row=panel("确认影响",body->{
            text(body,change.message());
            if (change.request().kind()==Kind.RENAME)
                text(body,"按标签 ID 的条件不变。精确名称可以匹配别名，包含、开头、结尾条件只匹配正式名。");
        });
        ui.footerAction(row,"取消",false,this::close);
        if (change.changes()>0) {
            var dialog=active;
            ui.footerAction(row,"确认修改",true,()->{
                if (active!=dialog || s.saving) return;
                s.commit(change);
                close();
            });
        }
    }

    void locate(Label tag) {
        var s=owner.session();
        var report=s.report;
        owner.loadingPreview();
        s.read(signal->{
            if (!report.scan.current(signal)) throw TagQualityScan.stale();
            var context=owner.getApplicationContext();
            var db=AppDatabase.get(context);
            TagQualityEditMedia.inspect(context,db.getReadableDatabase(),tag.id(),s.epoch,signal);
            if (!report.scan.current(signal)) throw TagQualityScan.stale();
            return tag.id();
        },id->{
            owner.previewReady();
            panel("定位标签",body->{
                text(body,tag.name());
                var buttons=new SearchWrap(owner);
                body.addView(buttons);
                ui.tool(ui.action(buttons,"按原名搜索",()->{
                    close();
                    owner.startActivity(new Intent(owner,TagManagementActivity.class).putExtra("qualityTag",id.longValue()));
                }),"tag",false);
                ui.tool(ui.action(buttons,"标签映射",()->{
                    close();
                    owner.startActivity(AssistMappingActivity.intent(owner,null).putExtra("qualityTag",id.longValue()));
                }),"fields",false);
            });
        });
    }
}
