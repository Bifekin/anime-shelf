package com.animeshelf.app;

import android.app.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Group shared model-feature mappings by their target library tag. */
final class AssistMappingManager {
    record Group(Models.Tag tag,List<String> features) {}
    private final Activity activity;
    private final AssistStore store;
    private final Runnable changed;
    private final AssistDialogs.Navigator navigation=new AssistDialogs.Navigator();
    private AssistMappingManager(Activity activity,AssistStore store,Runnable changed){this.activity=activity;this.store=store;this.changed=changed;}
    static void open(Activity activity,AssistStore store,Runnable changed){new AssistMappingManager(activity,store,changed).show();}
    static List<Group> groups(AssistStore store){
        Map<Long,Group> grouped=new LinkedHashMap<>();
        for(var mapping:store.mappings().entrySet()){
            Models.Tag tag=store.library.getTag(mapping.getValue());if(tag==null)continue;
            grouped.computeIfAbsent(tag.id,k->new Group(tag,new ArrayList<>())).features().add(mapping.getKey());
        }
        List<Group> result=new ArrayList<>(grouped.values());for(Group group:result)group.features().sort(String.CASE_INSENSITIVE_ORDER);
        result.sort(Comparator.comparing(group->group.tag().name,String.CASE_INSENSITIVE_ORDER));return result;
    }
    private static final class MappingRowHolder {
        final TextView tagView, featuresView;
        MappingRowHolder(TextView tagView, TextView featuresView){this.tagView=tagView;this.featuresView=featuresView;}
    }
    private final class MappingTableAdapter extends BaseAdapter {
        private List<Group> items=Collections.emptyList();
        void submit(List<Group> next){items=new ArrayList<>(next);notifyDataSetChanged();}
        @Override public int getCount(){return items.size();}
        @Override public String getItem(int position){
            Group g=items.get(position);
            return g.tag().name+" "+String.join("、",g.features());
        }
        @Override public long getItemId(int position){return items.get(position).tag().id;}
        @Override public View getView(int position,View recycled,ViewGroup parent){
            LinearLayout row;
            MappingRowHolder holder;
            if(recycled instanceof LinearLayout && recycled.getTag() instanceof MappingRowHolder){
                row=(LinearLayout)recycled;
                holder=(MappingRowHolder)recycled.getTag();
            }else{
                row=new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int padH=Ui.dp(activity,10),padV=Ui.dp(activity,10);
                TextView left=new TextView(activity);
                left.setTextColor(activity.getColor(R.color.text));
                left.setTextSize(14);
                left.setPadding(padH,padV,Ui.dp(activity,8),padV);
                View vDivider=new View(activity);
                vDivider.setBackgroundColor(activity.getColor(R.color.line));
                TextView right=new TextView(activity);
                right.setTextColor(activity.getColor(R.color.muted));
                right.setTextSize(13);
                right.setPadding(padH,padV,padH,padV);
                row.addView(left,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f));
                row.addView(vDivider,new LinearLayout.LayoutParams(Ui.dp(activity,1),ViewGroup.LayoutParams.MATCH_PARENT));
                row.addView(right,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1.8f));
                holder=new MappingRowHolder(left,right);
                row.setTag(holder);
            }
            Group group=items.get(position);
            holder.tagView.setText(group.tag().name);
            holder.featuresView.setText(String.join("、",group.features()));
            return row;
        }
    }
    private LinearLayout tableHeader(){
        LinearLayout header=new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(activity.getColor(R.color.surface2));
        int padH=Ui.dp(activity,10),padV=Ui.dp(activity,8);
        TextView left=new TextView(activity);
        left.setText("图库标签");
        left.setTextColor(activity.getColor(R.color.text));
        left.setTextSize(13);
        left.setTypeface(null,android.graphics.Typeface.BOLD);
        left.setPadding(padH,padV,Ui.dp(activity,8),padV);
        View vDivider=new View(activity);
        vDivider.setBackgroundColor(activity.getColor(R.color.line));
        TextView right=new TextView(activity);
        right.setText("模型特征（标签）");
        right.setTextColor(activity.getColor(R.color.text));
        right.setTextSize(13);
        right.setTypeface(null,android.graphics.Typeface.BOLD);
        right.setPadding(padH,padV,padH,padV);
        header.addView(left,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f));
        header.addView(vDivider,new LinearLayout.LayoutParams(Ui.dp(activity,1),ViewGroup.LayoutParams.MATCH_PARENT));
        header.addView(right,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1.8f));
        return header;
    }
    private void show(){
        TaskUi.load(activity,"读取标签映射",()->groups(store),groups->{
            LinearLayout body=TagUi.column(activity);body.setPadding(Ui.dp(activity,12),0,Ui.dp(activity,12),0);
            body.addView(Ui.muted(activity,"映射关系多对一，两种模型共用同名特征的映射；更改映射只影响后续推荐，已核对或保存的标注保留原标签。"));
            EditText search=TagUi.field(activity,"搜索模型标签或图库标签");body.addView(search);
            View topLine=new View(activity);topLine.setBackgroundColor(activity.getColor(R.color.line));
            body.addView(topLine,new LinearLayout.LayoutParams(-1,Ui.dp(activity,1)));
            body.addView(tableHeader(),new LinearLayout.LayoutParams(-1,-2));
            View headerLine=new View(activity);headerLine.setBackgroundColor(activity.getColor(R.color.line));
            body.addView(headerLine,new LinearLayout.LayoutParams(-1,Ui.dp(activity,1)));
            ListView list=new ListView(activity);list.setFastScrollEnabled(true);body.addView(list,new LinearLayout.LayoutParams(-1,Ui.dp(activity,Math.min(360,Math.max(160,activity.getResources().getConfiguration().screenHeightDp-300)))));
            if(!navigation.active())return;
            List<Group> visible=new ArrayList<>();
            MappingTableAdapter adapter=new MappingTableAdapter();
            list.setAdapter(adapter);
            AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("模型-图库标签映射").setView(body)
                    .setPositiveButton("新增映射",null).setNegativeButton("关闭",null).create();
            Runnable filter=()->{String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);visible.clear();
                for(Group group:groups)if((group.tag().name+" "+String.join(" ",group.features())).toLowerCase(Locale.ROOT).contains(query)){
                    visible.add(group);
                }
                adapter.submit(visible);AssistDialogs.fitList(activity,dialog,list,.82f);
            };
            search.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int st,int c,int a){}public void onTextChanged(CharSequence s,int st,int b,int c){filter.run();}public void afterTextChanged(android.text.Editable e){}});
            list.setOnItemClickListener((p,v,pos,id)->edit(visible.get(pos)));navigation.root(dialog);dialog.getButton(-1).setOnClickListener(v->pickFeature(null));filter.run();
        });
    }
    private void edit(Group group){
        Set<String> selected=new LinkedHashSet<>();String[] labels=group.features().stream().map(feature->feature+" → "+group.tag().name).toArray(String[]::new);
        LinearLayout body=TagUi.column(activity);body.setPadding(Ui.dp(activity,12),0,Ui.dp(activity,12),Ui.dp(activity,4));
        body.addView(Ui.muted(activity,"选择要更改或移除的模型标签，可上下滚动浏览。"));
        ListView list=new ListView(activity);list.setFastScrollEnabled(true);list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);list.setAdapter(new ArrayAdapter<>(activity,android.R.layout.simple_list_item_multiple_choice,labels));
        body.addView(list,new LinearLayout.LayoutParams(-1,0,1));list.setOnItemClickListener((p,v,pos,id)->{if(!selected.remove(group.features().get(pos)))selected.add(group.features().get(pos));});
        LinearLayout footer=new LinearLayout(activity);body.addView(footer);
        Button change=AssistDialogs.button(activity,"更改图库标签"),remove=AssistDialogs.button(activity,"移除所选映射"),add=AssistDialogs.button(activity,"添加模型标签");
        for(Button button:List.of(change,add,remove))footer.addView(button,new LinearLayout.LayoutParams(0,-2,1));
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(group.tag().name+" · 模型标签映射").setView(body).create();
        change.setOnClickListener(v->{if(selected.isEmpty()){Ui.toast(activity,"请先选择模型标签");return;}pickTag("为当前所选的模型标签更改图库标签，选择要映射的图库标签。",tag->save(new LinkedHashSet<>(selected),tag));});
        add.setOnClickListener(v->pickFeature(group.tag()));
        remove.setOnClickListener(v->{if(selected.isEmpty()){Ui.toast(activity,"请先选择模型标签");return;}
            AlertDialog confirmation=new AlertDialog.Builder(activity).setTitle("移除 "+selected.size()+" 项映射").setMessage("图库标签及已有图片标注会保留。")
                    .setNegativeButton("取消",null).setPositiveButton("确定",(d,w)->TaskUi.load(activity,"保存映射",()->{
                        var sql=store.db();sql.beginTransactionNonExclusive();try{for(String feature:selected)store.unmapFeature(feature);sql.setTransactionSuccessful();return true;}finally{sql.endTransaction();}
                    },done->{changed.run();show();})).create();navigation.push(confirmation);
        });
        navigation.push(dialog);AssistDialogs.fitList(activity,dialog,list,.82f);
    }
    private void pickFeature(Models.Tag target){
        TaskUi.load(activity,"读取模型标签",()->{
            Map<String,AssistRank.Feature> unique=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for(AssistEngine engine:AssistEngine.values())for(AssistRank.Feature feature:AssistRank.load(activity,engine))if(AssistRank.linkable(feature))unique.putIfAbsent(feature.key(),feature);
            return new ArrayList<>(unique.values());
        },features->AssistDialogs.search(activity,navigation,"选择模型标签",target==null?"选择需要关联到图库标签的模型标签。":"为当前图库标签增加模型标签映射，选择需要映射的模型标签。",features,feature->feature.label+" · "+feature.key(),feature->{
            if(target==null)pickTag("选择该模型标签要映射的图库标签。",tag->save(Set.of(feature.key()),tag));else save(Set.of(feature.key()),target);
        }));
    }
    private void pickTag(String hint,Consumer<Models.Tag> picked){
        TaskUi.load(activity,"读取图库标签",()->new ArrayList<>(TagDraft.load(store.library,List.of()).tags.values()),tags->{
            tags.removeIf(tag->AssistRank.reservedRating(tag.name));AssistDialogs.search(activity,navigation,"选择图库标签",hint,tags,tag->tag.name,picked);
        });
    }
    private void save(Set<String> features,Models.Tag target){
        TaskUi.load(activity,"保存标签映射",()->{
            var sql=store.db();sql.beginTransactionNonExclusive();try{for(String feature:features)store.link(feature,target.id);sql.setTransactionSuccessful();return true;}finally{sql.endTransaction();}
        },done->{changed.run();show();});
    }
}
