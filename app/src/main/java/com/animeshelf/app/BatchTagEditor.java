package com.animeshelf.app;
import android.app.*;
import android.database.Cursor;
import android.text.InputType;
import android.widget.*;
import java.util.*;

public final class BatchTagEditor {
    public static Map<Long,Integer> counts(AppDatabase db,List<Long> ids){
        Map<Long,Integer> counts=new LinkedHashMap<>();
        for(int start=0;start<ids.size();start+=240){List<String> args=new ArrayList<>(),marks=new ArrayList<>();for(long id:ids.subList(start,Math.min(ids.size(),start+240))){args.add(""+id);marks.add("?");}
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT tag_id,COUNT(*) FROM media_tags WHERE media_id IN("+String.join(",",marks)+") GROUP BY tag_id",args.toArray(new String[0]))){while(q.moveToNext())counts.merge(q.getLong(0),q.getInt(1),Integer::sum);}
        }return counts;
    }
    static String canonical(AppDatabase db,String name){
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT name FROM tags WHERE name=?"
                +" UNION ALL SELECT t.name FROM tag_aliases a JOIN tags t ON t.id=a.tag_id WHERE a.alias=? LIMIT 1",
                new String[]{name,name})){if(q.moveToFirst())return q.getString(0);}return name;
    }
    static LinkedHashSet<String> parse(AppDatabase db,String text)throws Exception{
        LinkedHashSet<String> raw=new LinkedHashSet<>(),out=new LinkedHashSet<>();for(String line:text.split("\\r?\\n")){String tag=line.trim();if(!tag.isEmpty()){if(tag.length()>4096)throw new IllegalArgumentException("标签内容过长");raw.add(tag);}}for(String tag:raw)out.add(canonical(db,tag));return out;
    }
    static EditText input(Activity a,LinearLayout body,String title){
        body.addView(Ui.muted(a,title));EditText value=new EditText(a);value.setTextColor(a.getColor(R.color.text));value.setHint("每行一个标签");value.setMinLines(2);value.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);body.addView(value);return value;
    }
    private static String describe(AppDatabase db,List<Long> ids){
        Map<Long,Integer> summary=counts(db,ids);
        if(summary.isEmpty())return "当前标签（拥有此标签的图片数 / 已选图片数）\n这些图片还没有标签\n";
        List<Long> visible=new ArrayList<>(40);
        for(long tag:summary.keySet()){
            visible.add(tag);
            if(visible.size()==40)break;
        }
        String[] args=visible.stream().map(String::valueOf).toArray(String[]::new);
        Map<Long,String> names=new HashMap<>();
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT id,name FROM tags WHERE id IN("
                +BulkMetadataEdit.marks(args.length)+")",args)){
            while(rows.moveToNext())names.put(rows.getLong(0),rows.getString(1));
        }
        StringBuilder description=new StringBuilder("当前标签（拥有此标签的图片数 / 已选图片数）\n");
        for(long tag:visible){
            String name=names.get(tag);
            if(name!=null)description.append(name).append("  ").append(summary.get(tag)).append(" / ").append(ids.size()).append('\n');
        }
        if(summary.size()>visible.size())description.append("另有 ").append(summary.size()-visible.size()).append(" 个标签\n");
        return description.toString();
    }

    private record Plan(Set<String> add,Set<String> remove) {}

    private static Plan preview(AppDatabase db,String adds,String removes)throws Exception{
        Set<String> add=parse(db,adds),remove=parse(db,removes);
        Set<String> both=new LinkedHashSet<>(add);
        both.retainAll(remove);
        if(!both.isEmpty())throw new IllegalArgumentException("同一标签不能同时添加和移除："+both);
        if(add.isEmpty()&&remove.isEmpty())throw new IllegalArgumentException("请填写要添加或移除的标签");
        return new Plan(add,remove);
    }

    public static void show(Activity a,List<Long> selection,Runnable refresh){
        List<Long> ids=new ArrayList<>(new LinkedHashSet<>(selection));if(ids.isEmpty())return;AppDatabase db=AppDatabase.get(a);
        TaskUi.loadRead(a,"读取当前标签",()->describe(db,ids),summary->{
            ScrollView scroll=new ScrollView(a);LinearLayout body=new LinearLayout(a);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(Ui.dp(a,20),Ui.dp(a,12),Ui.dp(a,20),Ui.dp(a,8));scroll.addView(body);
            body.addView(Ui.muted(a,summary));
            EditText adds=input(a,body,"添加到全部所选图片"),removes=input(a,body,"从全部所选图片移除");body.addView(Ui.muted(a,"未填写的标签保持原样。已有标签可以按标签组查找；也可以直接输入新标签。"));
            AlertDialog dialog=new GalleryDialogBuilder(a).setTitle("批量标签 · "+ids.size()+" 张").setView(scroll).setPositiveButton("预览更改",null).setNeutralButton("选择已有标签",null).setNegativeButton("取消",null).create();
            dialog.setOnShowListener(ignored->{
                dialog.getButton(-3).setOnClickListener(v->TagPicker.choose(a,name->{if(adds.length()>0)adds.append("\n");adds.append(name);}));
                dialog.getButton(-1).setOnClickListener(v->{
                    String addText=adds.getText().toString(),removeText=removes.getText().toString();
                    TaskUi.loadRead(a,"准备批量标签预览",()->preview(db,addText,removeText),plan->{
                    if(!dialog.isShowing())return;
                    Set<String> add=plan.add(),remove=plan.remove();
                    String preview="将处理 "+ids.size()+" 张图片\n\n添加："+String.join("、",add)+"\n移除："+String.join("、",remove)+"\n\n其他标签、评分和收藏保持原样。";
                    Ui.confirm(a,"批量标签预览",preview,()->{dialog.dismiss();TaskUi.result(a,"批量编辑标签",p->{
                        LibraryOps ops=new LibraryOps(a);List<Long> addIds=new ArrayList<>(),removeIds=new ArrayList<>();for(String name:add)addIds.add(ops.resolveTag(name));
                        for(String name:remove)try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id FROM tags WHERE name=?",new String[]{name})){if(q.moveToFirst())removeIds.add(q.getLong(0));}
                        try{synchronized(SidecarManager.LOCK){BulkMetadataEdit.tags(db,ids,addIds,removeIds,p);}return "标签已存入图库 · "+ids.size()+" 张";}finally{MetadataQueue.changed(a);}
                    },message->{if(refresh!=null)refresh.run();Ui.toast(a,message);});});
                    });
                });
            });dialog.show();
        });
    }
}
