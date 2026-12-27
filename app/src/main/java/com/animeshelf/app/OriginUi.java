package com.animeshelf.app;

import android.app.*;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import org.json.*;
import static com.animeshelf.app.OriginRules.*;

/** Explicit user actions only. The list and viewer bind paths never access this class. */
final class OriginUi {
    static final ExecutorService io=TaskUi.serial("OriginActions");
    static boolean live(Activity a){return !a.isFinishing()&&!a.isDestroyed();}
    static <T> void async(Activity a,Callable<T> task,Consumer<T> render){
        io.execute(()->{
            try{
                T result=task.call();
                a.runOnUiThread(()->{if(live(a))render.accept(result);});
            }catch(Exception e){
                a.runOnUiThread(()->{if(live(a))Ui.toast(a,a.getString(
                        e instanceof IllegalArgumentException?R.string.origin_invalid:R.string.origin_failed));});
            }
        });
    }

    static String clues(Activity a,OriginRules config,Result result){
        if(result==null||result.state()==MANUAL)return "";
        String[] labels=a.getResources().getStringArray(R.array.origin_clues);
        List<String> types=List.of("folder","rule","host","name","path","copy","previous");
        List<String> lines=new ArrayList<>();
        for(String clue:result.evidence().split(",")){
            int colon=clue.indexOf(':');
            if(colon<=0)continue;
            if(clue.startsWith("file/")){
                lines.add(a.getString(R.string.origin_filename_rule,config.label(a,clue.substring(colon+1)),
                        clue.substring(5,colon)));
                continue;
            }
            int i=types.indexOf(clue.substring(0,colon));
            if(i>=0)lines.add(labels[i]+" · "+config.label(a,clue.substring(colon+1)));
        }
        return String.join("\n",lines);
    }
    static String summary(Activity a,OriginRules config,Result result){
        if(result==null)return config.label(a,UNKNOWN);
        if(result.state()==AUTO)return a.getString(R.string.origin_auto,config.label(a,result.platform()));
        if(result.state()==CONFLICT)return a.getString(R.string.origin_conflict);
        if(result.state()==HINT){
            String first=result.evidence().split(",")[0];
            return a.getString(R.string.origin_hint,config.label(a,first.substring(first.indexOf(':')+1)));
        }
        return config.label(a,result.platform());
    }

    private record Detail(OriginStore store,OriginRules config,OriginStore.Row row){}
    static void detail(Activity a,AlertDialog dialog,LinearLayout card,long id){
        TextView line=Ui.muted(a,"");
        line.setTag("originDetail");
        line.setMinHeight(Ui.dp(a,48));
        line.setGravity(android.view.Gravity.CENTER_VERTICAL);
        line.setTextColor(a.getColor(R.color.dialog_action));
        line.setVisibility(View.GONE);
        card.addView(line);
        update(a,dialog,id,line);
    }
    private static void update(Activity a,AlertDialog dialog,long id,TextView line){
        Object request=new Object();
        line.setTag(R.id.origin_request,request);
        BooleanSupplier active=()->dialog.isShowing()&&line.getTag(R.id.origin_request)==request
                &&(!(a instanceof ViewerActivity v)||v.viewing(id));
        async(a,()->{
            OriginStore store=new OriginStore(AppDatabase.get(a));
            OriginStore.Row row=store.get(id);
            return row==null||!row.available()?null:new Detail(store,store.config(),row);
        },info->{
            if(!active.getAsBoolean()||info==null)return;
            bind(a,dialog,line,info,info.row.current());
            if(info.row.current()==null&&MediaMetadataMerger.isValidSha256(info.row.hash())){
                async(a,()->info.store.duplicateHint(info.row),key->{
                    if(key!=null&&active.getAsBoolean())bind(a,dialog,line,info,new Result(null,HINT,"copy:"+key));
                });
            }
        });
    }
    private static void bind(Activity a,AlertDialog dialog,TextView line,Detail info,Result result){
        line.setVisibility(View.VISIBLE);
        line.setText(a.getString(R.string.origin_line,a.getString(R.string.origin_label),summary(a,info.config,result)));
        if(a.getIntent().getBooleanExtra("readOnlyReview",false)||a instanceof ViewerActivity v&&v.readOnly()){
            line.setTextColor(a.getColor(R.color.text));
            return;
        }
        line.setOnClickListener(v->choose(a,info.store,info.config,result,(config,key)->{
            if(!dialog.isShowing())return;
            async(a,()->info.store.manual(config,List.of(info.row),key),n->{
                if(dialog.isShowing())update(a,dialog,info.row.id(),line);
                if(a instanceof GalleryActivity gallery)gallery.originChanged();
            });
        }));
    }

    private static void choose(Activity a,OriginStore store,OriginRules config,Result current,
                               BiConsumer<OriginRules,String> selected){
        List<String> keys=config.keys(false);
        String clue=clues(a,config,current);
        String preferred=null;
        if(!clue.isEmpty()&&current.state()!=CONFLICT){
            preferred=current.platform();
            if(preferred==null)preferred=current.evidence().split(",")[0].split(":")[1];
            if(keys.remove(preferred))keys.add(0,preferred);
        }
        List<String> labels=new ArrayList<>();
        for(String key:keys){
            String name=config.label(a,key);
            if(key.equals(UNKNOWN))name=a.getString(R.string.origin_unknown);
            else if(key.equals(preferred))name=a.getString(R.string.origin_confirm,name);
            labels.add(name);
        }
        labels.add(a.getString(R.string.origin_reset));
        labels.add(a.getString(R.string.origin_new));
        AlertDialog.Builder builder=new GalleryDialogBuilder(a).setTitle(R.string.origin_set);
        if(!clue.isEmpty()){
            LinearLayout header=TagUi.column(a);
            int pad=Ui.dp(a,20);
            header.setPadding(pad,pad,pad,0);
            header.addView(Ui.title(a,a.getString(R.string.origin_evidence),17));
            header.addView(Ui.muted(a,clue));
            builder.setCustomTitle(header);
        }
        builder.setItems(labels.toArray(new String[0]),(d,i)->{
            if(i>keys.size())OriginSettings.name(a,store,config,null,selected);
            else selected.accept(config,i==keys.size()?null:keys.get(i));
        }).setNegativeButton(android.R.string.cancel,null).show();
    }

