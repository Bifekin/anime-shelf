package com.animeshelf.app;

import android.graphics.Color;
import android.view.*;
import android.widget.*;
import java.util.*;
import static android.view.ViewGroup.LayoutParams.*;
import static com.animeshelf.app.PersonalCatalog.*;

/** Detail and sample previews exist only while the owning activity is in the foreground. */
final class PersonalDetail {
    final ScrollView view;
    private final PersonalActivity a;
    private final SearchStyle ui;
    private final Label label;
    private final PersonalCatalog catalog;
    private final String token;
    private final LinearLayout body;
    private final TextView status;
    private final List<ImageView> thumbs=new ArrayList<>();
    private MappingSamples samples;
    private volatile boolean closed;
    private volatile int generation;
    private int offset,initialPhoto;

    PersonalDetail(PersonalActivity a,Label label,PersonalCatalog catalog,String token){
        this.a=a;
        ui=a.ui;
        this.label=label;
        this.catalog=catalog;
        this.token=token;
        view=new ScrollView(a);
        body=TagUi.column(a);
        body.setPadding(ui.side,ui.dp(14),ui.side,ui.dp(22));
        view.addView(body);
        var head=ui.row();
        var name=ui.text(label.name(),18,ui.ink,true);
        Ui.themeText(name,Color.TRANSPARENT);
        name.setPadding(0,0,ui.dp(6),0);
        head.addView(name,weight());
        var toggle=a.button("",()->{});
        a.configure(toggle,label);head.addView(toggle);body.addView(head);
        status=caption("正在读取示例…");
    }

    private LinearLayout.LayoutParams weight(){return new LinearLayout.LayoutParams(0,WRAP_CONTENT,1);}
    private TextView caption(String text){
        var t=ui.text(text,13,ui.muted,false);
        Ui.themeText(t,Color.TRANSPARENT);
        t.setPadding(0,ui.dp(6),0,ui.dp(8));
        body.addView(t);return t;
    }
    private LinearLayout section(String title){
        ui.line(body,0);
        var row=ui.row();row.setPadding(0,ui.dp(10),0,ui.dp(4));
        var heading=ui.text(title,15,ui.ink,true);heading.setAccessibilityHeading(true);
        Ui.themeText(heading,Color.TRANSPARENT);
        row.addView(heading,weight());body.addView(row);return row;
    }

    void load(int priorY){
        var id=label.id();
        if(!label.restricted()){
            var levels=new SearchWrap(a);
            levels.setPadding(0,ui.dp(2),0,ui.dp(10));
            var caption=ui.text("推荐倾向",14,ui.ink,false);
            Ui.themeText(caption,Color.TRANSPARENT);
            levels.addView(caption);
            for(int i=0;i<LEVELS.length;i++){
                int mode=i;
                var b=a.button(LEVELS[i],()->a.save(Set.of(id),null,mode));
                a.choice(b,catalog.level(id)==i);
                b.setEnabled(catalog.config.containsKey(id)&&!label.ignored());
                levels.addView(b);
            }
            body.addView(levels);
        }
        var mapping=section("模型关联");
        mapping.addView(a.button("标签映射",a::mapping));
        var links=label.links();
        caption(links.isEmpty()?"暂无关联":String.join("、",links.subList(0,Math.min(3,links.size())))+
                (links.size()>3?" 等 "+links.size()+" 项":""));
        if(label.restricted()){status.setText("角色、画师和分级沿用各自的推荐规则");return;}
        TaskUi.interactionWorker.execute(()->{
            try{
                if(closed)return;
                Detail d=catalog.detail(id,()->closed);
                var first=first(d.refs().positive());
                var second=first(d.refs().negative());
                a.runOnUiThread(()->{
                    if(closed)return;
                    if(!catalog.current()){a.reload();return;}
                    render(d,first,second);
                    view.post(()->view.scrollTo(0,priorY));
                });
            }catch(Exception e){a.runOnUiThread(()->{if(!closed)failure();});}
        });
    }
    private List<Models.MediaItem> first(List<Long> ids){
        return ids.isEmpty()?List.of():catalog.page(ids.subList(0,Math.min(4,ids.size())),()->closed);
    }
    private void failure(){
        status.setText("示例已变化或无法读取");
        body.addView(a.button("重新读取",a::reload));
    }
    void saving(){status.setText("正在保存…");}

