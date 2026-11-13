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
    record Row(String label,int category,Integer wd,Integer pixai) {
        int peak(){return Math.max(wd==null?0:wd,pixai==null?0:pixai);}
    }
    record Comparison(boolean wd,boolean pixai,List<Row> rows) {}

    static Comparison read(Context context,long id)throws IOException{
        AppDatabase db=AppDatabase.get(context);
        Map<String,Row> rows=new LinkedHashMap<>();
        boolean wd=read(context,db,id,AssistEngine.WD,rows);
        boolean pixai=read(context,db,id,AssistEngine.PIXAI,rows);
        List<Row> sorted=new ArrayList<>(rows.values());
        sorted.sort(Comparator.comparingInt(Row::category).thenComparing(Comparator.comparingInt(Row::peak).reversed())
                .thenComparing(Row::label,String.CASE_INSENSITIVE_ORDER));
        return new Comparison(wd,pixai,sorted);
    }

    private static boolean read(Context context,AppDatabase db,long id,AssistEngine engine,Map<String,Row> rows)throws IOException{
        byte[] raw=AssistStore.unpack(new AssistStore(db,engine).cachedScore(id),engine.outputs);
        if(raw==null)return false;
        List<AssistRank.Feature> vocabulary=AssistRank.load(context,engine);
        for(AssistRank.Prediction prediction:AssistRank.predictions(engine,vocabulary,raw)){
            AssistRank.Feature feature=prediction.feature();
            String key=feature.key();
            if("character:kinomoto_sakura".equals(key))key="character:sakura_kinomoto";
            Row previous=rows.get(key);
            Integer wd=previous==null?null:previous.wd(),pixai=previous==null?null:previous.pixai();
            if(engine==AssistEngine.WD)wd=Math.max(wd==null?0:wd,prediction.score());
            else pixai=Math.max(pixai==null?0:pixai,prediction.score());
            int category=AssistRank.role(feature)?1:AssistRank.artist(feature)?2:AssistRank.ratingCandidate(feature)?3:0;
            rows.put(key,new Row(feature.label,category,wd,pixai));
        }
        return true;
    }

    static void show(Activity activity,LinearLayout body,Comparison comparison){
        body.removeAllViews();
        if(!comparison.wd()&&!comparison.pixai()){
            body.addView(cell(activity,"无模型识别数据",false,Gravity.START));
            return;
        }
        if(comparison.rows().isEmpty()){
            body.addView(cell(activity,"无达到推荐门槛的标签",false,Gravity.START));
        }
        body.addView(row(activity,"标签",comparison.wd()?"WD ViT v3":"WD ViT v3\n无数据",
                comparison.pixai()?"PixAI":"PixAI\n无数据",true));
        int category=-1;
        String[] groups={"普通标签","角色候选","画师候选","分级候选"};
        for(Row entry:comparison.rows()){
            if(category!=entry.category()){
                category=entry.category();
                SettingsUi.divider(body);
                body.addView(cell(activity,groups[category],true,Gravity.START));
            }
            body.addView(row(activity,entry.label(),percent(entry.wd()),percent(entry.pixai()),false));
        }
    }

    private static String percent(Integer score){return score==null?"":Math.round(score*100f/255)+"%";}
    private static LinearLayout row(Activity activity,String label,String wd,String pixai,boolean heading){
        LinearLayout row=new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(cell(activity,label,heading,Gravity.START),new LinearLayout.LayoutParams(0,-2,2));
        row.addView(cell(activity,wd,heading,Gravity.CENTER),new LinearLayout.LayoutParams(0,-2,1));
        row.addView(cell(activity,pixai,heading,Gravity.CENTER),new LinearLayout.LayoutParams(0,-2,1));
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
