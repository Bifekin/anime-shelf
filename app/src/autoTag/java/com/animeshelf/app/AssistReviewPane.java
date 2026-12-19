package com.animeshelf.app;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.IntConsumer;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.AssistRank.Row;
import static com.animeshelf.app.AssistCheckSelection.*;

/** Both detailed and sequential reviews share one flat grid, one set of selection rules. */
final class AssistReviewPane {
    final AssistWorkflow flow;
    final AssistActivity a;
    final AssistImageSheet sheet;
    final SharedPreferences prefs;
    final TextView context,empty;
    private final ImageButton menu;
    private final boolean quick;
    private boolean opened,attached;
    boolean loading;
    int version;
    AssistSelectionIndex index;
    Row row;
    AssistWorkflow.Target target;
    AssistCheckSelection check;
    private Button primary;
    private TextView filter;
    private boolean rating,unmapped;
    private String stage;

    AssistReviewPane(AssistWorkflow flow,AssistDialogs.Navigator nav,AssistImageSheet preview){
        this.flow=flow;a=flow.a;quick=flow.active();
        prefs=a.getSharedPreferences("assist",0);
        opened=preview!=null;
        sheet=opened?preview:new AssistImageSheet(a,"核对标签",List.of(),new LinkedHashSet<>(),id->{}).browseProgress();
        sheet.navigation=nav;
        sheet.thumbnails.selectable(true);
        sheet.pane=this;
        nav.closed=flow::closed;
        LinearLayout header=(LinearLayout)sheet.heading.getParent();
        menu=ToolbarIcons.button(a,"moreHorizontal","核对选项",this::options);
        if(sheet.reviewButton!=null)header.removeView(sheet.reviewButton);
        header.addView(menu,1);
        context=Ui.muted(a,"");
        context.setTextSize(12);
        context.setPadding(0,dp(4),0,0);
        sheet.body.addView(context,0);
        empty=Ui.muted(a,"");
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0,dp(14),0,dp(14));
        empty.setVisibility(View.GONE);
        sheet.body.addView(empty,sheet.body.indexOfChild(sheet.grid));
        sheet.more.setVisibility(View.GONE);
        sheet.count.setTextSize(12);
        sheet.count.setPadding(0,0,0,dp(6));
        sheet.actions.setPadding(0,dp(6),0,0);
        if(quick){
            int columns=Math.min(6,Math.max(3,a.getResources().getConfiguration().screenWidthDp/152));
            ((androidx.recyclerview.widget.GridLayoutManager)sheet.grid.getLayoutManager()).setSpanCount(columns);
            sheet.dialog.setCanceledOnTouchOutside(false);
        }
    }
    private int dp(int v){return Ui.dp(a,v);}
    boolean fullScreen(){return quick;}
    void fit(){
        Window w=sheet.dialog.getWindow();
        if(w==null)return;
        if(!attached){
            // The alert's custom panel wraps its content. Attach the single weighted layout
            // directly to the window so filtering never moves the confirmation row.
            if(sheet.body.getParent() instanceof ViewGroup parent)parent.removeView(sheet.body);
            sheet.body.setBackgroundColor(a.getColor(R.color.surface));
            sheet.body.setFitsSystemWindows(true);
            w.setContentView(sheet.body,new ViewGroup.LayoutParams(-1,-1));
            attached=true;
        }
        w.setLayout(Math.min(dp(920),dp(a.getResources().getConfiguration().screenWidthDp)),ViewGroup.LayoutParams.MATCH_PARENT);
    }
    void startLoading(String group){
        sheet.heading.setText(a.getString(R.string.assist_quick_group,group));
        context.setVisibility(View.GONE);
        loading("正在准备图片…");
        sheet.show(sheet.navigation);
        opened=true;
    }
    void remember(){
        if(check==null||loading)return;
        var first=sheet.grid.anchor();
        if(first!=null){check.anchor=first.id();check.offset=first.offset();}
    }
    void loading(String text){
        version++;
        loading=true;
        menu.setEnabled(false);
        sheet.grid.setVisibility(View.INVISIBLE);
        sheet.grid.hideProgress();
        sheet.quickRow.setVisibility(View.GONE);
        sheet.actions.removeAllViews();
        sheet.count.setText(text);
        empty.setVisibility(View.GONE);
    }
    void failed(String error){
        sheet.actions.removeAllViews();
        sheet.count.setText(a.getString(R.string.assist_read_error,error));
        action("重试",true,flow::retry);
        if(quick)action("跳过",false,()->flow.move(1,false));
    }
    void bind(Row row,AssistWorkflow.Target target,AssistStore.ReviewImages result,AssistCheckSelection edit){
        version++;loading=false;menu.setEnabled(true);
        this.row=row;this.target=target;this.check=edit;this.index=a.index();
        stage=AssistRank.rowKey(target.id(),row.feature);
        rating=AssistRank.ratingCandidate(row.feature);
        unmapped=target.id()==0&&!rating;
        sheet.checked=edit.selected;
        sheet.existing=new HashSet<>(result.tagged());
        sheet.images.clear();sheet.images.addAll(result.eligible());

        String label=target.label();
        if(quick){
            context.setVisibility(View.VISIBLE);
            var route=flow.memory.open;
            context.setText(a.getString(R.string.assist_quick_step,route.group,route.at+1,route.keys.size()));
        }else context.setVisibility(View.GONE);
        String title=label+(unmapped?" · 尚未关联":quick?"":" · 核对标签");
        if(unmapped&&row.feature!=null){
            String translated=translation();
            if(!translated.isEmpty()&&!translated.equals(label))title=label+"  "+translated+" · 尚未关联";
        }
        sheet.heading.setText(title);
        sheet.heading.setContentDescription(title);
        sheet.copyTitle(label);
        sheet.editInViewer(id->flow.review.openReviewViewer(sheet,flow.review.reviewKey(stage,label),label,id));
        sheet.more.setVisibility(View.GONE);
        sheet.more.setOnClickListener(null);
        if(!unmapped)flow.review.loadRemaining(sheet,row,target.id(),row.feature==null?null:row.feature.key());
        sheet.quickActions.removeAllViews();
        sheet.quickActions.setVisibility(View.VISIBLE);
        sheet.quickRow.setVisibility(View.VISIBLE);
        quickButton("全选",()->{check.all(sheet.thumbnails.items(),true);refreshChecks();});
        quickButton("清空",()->{check.all(sheet.thumbnails.items(),false);refreshChecks();});
        if(!rating&&hasScores()){
            TextView high=quickButton("高置信",()->{
                check.high(sheet.thumbnails.items(),row,threshold());
                refreshChecks();
            });
            high.setContentDescription("按当前显示范围选取置信度至少 "+threshold()+"%，长按更改");
            high.setOnLongClickListener(v->{choosePercent("单项高置信阈值",threshold(),p->{
                prefs.edit().putInt("singleConfidence",p).apply();
                high.setContentDescription("按当前显示范围选取置信度至少 "+p+"%，长按更改");
                Ui.toast(a,"高置信阈值已设为 "+p+"%");
            });return true;});
        }
        filter=quickButton("筛选",this::filters);
        sheet.actions.removeAllViews();
        primary=null;
        if(quick){
            Button previous=action("上一个",false,()->flow.move(-1,false));
            previous.setEnabled(!flow.memory.open.history.isEmpty());
            previous.setAlpha(previous.isEnabled()?1:.45f);
            action("跳过",false,()->flow.move(1,false));
        }
        if(unmapped){
            action("关联已有",false,this::associate);
            action("新建标签",true,this::create);
        }else{
            if(!quick){
                action("不符合",false,this::correction);
                if(target.id()==row.tag){
                    Button ignore=action("忽略标签",false,()->{});
                    ignore.setOnClickListener(v->flow.review.ignoreMenu(row,rating,v,sheet.dialog::dismiss));
                }
            }
            primary=action(quick?"确认并继续":"加入本批",true,()->flow.confirm(this));
        }
        order();
        check.sample(sheet.images,row);
        render(true,check.anchor,check.offset);
        if(!opened){opened=true;sheet.show(sheet.navigation);}
        else sheet.sizeGrid();
    }

    Integer rawScore(long id){
        if(!flow.state.showConfidence||rating||row==null)return null;
        int score=row.scores.rawScore(id);
        return score<0?null:score;
    }
    private int threshold(){return prefs.getInt("singleConfidence",80);}
    private boolean hasScores(){
        for(int i=0;i<row.scores.size();i++)if(row.scores.rawAt(i)>=0)return true;
        return false;
    }
    private String translation(){
        String[] words=flow.state.translations;
        int id=row.feature==null?-1:row.feature.id;
        return words!=null&&id>=0&&id<words.length&&words[id]!=null?words[id]:"";
    }
    private TextView quickButton(String text,Runnable fn){
        TextView button=new TextView(a);button.setText(text);button.setFocusable(true);
        button.setOnClickListener(v->fn.run());ActionStyle.choice(button,false);
        sheet.quickActions.addView(button,new LinearLayout.LayoutParams(-2,-2));
        return button;
    }
    private Button action(String text,boolean accent,Runnable fn){
        Button button=AssistDialogs.button(a,text);
        if(accent)ActionStyle.primary(button);
        else ActionStyle.compactSize(button,0,34);
        int bound=version;
        button.setOnClickListener(v->{
            if(bound==version&&(!loading||text.equals("重试")||text.equals("跳过")))fn.run();
        });
        sheet.actions.addView(button,new LinearLayout.LayoutParams(-2,-2));
        return button;
    }
    private void order(){
        if(check.order==LIBRARY||rating)sheet.images.sort(Comparator.comparingInt(m->index.position(m.id)));
        else index.sort(sheet.images,row,check.order==LOW_FIRST);
    }
    private void render(boolean reorder,long anchor,int offset){
        List<MediaItem> visible=new ArrayList<>();
        int position=-1;
        for(MediaItem image:sheet.images){
            if(image.id==anchor)position=visible.size();
            if(check.matches(image,row,sheet.existing))visible.add(image);
        }
        if(reorder)sheet.thumbnails.replace(visible);else sheet.thumbnails.show(visible);
        if(!visible.isEmpty()){
            int to=position<0?0:Math.min(position,visible.size()-1);
            ((androidx.recyclerview.widget.GridLayoutManager)sheet.grid.getLayoutManager())
                    .scrollToPositionWithOffset(to,position<0?0:offset);
        }
        sheet.grid.setVisibility(visible.isEmpty()?View.GONE:View.VISIBLE);
        if(visible.isEmpty())sheet.grid.hideProgress();
        if(quick)empty.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));
        empty.setVisibility(visible.isEmpty()?View.VISIBLE:View.GONE);
        empty.setText(check.hasFilter()?"没有符合条件的图片 · 清除筛选":"暂无可核对的图片");
        empty.setOnClickListener(check.hasFilter()?v->clear():null);
        if(opened&&!quick)sheet.sizeGrid();
        ActionStyle.choice(filter,check.hasFilter());
        filter.setText(check.hasFilter()?(check.sample>0?"抽查":check.below>0?"低于 "+check.below+"%":
                check.filter==UNTAGGED?"仅未标":check.filter==SELECTED?"仅已选":"仅未选"):"筛选");
        filter.setContentDescription("筛选");
        count();
    }
    private void refresh(boolean reorder){
        remember();
        if(reorder)order();
        render(reorder,check.anchor,check.offset);
    }
    private void refreshChecks(){
        if(check.filter==SELECTED||check.filter==UNSELECTED)refresh(false);
        sheet.thumbnails.checksChanged();
        count();
    }
    void count(){
        if(check==null||loading)return;
        int n=check.selected.size(),display=sheet.thumbnails.getItemCount();
        String text="已选 "+n+" / "+sheet.images.size()+" 张";
        if(check.hasFilter())text+=" · 当前显示 "+display+" 张";
        else if(!quick)text+=" · 点按勾选，长按看大图";
        if(!sheet.existing.isEmpty())text+="\n已有标签的图片会保留原有标注";
        sheet.count.setText(text);
        if(primary!=null){
            boolean remove=n==0&&flow.state.staged.containsKey(stage);
            boolean compact=a.getResources().getConfiguration().screenWidthDp<370
                    ||a.getResources().getConfiguration().fontScale>1.15f;
            primary.setText(remove?"移出本批":!quick?"加入本批":compact?"确认并继续":"确认 "+n+" 张并继续");
            primary.setContentDescription(remove?"移出本批":"确认本项已选 "+n+" 张"+(quick?"并继续":""));
        }
    }
    void toggle(int position,long id){
        if(loading)return;
        check.toggle(id,!check.selected.contains(id));
        if(check.filter==SELECTED||check.filter==UNSELECTED){
            var first=sheet.grid.anchor();
            sheet.thumbnails.hide(position);
            if(first!=null)sheet.grid.restore(first,first.position()-(position<first.position()?1:0));
            if(sheet.thumbnails.getItemCount()==0)refresh(false);
        }else sheet.thumbnails.checkChanged(position);
        count();
    }
    void viewer(Collection<Long> selected){
        check.viewer(selected,sheet.images);refreshChecks();
    }
    void append(AssistStore.ReviewImages page,boolean hasMore,AssistThumbnailGrid.Anchor anchor){
        sheet.existing.addAll(page.tagged());
        sheet.more.setVisibility(hasMore?View.VISIBLE:View.GONE);
        Set<Long> known=new HashSet<>();
        for(MediaItem m:sheet.images)known.add(m.id);
        List<MediaItem> added=new ArrayList<>();
        for(MediaItem m:page.eligible())if(known.add(m.id)){
            sheet.images.add(m);check.extras.add(m.id);
            if(check.matches(m,row,sheet.existing))added.add(m);
        }
        sheet.thumbnails.append(added);
        if(!added.isEmpty()){
            sheet.grid.setVisibility(View.VISIBLE);empty.setVisibility(View.GONE);
        }
        count();sheet.sizeGrid();
        if(anchor!=null)sheet.grid.restore(anchor,anchor.position());
    }

    private void clear(){
        check.filter=ALL;check.sample=check.below=0;refresh(false);
    }
    private static void link(Menu menu,String label,Runnable fn){
        menu.add(label).setOnMenuItemClickListener(i->{fn.run();return true;});
    }
    private void filters(){
        PopupMenu popup=new PopupMenu(a,filter);
        Menu m=popup.getMenu();
        String[] states={"全部图片","仅已选","仅未选","仅未标"};
        for(int i=0;i<states.length;i++){
            int mode=i;
            m.add(states[i]).setCheckable(true).setChecked(check.filter==mode)
                    .setOnMenuItemClickListener(item->{check.filter=mode;refresh(false);return true;});
        }
        if(!rating&&hasScores()){
            for(int p:new int[]{0,80,90})link(m,p==0?"全部置信度":"低于 "+p+"%",()->{check.below=p;check.sample=0;refresh(false);});
            link(m,"自定义低分范围",()->choosePercent("低于此置信度",check.below==0?80:check.below,p->{
                check.below=p;check.sample=0;refresh(false);
            }));
            link(m,check.sample==0?"抽查 · 低分与最多 12 张高分":"抽查 · 换一批",()->{
                check.below=0;check.sample++;check.sample(sheet.images,row);refresh(false);
            });
        }
        link(m,"清除筛选",this::clear);
        popup.show();
    }
    private void choosePercent(String title,int percent,IntConsumer action){
        EditText input=TagUi.field(a,"1–100");
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(percent));
        input.selectAll();
        LinearLayout body=TagUi.column(a);
        body.setPadding(dp(20),0,dp(20),0);
        body.addView(input);
        AlertDialog form=new GalleryDialogBuilder(a).setTitle(title+"（%）").setView(body)
                .setNegativeButton("取消",null).setPositiveButton("确定",null).create();
        sheet.navigation.push(form);
        form.getButton(-1).setOnClickListener(v->{
            int p;
            try{p=Integer.parseInt(input.getText().toString());}catch(NumberFormatException e){p=0;}
            if(p<1||p>100){input.setError("请输入 1 到 100 的整数");return;}
            form.dismiss();action.accept(p);
        });
    }
    private void options(){
        if(loading)return;
        PopupMenu popup=new PopupMenu(a,menu);
        Menu m=popup.getMenu();
        if(!rating&&hasScores()){
            String[] order={"置信度由低到高","置信度由高到低","图库原顺序"};
            for(int i=0;i<order.length;i++){
                int sort=i;
                m.add(order[i]).setCheckable(true).setChecked(sort==check.order).setOnMenuItemClickListener(item->{
                    check.order=sort;
                    prefs.edit().putInt(quick?"quickOrder":"detailOrder",sort).apply();
                    refresh(true);return true;
                });
            }
            link(m,"高置信阈值 · "+threshold()+"%",()->choosePercent("高置信阈值",threshold(),
                    p->prefs.edit().putInt("singleConfidence",p).apply()));
        }
        if(check.canUndo())link(m,"撤销上次选择",()->{check.undo();refreshChecks();});
        link(m,"恢复模型默认",()->{check.reset(sheet.images,row);refreshChecks();});
        if(!rating&&!unmapped)link(m,"同叠补图 · 仅本次选区",this::stacks);
        if(quick||unmapped)link(m,"标记不符合",this::correction);
        if(!check.excluded.isEmpty())link(m,"把手动排除的图片记为不符合",this::rejectManual);
        if((quick||unmapped)&&row.tag==target.id())link(m,"忽略标签",()->flow.review.ignoreMenu(row,rating,menu,sheet.dialog::dismiss));
        popup.show();
    }
    private Row destination(){
        return target.id()==row.tag?row:new Row(target.id(),row.feature,target.label());
    }
    private List<MediaItem> manuallyRemoved(){
        List<MediaItem> manual=new ArrayList<>();
        for(MediaItem m:sheet.images)if(check.excluded.contains(m.id))manual.add(m);
        return manual;
    }
    private void rejectManual(){
        List<MediaItem> manual=manuallyRemoved();
        if(manual.isEmpty()){Ui.toast(a,"没有可标记的手动排除项");return;}
        flow.review.reject(destination(),manual,sheet);
    }
    private void correction(){
        List<MediaItem> manual=manuallyRemoved();
        Runnable choose=()->flow.review.rejectCandidate(destination(),new ArrayList<>(sheet.images),sheet.navigation);
        if(manual.isEmpty()){choose.run();return;}
        new GalleryDialogBuilder(a).setTitle("标记不符合").setItems(new String[]{
                "仅手动排除的 "+manual.size()+" 张","另选不符合图片"},(d,w)->{
            if(w==0)rejectManual();else choose.run();
        }).show();
    }
    private void stacks(){
        if(!a.requireRecommendations())return;
        int request=version;
        var store=a.currentStore();
        var selection=index;
        var original=row;
        var tag=target.id();
        Set<Long> excluded=Set.copyOf(check.excluded);
        a.read(()->AssistStackSuggestions.load(store,selection,original,tag,excluded),result->{
            if(!valid(request))return;
            if(result.eligible().isEmpty()){Ui.toast(a,"本次选区内没有可补选的同叠图片");return;}
            var builder=new GalleryDialogBuilder(a).setTitle("同叠补图 · 仅本次选区")
                    .setMessage(result.stacks()+" 叠另有 "+result.eligible().size()+" 张未推荐。逐张补选时默认不勾选。"
                        +(result.majority().isEmpty()?"":"\n达到 80% 的 "+result.majorityStacks()+" 叠可补选 "+result.majority().size()+" 张。")
                        +(result.conflicts()>0?"\n已跳过 "+result.conflicts()+" 张冲突图片。":""))
                    .setNegativeButton("取消",null)
                    .setPositiveButton("逐张补选",(d,w)->{
                        if(!valid(request))return;
                        AssistImageSheet manual=flow.review.sheet("同叠补图 · 逐张选择",result.eligible(),new LinkedHashSet<>());
                        manual.action("补选",()->{
                            if(valid(request))supplement(manual.picked());
                        }).show(sheet.navigation);
                    });
            if(!result.majority().isEmpty())builder.setNeutralButton("补选 "+result.majority().size()+" 张",
                    (d,w)->{if(valid(request))supplement(result.majority());});
            builder.show();
        });
    }
    private void supplement(List<MediaItem> added){
        if(added.isEmpty())return;
        append(new AssistStore.ReviewImages(added,Set.of()),sheet.more.getVisibility()==View.VISIBLE,sheet.grid.anchor());
        check.supplement(added);refreshChecks();
        Ui.toast(a,"已补选 "+added.size()+" 张，可在核对选项中撤销");
    }
    private boolean valid(int request){return request==version&&a.alive()&&sheet.navigation.active()&&index==a.index();}
    private void associate(){
        int request=version;
        flow.review.chooseExisting(AssistRank.artist(row.feature),sheet.navigation,(dialog,tag)->{
            if(!valid(request))return;
            var store=a.currentStore();String feature=row.feature.key();
            a.work(()->{store.link(feature,tag.id);return tag;},saved->{
                if(!valid(request))return;
                dialog.dismiss();flow.linked(new AssistWorkflow.Target(saved.id,saved.name));
            });
        });
    }
    private void create(){
        int request=version;
        var store=a.currentStore();
        a.read(()->new TagGroups(store.library).groups(),groups->{
            if(!valid(request))return;
            LinearLayout body=TagUi.column(a);
            body.setPadding(dp(18),0,dp(18),dp(4));
            EditText input=TagUi.field(a,"标签名称");input.setText(row.title);body.addView(input);
            SearchWrap names=new SearchWrap(a);body.addView(names);
            for(String text:new LinkedHashSet<>(List.of(row.feature.label,translation()))){
                if(text.isBlank())continue;
                Button b=AssistDialogs.button(a,text);ActionStyle.choice(b,false);
                b.setOnClickListener(v->input.setText(text));names.addView(b);
            }
            long[] group={0};
            if(!groups.isEmpty()){
                Button choose=AssistDialogs.button(a,"标签组 · 默认");
                choose.setOnClickListener(v->AssistDialogs.search(a,sheet.navigation,"选择标签组",null,
                        groups,g->g.name,g->{sheet.navigation.back();group[0]=g.id;choose.setText(a.getString(R.string.assist_selected_group,g.name));}));
                body.addView(choose);
            }
            body.addView(Ui.muted(a,"保存后立即建立标签和映射。图片标注需另行应用。"));
            AlertDialog form=new GalleryDialogBuilder(a).setTitle("新建标签").setView(body)
                    .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
            sheet.navigation.push(form);
            form.getButton(-1).setOnClickListener(v->{
                String name=input.getText().toString().trim();
                if(name.isEmpty()){input.setError("请输入标签名称");return;}
                a.read(()->TagDraft.load(store.library,List.of()).names.get(name),id->{
                    if(!valid(request))return;
                    Runnable save=()->saveTag(form,name,group[0],id,request);
                    if(id==null)save.run();
                    else new GalleryDialogBuilder(a).setTitle("已有同名标签")
                            .setMessage("关联到已有的「"+name+"」？").setNegativeButton("取消",null)
                            .setPositiveButton("关联已有",(d,w)->save.run()).show();
                });
            });
        });
    }
    private void saveTag(AlertDialog form,String name,long group,Long approved,int request){
        var store=a.currentStore();String feature=row.feature.key();
        a.work(()->{
            var db=store.db();db.beginTransactionNonExclusive();
            try{
                if(!Objects.equals(approved,TagDraft.load(store.library,List.of()).names.get(name)))
                    throw new IllegalStateException("标签已变化，请重新选择");
                var created=store.createLinkedTag(feature,name);
                if(group>0&&created.created())new TagGroups(store.library).add(group,created.tag().id);
                db.setTransactionSuccessful();return created;
            }finally{db.endTransaction();}
        },created->{
            if(created.created())flow.state.createdTags.add(created.tag().id);
            if(!valid(request)){a.definitionChanged();return;}
            form.dismiss();flow.linked(new AssistWorkflow.Target(created.tag().id,created.tag().name));
        });
    }
}
