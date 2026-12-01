package com.animeshelf.app;

import android.app.*;
import android.graphics.Paint;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.LongConsumer;

/** Editing fixed members never applies image tags or materializes dynamic suggestions. */
final class TagGroupEditor {
    final Activity activity;final TagGroups store;final long id;final LongConsumer saved;
    final Set<Long> selected=new LinkedHashSet<>();final List<Models.Tag> tags;
    final AlertDialog dialog;final EditText name;final SeekBar recent,frequent;final TextView count;
    final ListView list;final TagChipAdapter adapter;boolean saving;
    static void open(Activity a,long group,LongConsumer saved){TaskUi.load(a,"读取标签组",()->new Data(AppDatabase.get(a),group),data->new TagGroupEditor(a,group,data,saved).show());}
    static final class Data {
        final TagGroups.Group group;final List<Models.Tag> tags;final Set<Long> selected=new LinkedHashSet<>();
        Data(AppDatabase db,long id){TagGroups data=new TagGroups(db);group=id>0?data.get(id):null;if(id>0&&group==null)throw new IllegalArgumentException("标签组已不存在");tags=data.tags(TagGroups.ALL,"",0);if(id>0)for(Models.Tag tag:data.tags(id,"",0))selected.add(tag.id);}
    }
    TagGroupEditor(Activity a,long id,Data data,LongConsumer saved){
        activity=a;store=new TagGroups(AppDatabase.get(a));this.id=id;this.saved=saved;tags=data.tags;selected.addAll(data.selected);
        LinearLayout body=TagUi.column(a);body.setPadding(Ui.dp(a,16),Ui.dp(a,4),Ui.dp(a,16),Ui.dp(a,4));
        name=TagUi.field(a,"组名称");name.setText(data.group==null?"":data.group.name);body.addView(name);
        recent=slider(body,"最近标签数量",data.group==null?0:data.group.recentCount);
        frequent=slider(body,"最常使用标签数量",data.group==null?0:data.group.frequentCount);
        count=Ui.muted(a,"");count.setPadding(0,Ui.dp(a,6),0,Ui.dp(a,4));body.addView(count);
        list=new ListView(a){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int heightDp=getResources().getConfiguration().screenHeightDp;
                int limit=Ui.dp(a,Math.max(88,Math.min(420,heightDp-390)));
                if(MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED)
                    limit=Math.min(limit,MeasureSpec.getSize(heightSpec));
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };list.setDivider(null);list.setFastScrollEnabled(true);adapter=new TagChipAdapter(a,key->{if(saving)return;if(!selected.remove(key))selected.add(key);render();});list.setAdapter(adapter);
        adapter.compactFlow=true;
        body.addView(list,new LinearLayout.LayoutParams(-1,ViewGroup.LayoutParams.WRAP_CONTENT));
        list.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(r-l!=or-ol)render();});
        dialog=new AlertDialog.Builder(a).setTitle(id==0?"创建新组":"编辑此组").setView(body).setPositiveButton("保存",null).setNegativeButton("取消",null).create();
        render();
    }
    SeekBar slider(LinearLayout body,String title,int value){
        TextView label=Ui.muted(activity,"");label.setPadding(0,Ui.dp(activity,8),0,0);body.addView(label);SeekBar bar=new SeekBar(activity);bar.setMax(50);bar.setProgress(value);bar.setContentDescription(title);body.addView(bar,new LinearLayout.LayoutParams(-1,Ui.dp(activity,36)));
        label.setText(title+"："+value);bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}public void onProgressChanged(SeekBar b,int n,boolean user){label.setText(title+"："+n);}});return bar;
    }
    void render(){
        List<TagChipAdapter.Chip> chips=new ArrayList<>();for(Models.Tag tag:tags)chips.add(new TagChipAdapter.Chip(tag.id,tag.name,selected.contains(tag.id)));
        List<TagChipAdapter.Row> rows=new ArrayList<>();Paint p=new Paint(3);p.setTypeface(TagChipStyle.TYPEFACE);p.setTextSize(TagChipAdapter.COMPACT_TEXT_SIZE*activity.getResources().getDisplayMetrics().scaledDensity);int width=Math.max(Ui.dp(activity,100),(list.getWidth()>0?list.getWidth()-Ui.dp(activity,18):Math.min(activity.getResources().getDisplayMetrics().widthPixels-Ui.dp(activity,96),Ui.dp(activity,456))));
        TagChipAdapter.section(rows,"全部标签",chips,width,p,Ui.dp(activity,16),Ui.dp(activity,6));adapter.items(rows);count.setText("固定标签："+selected.size());
    }
    void show(){dialog.show();if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);dialog.getButton(-1).setOnClickListener(v->commit());}
    void commit(){
        if(saving)return;String value=name.getText().toString().trim();if(value.isEmpty()){name.setError("请输入组名称");return;}Set<Long> fixed=new LinkedHashSet<>(selected);int r=recent.getProgress(),f=frequent.getProgress();saving=true;enable(false);
        TaskUi.worker.execute(()->{try{long result=store.saveDefinition(id,value,fixed,r,f);activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed()){dialog.dismiss();saved.accept(result);}});}catch(Exception error){activity.runOnUiThread(()->{if(!activity.isFinishing()&&!activity.isDestroyed()){saving=false;enable(true);name.setError(SidecarManager.message(error));}});}});
    }
    void enable(boolean enabled){name.setEnabled(enabled);recent.setEnabled(enabled);frequent.setEnabled(enabled);dialog.getButton(-1).setEnabled(enabled);dialog.getButton(-2).setEnabled(enabled);dialog.setCancelable(enabled);}
}