    private void render(Detail d,List<Models.MediaItem> first,List<Models.MediaItem> second){
        var refs=d.refs();
        boolean on=catalog.enabled(label.id());
        String state=label.ignored()?"已全局忽略，个性化推荐暂停":!on?"开启后将参考已确认的图片，不更改原有标注":
                refs.positive().size()>=2?"生效中 · 仅提供候选，应用后才添加标签":
                refs.limited()?"前 96 张中示例不足，更新标注后可重新取样":
                d.valid().size()>=2?"示例过于相似，请补充不同的已标注图片":
                d.confirmed()>0&&d.valid().isEmpty()?"暂无有效识别结果，请先识别已标注图片":"需要至少 2 张不同的有效示例";
        status.setText(state);
        var positives=section("已标注示例");
        if(!d.valid().isEmpty())positives.addView(a.button("查看全部",()->show("有效正例",d.valid())));
        caption("已确认 "+d.confirmed()+" 张 · 有效 "+d.valid().size()+" 张 · 参考 "+refs.positive().size()+" 张");
        strip(first,"实际参考正例",refs.positive());
        if(refs.limited())body.addView(a.button("重新取样",a::reload));
        var negatives=section("排除示例");
        if(!d.excluded().isEmpty())negatives.addView(a.button("管理排除",()->backfill(true)));
        caption(d.excluded().isEmpty()?"暂无排除记录，可正常推荐":
                "排除 "+d.excluded().size()+" 张 · 参考 "+refs.negative().size()+" 张");
        strip(second,"实际参考反例",refs.negative());
        if(token!=null&&!token.isEmpty()&&on&&!label.ignored()&&refs.positive().size()>=2){
            var batch=section("本批候选");
            var button=a.button("查看推荐图片",()->{});
            batch.addView(button);
            var note=caption("当前选区的个性化候选，含模型同时命中的图片。");
            button.setOnClickListener(v->{
                button.setEnabled(false);note.setText("正在读取本批候选…");
                TaskUi.recommendationWorker.execute(()->{
                    try{
                        if(closed)return;
                        var hits=catalog.hits(label.id(),token,()->closed);
                        a.runOnUiThread(()->{
                            if(closed)return;
                            if(!catalog.current()){a.reload();return;}
                            note.setText(a.getString(R.string.personal_batch_count,hits.size()));
                            if(!hits.isEmpty()){
                                button.setEnabled(true);
                                button.setOnClickListener(x->show("本批候选",hits));
                                show("本批候选",hits);
                            }
                        });
                    }catch(Exception e){
                        a.runOnUiThread(()->{if(!closed)note.setText("选区不可用，请从推荐页重新进入");});
                    }
                });
            });
        }
        section("单标签补注");
        caption("每图最多补充 "+AssistRank.PERSONAL_LIMIT+" 项。单独查找可另选范围，不限名额。");
        var commands=new SearchWrap(a);
        commands.addView(a.button("查找待补标图片",()->backfill(false)));
        body.addView(commands);
    }

    private void backfill(boolean exclusions){
        a.backfill(label.id(),exclusions);
    }
    private void strip(List<Models.MediaItem> examples,String title,List<Long> ids){
        if(examples.isEmpty())return;
        var line=ui.row();
        line.setPadding(0,0,0,ui.dp(12));
        int width=a.getResources().getConfiguration().screenWidthDp;
        int edge=ui.dp(Math.min(80,Math.max(32,(width-(ui.large?146:130))/4)));
        for(var item:examples){
            var image=new ImageView(a);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundColor(ui.tone);
            image.setContentDescription(title+"，"+item.name);
            image.setOnClickListener(v->show(title,ids,ids.indexOf(item.id)));
            var layout=new LinearLayout.LayoutParams(edge,edge);layout.setMarginEnd(ui.dp(4));
            line.addView(image,layout);
            ThumbnailLoader.get(a).load(item,image,edge);
            thumbs.add(image);
        }
        line.addView(a.button("查看参考",()->show(title,ids)));
        body.addView(line);
    }

    private void show(String title,List<Long> ids){
        show(title,ids,-1);
    }
    private void show(String title,List<Long> ids,int photo){
        if(ids.isEmpty()||samples!=null||closed)return;
        offset=0;
        initialPhoto=photo;
        samples=new MappingSamples(a,ui,label.name(),title.equals("本批候选")?"当前推荐选区 · 只读":"历史已标注与排除记录 · 只读",
                title,ids.size(),(p,stop)->{
                    var result=catalog.page(List.of(ids.get(p)),stop);
                    return result.isEmpty()?null:result.get(0);
                },()->more(ids),()->{generation++;samples=null;},a::reload);
        more(ids);
    }
    private void more(List<Long> ids){
        int ticket=++generation;
        int start=offset,end=Math.min(ids.size(),start+(start==0?24:128));
        TaskUi.interactionWorker.execute(()->{
            try{
                var page=catalog.page(ids.subList(start,end),()->ticket!=generation);
                if(page.size()!=end-start)throw new IllegalStateException();
                a.runOnUiThread(()->{
                    if(ticket!=generation||closed)return;
                    if(!catalog.current()){a.reload();return;}
                    offset=end;samples.append(page,Map.of(),offset<ids.size());
                    if(start==0&&initialPhoto>=0)samples.preview(initialPhoto);
                });
            }catch(Exception e){
                a.runOnUiThread(()->{if(ticket==generation&&!closed){a.notice("样图范围已变化，请重新查看");a.reload();}});
            }
        });
    }
    void close(){
        closed=true;
        generation++;
        if(samples!=null)samples.close();
        for(ImageView image:thumbs){ThumbnailLoader.get(a).cancel(image);image.setImageDrawable(null);}
        if(view.getParent() instanceof ViewGroup parent)parent.removeView(view);
    }
}
