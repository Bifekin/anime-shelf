package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.*;

final class ModelRecommendationDetails {
    record Row(String label,int category,Map<AssistEngine,Integer> scores) {
        int peak(){return Collections.max(scores.values());}
        Integer score(AssistEngine engine){return scores.get(engine);}
    }
    record Comparison(Set<AssistEngine> cached,List<Row> rows) {}
    private static final String[] RAW_LEVELS={"普通（G）","敏感（S）","疑问（Q）","露骨（E）"};

    static Comparison read(Context context,long id)throws IOException{
        AppDatabase db=AppDatabase.get(context);
        Map<String,Row> rows=new LinkedHashMap<>();
        Set<AssistEngine> cached=EnumSet.noneOf(AssistEngine.class);
        for(AssistEngine engine:AssistEngine.values())if(read(context,db,id,engine,rows))cached.add(engine);
        List<Row> sorted=new ArrayList<>(rows.values());
        sorted.sort(Comparator.comparingInt(Row::category).thenComparing(Comparator.comparingInt(Row::peak).reversed())
                .thenComparing(Row::label,String.CASE_INSENSITIVE_ORDER));
        return new Comparison(cached,sorted);
    }

    private static boolean read(Context context,AppDatabase db,long id,AssistEngine engine,Map<String,Row> rows)throws IOException{
        byte[] raw=AssistStore.unpack(new AssistStore(db,engine).cachedScore(id),engine.outputs);
        if(raw==null)return false;
        List<AssistRank.Feature> vocabulary=AssistRank.load(context,engine);
        for(AssistRank.Prediction prediction:AssistRank.predictions(engine,vocabulary,raw)){
            AssistRank.Feature feature=prediction.feature();
            String key=feature.key();
            if("character:kinomoto_sakura".equals(key))key="character:sakura_kinomoto";
            int category=AssistRank.role(feature)?1:AssistRank.artist(feature)?2:AssistRank.ratingCandidate(feature)?3:0;
            add(rows,category+":"+key,feature.label,category,engine,prediction.score());
        }
        for(AssistRank.Feature feature:vocabulary)if(feature.category==9){
            int level=AssistRank.ratingIndex(feature.key);
            if(level>=0)add(rows,"raw:"+level,RAW_LEVELS[level],4,engine,AssistRank.value(raw,feature.id));
        }
        return true;
    }
    private static void add(Map<String,Row> rows,String key,String label,int category,AssistEngine engine,int score){
        rows.computeIfAbsent(key,unused->new Row(label,category,new EnumMap<>(AssistEngine.class)))
                .scores().merge(engine,score,Math::max);
    }

    static void show(Activity activity,LinearLayout body,Comparison comparison){
        body.removeAllViews();
        if(comparison.cached().isEmpty()){
            body.addView(cell(activity,"无模型识别数据",false,Gravity.START));
            return;
        }
        if(comparison.rows().stream().noneMatch(entry->entry.category()<4)){
            body.addView(cell(activity,"无达到推荐门槛的标签",false,Gravity.START));
        }
        List<AssistEngine> engines=Arrays.asList(AssistEngine.values());
        body.addView(row(activity,"标签",engines.stream().map(engine->engine.shortTitle()
                +(comparison.cached().contains(engine)?"":"\n无数据")).toArray(String[]::new),true));
        int category=-1;
        String[] groups={"普通标签","角色候选","画师候选","分级候选","模型原始内容分级（仅供参考）"};
        for(Row entry:comparison.rows()){
            if(category!=entry.category()){
                category=entry.category();
                SettingsUi.divider(body);
                body.addView(cell(activity,groups[category],true,Gravity.START));
            }
            body.addView(row(activity,entry.label(),engines.stream().map(engine->percent(entry.score(engine)))
                    .toArray(String[]::new),false));
        }
    }

    private static String percent(Integer score){return score==null?"":Math.round(score*100f/255)+"%";}
    private static LinearLayout row(Activity activity,String label,String[] scores,boolean heading){
        LinearLayout row=new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(cell(activity,label,heading,Gravity.START),new LinearLayout.LayoutParams(0,-2,2));
        for(String score:scores)row.addView(cell(activity,score,heading,Gravity.CENTER),new LinearLayout.LayoutParams(0,-2,1));
        return row;
    }
    private static TextView cell(Activity activity,String value,boolean heading,int gravity){
        TextView cell=new TextView(activity);
        cell.setText(value);cell.setTextColor(activity.getColor(heading?R.color.muted:R.color.text));
        cell.setTextSize(14);cell.setGravity(gravity);
        int h=Ui.dp(activity,4),v=Ui.dp(activity,6);
        cell.setPadding(h,v,h,v);
        if(heading)cell.setTypeface(null,Typeface.BOLD);
        return cell;
    }
}
