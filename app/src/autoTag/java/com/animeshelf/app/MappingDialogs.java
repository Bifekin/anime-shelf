package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;
import com.animeshelf.app.MappingStore.*;
import com.animeshelf.app.MappingIndex.Word;
import static android.view.ViewGroup.LayoutParams.*;

final class MappingDialogs {
    private final AssistMappingActivity a;
    private final AssistMappingManager state;
    private final SearchStyle ui;
    private AlertDialog current;
    private AlertDialog wordPanel;
    private volatile int generation;

    MappingDialogs(AssistMappingActivity activity){
        a=activity;state=a.session;ui=a.ui;
    }
    private int dp(int n){return ui.dp(n);}
    void close(){
        generation++;
        wordPanel=null;
        if(current!=null){current.dismiss();current=null;}
    }
    void closeWord(){if(wordPanel!=null)close();}
    private AlertDialog show(AlertDialog.Builder builder){
        close();
        current=builder.show();
        current.setOnDismissListener(d->{if(current==d){generation++;current=null;wordPanel=null;}});
        return current;
    }
    private LinearLayout body(){
        LinearLayout col=TagUi.column(a);
        col.setPadding(dp(18),dp(10),dp(18),0);
        return col;
    }
    private void note(LinearLayout col,String text){
        var t=ui.text(text,13,ui.muted,false);
        t.setPadding(0,dp(6),0,dp(6));
        col.addView(t);
    }
    private void choices(LinearLayout body,String[] names,int[] choice,int slot,int end){
        SearchWrap wrap=new SearchWrap(a);
        for(int i=0;i<end;i++){
            int selected=i;
            TextView v=a.textButton(names[i],()->{
                choice[slot]=selected;
                for(int n=0;n<wrap.getChildCount();n++)ActionStyle.similarFilter((TextView)wrap.getChildAt(n),n==selected);
            });
            ActionStyle.similarFilter(v,i==choice[slot]);wrap.addView(v);
        }
        body.addView(wrap);
    }
    void filter(){
        var p=a.page();
        var col=body();
        int[] choices={p.type,p.source};
        boolean canScope=!p.groups&&p.detail==null;
        boolean[] flags={p.multi,p.ignored,p.batch,p.changedOnly};
        TextView dictionary=a.textButton("全部词典",()->{});
        TextView batch=a.textButton("本批出现",()->{});
        TextView ignored=a.textButton("已全局忽略",()->{});
        Runnable render=()->{
            ActionStyle.similarFilter(batch,flags[2]);
            ActionStyle.similarFilter(dictionary,!flags[2]);
            ActionStyle.similarFilter(ignored,flags[1]);
        };
        if(canScope){
            note(col,"数据范围");
            var range=new SearchWrap(a);
            range.addView(dictionary);range.addView(batch);col.addView(range);
            dictionary.setOnClickListener(v->{flags[2]=false;render.run();});
            batch.setOnClickListener(v->{flags[2]=true;flags[1]=false;render.run();});
            batch.setEnabled(a.batch.available());
            if(!batch.isEnabled())note(col,"请从推荐选区进入，查看本批命中与样图");
        }
        note(col,"特征类别");
        choices(col,AssistMappingActivity.TYPES,choices,0,5);
        note(col,"关联来源");
        choices(col,AssistMappingActivity.SOURCES,choices,1,p.groups?3:5);
        note(col,"附加条件");
        SearchWrap wrap=new SearchWrap(a);
        var multi=a.textButton("多特征关联",()->{});
        ActionStyle.similarFilter(multi,flags[0]);
        multi.setOnClickListener(v->ActionStyle.similarFilter(multi,flags[0]=!flags[0]));
        ignored.setOnClickListener(v->{
            flags[1]=!flags[1];
            if(flags[1])flags[2]=false;
            render.run();
        });
        render.run();
        wrap.addView(multi);wrap.addView(ignored);
        if(canScope&&state.index!=null&&state.index.hasChanges()){
            var changed=a.textButton("本次改动",()->{});
            ActionStyle.similarFilter(changed,flags[3]);
            changed.setOnClickListener(v->ActionStyle.similarFilter(changed,flags[3]=!flags[3]));
            wrap.addView(changed);
        }
        col.addView(wrap);
        ScrollView scroll=new ScrollView(a);scroll.addView(col);
        show(new GalleryDialogBuilder(a).setTitle("筛选标签映射").setView(scroll)
                .setNeutralButton("重置",(d,w)->{p.changedOnly=false;a.setBatch(false);a.applyFilters(0,p.groups?1:0,false,false);})
                .setNegativeButton("取消",null)
                .setPositiveButton("应用",(d,w)->{
                    p.changedOnly=flags[3];a.setBatch(flags[2]);
                    a.applyFilters(choices[0],choices[1],flags[0],flags[1]);
                }));
    }
    void leave(){
        show(new GalleryDialogBuilder(a).setTitle("还有 "+a.page().selected.size()+" 项未提交")
                .setMessage("可继续选词，或提交给「"+a.page().adding.name()+"」。")
                .setNeutralButton("放弃",(d,w)->a.pop())
                .setNegativeButton("继续选择",null)
                .setPositiveButton("提交",(d,w)->{close();prepare(a.selectedWords(),a.page().adding);}));
    }
    void wholeGroups(){
        var targets=new LinkedHashSet<Target>();
        for(String key:a.page().selected){
            var tag=state.snapshot.link(key).effective();
            if(tag!=null)targets.add(tag);
        }
        Set<String> extra=new LinkedHashSet<>();
        for(Target t:targets)for(Word w:state.index.manual(t.id()))extra.add(w.key());
        extra.removeAll(a.page().selected);
        if(extra.isEmpty()){Ui.toast(a,"已包含这些组的全部手动关联");return;}
        show(new GalleryDialogBuilder(a).setTitle("选择完整组")
                .setMessage("将另外选中 "+extra.size()+" 项手动关联，包含未命中当前条件的特征。")
                .setNegativeButton("取消",null).setPositiveButton("增加选择",(d,w)->{
                    a.remember();a.page().selected.addAll(extra);a.query(true);
                }));
    }
    void picked(){
        var selected=a.selectedWords();
        var removed=new HashSet<String>();
        var list=new ListView(a);
        list.setAdapter(new ArrayAdapter<Word>(a,android.R.layout.simple_list_item_multiple_choice,selected){
            @Override public View getView(int i,View view,ViewGroup parent){
                CheckedTextView text=(CheckedTextView)super.getView(i,view,parent);
                Word item=getItem(i);
                text.setText(a.rows.caption(item,"",null,false));
                text.setChecked(!removed.contains(item.key()));
                return text;
            }
        });
        list.setOnItemClickListener((parent,v,i,id)->{
            String key=selected.get(i).key();
            if(!removed.add(key))removed.remove(key);
            if(v instanceof CheckedTextView box)box.setChecked(!removed.contains(key));
        });
        boolean samples=a.batch.available()&&selected.size()>1;
        if(samples)list.setOnItemLongClickListener((parent,v,i,id)->{
            Word word=selected.get(i);
            if(a.batch.allowed(word))a.batch.show(word);
            else Ui.toast(a,"该特征不提供本批样图");
            return true;
        });
        show(new GalleryDialogBuilder(a).setTitle("已选 "+selected.size()+" 个特征"+(samples?" · 长按看样图":"")).setView(list)
                .setNegativeButton("取消",null).setNeutralButton("清空选择",(d,w)->a.exitSelection())
                .setPositiveButton("完成",(d,w)->{
                    if(removed.isEmpty())return;
                    a.remember();a.page().selected.removeAll(removed);
                    if(a.page().selected.isEmpty())a.exitSelection();else a.query(true);
                }));
    }
    private void copy(String text){
        var cb=a.getSystemService(ClipboardManager.class);
        if(cb==null){Ui.toast(a,"无法访问剪贴板");return;}
        cb.setPrimaryClip(ClipData.newPlainText("模型特征",text));
        Ui.toast(a,"已复制 "+text);
    }
    private void option(SearchWrap bar,String title,boolean primary,Runnable fn){
        var view=a.textButton(title,()->{close();fn.run();});
        if(primary)ActionStyle.primary(view);
        else if(title.equals("解除关联"))ActionStyle.danger(view,false);
        bar.addView(view);
    }
    void word(Word w){
        var col=body();
        col.setPadding(dp(18),dp(12),dp(14),dp(16));
        var link=state.snapshot.link(w.key());
        Target tag=link.effective();
        String raw=w.key().replaceFirst("^(character|artist):","");
        var header=ui.row();
        var title=ui.text("",18,ui.ink,false);
        title.setText(a.rows.caption(w,"",tag==null?null:tag.name(),false));
        title.setAccessibilityHeading(true);
        title.setFocusable(true);
        title.setOnLongClickListener(v->{copy(raw);return true;});
        title.setPadding(0,dp(6),dp(6),dp(6));
        title.setMinHeight(dp(40));
        title.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title,AssistMappingActivity.weight());
        if(!raw.equals(w.key())){
            var key=ToolbarIcons.button(a,"copy","复制完整键",()->copy(w.key()));
            key.setTooltipText(w.key());
            key.setPadding(dp(10),dp(10),dp(10),dp(10));
            header.addView(key,new LinearLayout.LayoutParams(dp(40),dp(40)));
        }
        var dismiss=ToolbarIcons.button(a,"close","关闭",this::close);
        dismiss.setPadding(dp(10),dp(10),dp(10),dp(10));
        header.addView(dismiss,new LinearLayout.LayoutParams(dp(40),dp(40)));
        col.addView(header);
        String status=tag==null?"未关联":(link.explicit()==null?"自动匹配":"手动关联")+"「"+tag.name()+"」";
        col.addView(ui.text(AssistMappingActivity.TYPES[w.type()]+" · "+status,13,ui.muted,false));
        boolean canView=a.batch.allowed(w);
        var hits=canView?a.batch.result():null;
        if(hits!=null)note(col,"本批命中 "+hits.count(w.key())+" 张");
        if(state.snapshot.ignoredFeatures.contains(w.key()))note(col,"该模型特征已全局忽略");
        if(tag!=null&&state.snapshot.ignoredTags.contains(tag.id()))note(col,"目标图库标签已全局忽略");
        if(w.type()==4)note(col,"当前词表中找不到此键，可保留或解除。");
        var bar=new SearchWrap(a);
        bar.setPadding(0,dp(14),0,0);col.addView(bar);
        if(w.type()!=4){
            option(bar,tag==null?"关联到":"更改关联",true,()->chooseFor(List.of(w)));
            if(canView&&(hits==null||hits.count(w.key())>0))option(bar,"查看样图",false,()->a.batch.show(w));
            if(tag!=null&&link.explicit()==null)option(bar,"固定关联",false,()->prepare(List.of(w),tag));
        }
        if(link.explicit()!=null)option(bar,"解除关联",false,()->prepare(List.of(w),null));
        ScrollView scroll=new ScrollView(a);scroll.addView(col);
        wordPanel=show(new GalleryDialogBuilder(a).setView(scroll));
    }
    void chooseFor(List<Word> selection){
        pick(selection,tag->prepare(selection,tag));
    }
    private int listHeight(){
        var cfg=a.getResources().getConfiguration();
        return dp(Math.max(100,Math.min(390,cfg.screenHeightDp-285)));
    }
    void pick(List<Word> selection,Consumer<Target> accept){
        var col=body();
        if(!selection.isEmpty())note(col,selection.size()==1?selection.get(0).label():"已选 "+selection.size()+" 个特征");
        EditText input=TagUi.field(a,"搜索图库标签或别名");
        ui.searchField(input);col.addView(input);
        TextView info=Ui.muted(a,"");
        info.setPadding(0,dp(6),0,dp(6));col.addView(info);
        var list=new SafeFastScrollListView(a);
        list.setFastScrollEnabled(true);
        col.addView(list,new LinearLayout.LayoutParams(MATCH_PARENT,listHeight()));
        var picker=show(new GalleryDialogBuilder(a).setTitle("选择图库标签").setView(col)
                .setNegativeButton("取消",null).setPositiveButton("新建图库标签",null));
        picker.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                |WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        picker.getButton(-1).setOnClickListener(v->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()){input.setError("请先输入新标签名称");input.requestFocus();return;}
            if(AssistRank.reservedRating(name)){input.setError("分级名称不能用于普通关联");return;}
            for(Target tag:state.snapshot.tags.values())if(tag.name().equalsIgnoreCase(name)){
                input.setError("已有同名标签，请在列表中选择");return;
            }
            close();accept.accept(new Target(0,name));
        });
        Runnable refresh=()->{
            String term=input.getText().toString();
            int ticket=++generation;
            list.setEnabled(false);info.setText("正在查找…");
            var index=state.index;
            TaskUi.presentationWorker.execute(()->{
                if(generation!=ticket)return;
                List<Target> tags=index.targets(term,selection,()->generation!=ticket);
                if(generation!=ticket)return;
                a.runOnUiThread(()->{
                    if(ticket!=generation||!picker.isShowing())return;
                    info.setText(tags.isEmpty()?"没有匹配项，可输入名称新建":"匹配 "+tags.size()+" 个图库标签");
                    list.setAdapter(new ArrayAdapter<Target>(a,android.R.layout.simple_list_item_1,tags){
                        @Override public View getView(int i,View v,ViewGroup parent){
                            var t=(TextView)super.getView(i,v,parent);
                            Target tag=getItem(i);
                            CharSequence label=tag.name();
                            String reason=term.isEmpty()&&index.recent(tag)?"最近使用":"";
                            if(selection.size()==1){
                                Word w=selection.get(0);
                                reason=a.showTranslations&&tag.name().equalsIgnoreCase(w.translation())?"译名相同":
                                        tag.name().equalsIgnoreCase(w.label())?"原名相同":
                                        tag.equals(state.snapshot.link(w.key()).inferred())?"同名或别名匹配":reason;
                            }
                            if(!reason.isEmpty()){
                                label=new SpannableStringBuilder(tag.name()).append("   ")
                                        .append(reason,new android.text.style.ForegroundColorSpan(ui.muted),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            }
                            t.setText(label);t.setTextColor(ui.ink);t.setTextSize(15);
                            t.setMinHeight(dp(42));
                            return t;
                        }
                    });
                    list.setOnItemClickListener((p,v,i,id)->{
                        if(ticket==generation){close();accept.accept(tags.get(i));}
                    });
                    list.setEnabled(true);
                });
            });
        };
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int i,int n,int end){}
            public void afterTextChanged(Editable text){refresh.run();}
            public void onTextChanged(CharSequence s,int i,int n,int end){}
        });
        refresh.run();
    }

    private record Plan(List<Change> edits,List<Change> clean,List<String> details,int moved,int same,
                        int blocked,String warning){}
    private static Plan plan(Snapshot data,List<Word> selection,Target target){
        List<Change> edits=new ArrayList<>(),clean=new ArrayList<>();
        List<String> lines=new ArrayList<>();
        int moved=0,same=0,blocked=0;
        for(Word word:selection){
            Link before=data.link(word.key());
            if(Objects.equals(target,before.explicit())){same++;continue;}
            String issue=target==null?null:word.type()==4?"旧特征仅支持解除关联":data.typeConflict(word.key(),target);
            if(issue!=null){
                lines.add(word.label()+" · "+issue);
                blocked++;continue;
            }
            Change change=new Change(word.key(),before,target);
            edits.add(change);
            Target prior=before.effective();
            if(target==null){
                String after=before.inferred()==null?"未关联":"同名匹配到「"+before.inferred().name()+"」";
                lines.add(word.label()+" · "+prior.name()+" → "+after);
            }else if(prior!=null&&!prior.equals(target)){
                moved++;
                lines.add(word.label()+" · "+(before.explicit()==null?"同名 · ":"")+prior.name()+" → "+target.name());
            }else{
                clean.add(change);
                lines.add(word.label()+" → "+target.name());
            }
        }
        return new Plan(edits,clean,lines,moved,same,blocked,data.warning(edits));
    }

    void prepare(List<Word> selection,Target target){
        if(!a.ready()||selection.isEmpty())return;
        a.remember();
        Snapshot snapshot=state.snapshot;
        if(selection.size()<128){review(plan(snapshot,selection,target),target);return;}
        int ticket=++generation;
        var selected=Set.copyOf(a.page().selected);
        var page=a.page();
        Ui.toast(a,"正在核对 "+selection.size()+" 项关联");
        TaskUi.presentationWorker.execute(()->{
            Plan result=plan(snapshot,selection,target);
            a.runOnUiThread(()->{
                if(ticket==generation&&state.snapshot==snapshot&&a.ready()&&page==a.page()
                        &&selected.equals(page.selected))review(result,target);
            });
        });
    }
    private void review(Plan plan,Target target){
        boolean unlink=target==null;
        String name=target!=null&&target.id()==0?target.name():null;
        int n=plan.edits.size();
        if(n==0&&plan.blocked==0){Ui.toast(a,"关联未变化");return;}
        String action=unlink?"已解除":plan.moved==0?"已添加":"已变更";
        Runnable save=()->state.commit(plan.edits,name,false,action);
        if(!unlink&&name==null&&plan.moved==0&&plan.blocked==0&&plan.warning==null&&a.page().adding!=null){
            save.run();return;
        }
        var col=body();
        String title=unlink?"解除 "+n+" 项手动关联":(name!=null?"新建并关联到":"关联到")+"「"+target.name()+"」";
        String stats=unlink?"将移除 "+n+" 项手动关联":"新增 "+(n-plan.moved)+" 项 · 改绑 "+plan.moved+" 项";
        if(plan.same>0)stats+=" · 不变 "+plan.same+" 项";
        if(plan.blocked>0)stats+=" · 不可关联 "+plan.blocked+" 项";
        col.addView(ui.text(stats,14,ui.ink,true));
        if(plan.warning!=null)note(col,plan.warning);
        note(col,"已有图片标注和 XMP 保留。"+(unlink?"同名匹配仍可能生效。":""));
        ListView list=new ListView(a);
        list.setAdapter(new ArrayAdapter<>(a,android.R.layout.simple_list_item_1,plan.details));
        col.addView(list,new LinearLayout.LayoutParams(MATCH_PARENT,Math.min(dp(65*Math.min(5,plan.details.size())),listHeight())));
        var builder=new GalleryDialogBuilder(a,unlink);
        builder.setTitle(title).setView(col).setNegativeButton("取消",null);
        if(n>0)builder.setPositiveButton((unlink?"解除 ":"确认变更 ")+n+" 项",(d,w)->save.run());
        if(!plan.clean.isEmpty()&&plan.moved>0&&plan.warning==null&&selectionCanRemain())
            builder.setNeutralButton("只新增 "+plan.clean.size()+" 项",(d,w)->state.commit(plan.clean,name,false,"已添加"));
        show(builder);
    }
    private boolean selectionCanRemain(){return !state.page.selected.isEmpty();}
}