    static void batch(Activity a,List<Long> ids,LibraryQuery scope,Runnable changed){
        long epoch=FileJobs.epoch(a);
        StackUi.withScope(a,ids,scope,expanded->{
            async(a,()->{
                Set<Long> combined=new LinkedHashSet<>(ids);
                combined.addAll(expanded);
                Set<Long> effective=new HashSet<>(expanded);
                OriginStore store=new OriginStore(AppDatabase.get(a));
                if(store.epoch!=epoch)throw new IllegalStateException();
                List<OriginStore.Row> rows=store.rows(new ArrayList<>(combined));
                int videos=0,protectedCount=0;
                Map<String,Integer> manualCounts=new HashMap<>();
                List<OriginStore.Row> available=new ArrayList<>();
                for(var row:rows){
                    if(!effective.contains(row.id())&&row.available())continue;
                    if(row.video())videos++;
                    else if(row.available()){
                        available.add(row);
                        if(row.locked()){
                            protectedCount++;
                            manualCounts.merge(row.known()?row.current().platform():UNKNOWN,1,Integer::sum);
                        }
                    }
                }
                return new Selection(store,store.config(),available,protectedCount,manualCounts,videos,combined.size()-videos-available.size());
            },selection->{
                if(selection.rows.isEmpty()){Ui.toast(a,a.getString(R.string.origin_nop));return;}
                choose(a,selection.store,selection.config,null,(config,key)->{
                    String value=key==null?a.getString(R.string.origin_reset):config.label(a,key);
                    new GalleryDialogBuilder(a).setTitle(R.string.origin_set)
                            .setMessage(a.getString(R.string.origin_change,selection.rows.size(),value,
                                    selection.protectedCount-selection.manualCounts.getOrDefault(key,0),
                                    selection.videos,selection.unavailable))
                            .setNegativeButton(android.R.string.cancel,null)
                            .setPositiveButton(android.R.string.ok,(dialog,w)->async(a,()->{
                                ShuffleGrant.require(a,ids);
                                return selection.store.manual(config,selection.rows,key);
                            },n->{
                                Ui.toast(a,a.getString(R.string.origin_saved,n));
                                BaseGalleryActivity.clearSubmittedSelection(a,ids);
                                if(n>0&&ids instanceof ShuffleGrant&&changed!=null)changed.run();
                                else if(n>0&&"smart".equals(scope.mode)&&changed!=null)
                                    refreshIfAffected(a,scope,changed);
                            })).show();
                });
            });
        });
    }
    static void refreshIfAffected(Activity a,LibraryQuery scope,Runnable changed){
        LibraryQuery query=LibraryQuery.parse(scope.json());
        async(a,()->query.where(AppDatabase.get(a)).where.contains("media_origin"),affected->{
            if(affected)changed.run();
        });
    }
    private record Selection(OriginStore store,OriginRules config,List<OriginStore.Row> rows,
                             int protectedCount,Map<String,Integer> manualCounts,int videos,int unavailable){}

    static void pick(Activity a,AppDatabase db,String value,BooleanSupplier active,Consumer<String> done,Consumer<Dialog> watch){
        async(a,()->OriginStore.config(db.getReadableDatabase()),config->{
            if(!active.getAsBoolean())return;
            List<String> keys=config.keys(true);
            Set<String> selected=new LinkedHashSet<>();
            if(!value.isEmpty())selected.addAll(OriginStore.keys(value));
            String[] labels=new String[keys.size()];
            boolean[] checked=new boolean[keys.size()];
            for(int i=0;i<keys.size();i++){
                labels[i]=config.label(a,keys.get(i));
                checked[i]=selected.contains(keys.get(i));
            }
            AlertDialog dialog=new GalleryDialogBuilder(a).setTitle(R.string.origin_choose)
                    .setMultiChoiceItems(labels,checked,(d,i,on)->{if(on)selected.add(keys.get(i));else selected.remove(keys.get(i));})
                    .setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).show();
            watch.accept(dialog);
            dialog.getButton(-1).setOnClickListener(v->{
                if(selected.isEmpty()){Ui.toast(a,a.getString(R.string.origin_empty));return;}
                if(active.getAsBoolean())done.accept(new JSONArray(selected).toString());
                dialog.dismiss();
            });
        });
    }
    static String names(Activity a,AppDatabase db,String value){
        if(value.isEmpty())return "";
        OriginRules cfg=OriginStore.config(db.getReadableDatabase());
        List<String> labels=new ArrayList<>();
        try{for(String key:OriginStore.keys(value))labels.add(cfg.label(a,key));}
        catch(IllegalArgumentException malformed){return a.getString(R.string.origin_missing);}
        return String.join(" · ",labels);
    }
}
