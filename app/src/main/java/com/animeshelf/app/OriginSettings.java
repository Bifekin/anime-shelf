package com.animeshelf.app;

import android.app.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import org.json.*;

import static com.animeshelf.app.OriginUi.*;

/** A single, on-demand settings sheet. Only explicit confirmation dispatches an apply pass. */
final class OriginSettings {
    private final Activity a;
    private final OriginStore store;
    private final LinearLayout body;
    private final AlertDialog sheet;
    private OriginRules config;
    private boolean advanced;
    private static final List<String> TYPES=List.of("folder","prefix","word","glob");

    static void open(Activity a){
        async(a,()->new OriginStore(AppDatabase.get(a)),store->new OriginSettings(a,store).show());
    }
    private OriginSettings(Activity a,OriginStore store){
        this.a=a;
        this.store=store;
        body=TagUi.column(a);
        int pad=Ui.dp(a,16);
        body.setPadding(pad,0,pad,pad);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(body);
        sheet=new GalleryDialogBuilder(a).setTitle(R.string.origin_title).setView(scroll)
                .setNegativeButton(R.string.common_close,null).create();
    }
    private void show(){
        sheet.show();
        refresh();
    }
    private void button(String title,Runnable click){
        Button b=Ui.dialogActionButton(a,title);
        b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        b.setMinHeight(Ui.dp(a,48));
        b.setSingleLine(false);
        b.setOnClickListener(v->click.run());
        body.addView(b,new LinearLayout.LayoutParams(-1,-2));
    }
    private void toggle(int title,boolean checked,String key){
        Switch sw=new Switch(a);
        sw.setText(title);
        sw.setTextColor(a.getColor(R.color.text));
        sw.setMinHeight(Ui.dp(a,52));
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((v,on)->{
            sw.setEnabled(false);
            change(o->o.put(key,on));
        });
        body.addView(sw);
    }
    private interface Edit {void change(JSONObject cfg) throws JSONException;}
    private void change(Edit edit){
        OriginRules before=config;
        async(a,()->{
            try{
                JSONObject o=new JSONObject(before.json);
                edit.change(o);
                store.save(before,o);
                return true;
            }catch(Exception failed){return false;}
        },ok->{
            if(!ok)Ui.toast(a,a.getString(R.string.origin_failed));
            refresh();
        });
    }
    private void refresh(){
        async(a,()->{
            OriginRules rules=store.config();
            return new State(rules,OriginHistory.resume(store,rules));
        },this::render);
    }
    private record State(OriginRules rules,OriginHistory interrupted){}
    private void render(State state){
        if(!sheet.isShowing())return;
        config=state.rules;
        body.removeAllViews();
        toggle(R.string.origin_switch,config.enabled,"enabled");
        body.addView(Ui.muted(a,a.getString(R.string.origin_note)));
        button(a.getString(R.string.origin_add_rule),this::addRule);
        for(int i=0;i<config.rules.size();i++){
            int index=i;
            var rule=config.rules.get(i);
            String type=a.getResources().getStringArray(R.array.origin_rule_types)[TYPES.indexOf(rule.type())];
            String pattern="folder".equals(rule.type())?SmartValues.folderLabel(rule.value()):rule.value();
            String title=type+" · "+pattern+(rule.children()?" / …":"")+" → "+config.label(a,rule.key());
            if(!rule.automatic())title+=" · "+a.getString(R.string.origin_hint,config.label(a,rule.key()));
            String label=title;
            button(label,()->new GalleryDialogBuilder(a,true).setTitle(label).setNegativeButton(android.R.string.cancel,null)
                    .setPositiveButton(R.string.origin_remove,(d,w)->change(o->o.getJSONArray("rules").remove(index))).show());
        }
        button(a.getString(R.string.origin_history),()->{
            if(!config.enabled){Ui.toast(a,a.getString(R.string.origin_inactive));return;}
            new GalleryDialogBuilder(a).setTitle(R.string.origin_history)
                    .setItems(R.array.origin_scope,(d,which)->{
                        if(which==0)folder((path,children)->preview(path,children,false));
                        else preview("",true,which==2);
                    }).setNegativeButton(android.R.string.cancel,null).show();
        });
        if(state.interrupted!=null&&config.enabled)
            button(a.getString(R.string.origin_resume),()->run(state.interrupted,true,null,null));
        button(a.getString(R.string.origin_advanced)+(advanced?" ▴":" ▾"),()->{advanced=!advanced;render(state);});
        if(advanced){
            toggle(R.string.origin_prefix_auto,config.prefixAuto,"prefixAuto");
            body.addView(Ui.title(a,a.getString(R.string.origin_platforms),15));
            for(String key:config.custom.keySet()){
                String name=config.label(a,key);
                button(config.disabled.contains(key)?name+" · "+a.getString(R.string.origin_missing):name,()->manage(key));
            }
            button(a.getString(R.string.origin_new),()->name(a,store,config,null,(c,k)->refresh()));
        }
    }
    static void name(Activity a,OriginStore store,OriginRules before,String key,BiConsumer<OriginRules,String> done){
        Ui.input(a,a.getString(key==null?R.string.origin_new:R.string.origin_rename),a.getString(R.string.origin_name),
                key==null?"":before.label(a,key),input->async(a,()->{
                    String name=input.trim();
                    if(name.isEmpty()||name.length()>48)throw new IllegalArgumentException();
                    for(String existing:before.keys(true))if(!existing.equals(key)&&before.label(a,existing).equalsIgnoreCase(name))
                        throw new IllegalArgumentException();
                    String id=key==null?"custom_"+UUID.randomUUID().toString().replace("-",""):key;
                    JSONObject o=new JSONObject(before.json);
                    JSONObject custom=o.optJSONObject("custom");
                    if(custom==null)custom=new JSONObject();
                    o.put("custom",custom.put(id,name));
                    store.save(before,o);
                    return id;
                },id->async(a,store::config,config->done.accept(config,id))));
    }
    private void manage(String key){
        boolean disabled=config.disabled.contains(key);
        String[] actions={a.getString(R.string.origin_rename),a.getString(disabled?R.string.origin_enable:R.string.origin_disable),
                a.getString(R.string.origin_remove)};
        new GalleryDialogBuilder(a).setTitle(config.label(a,key)).setItems(actions,(d,i)->{
            if(i==0)name(a,store,config,key,(c,k)->refresh());
            else if(i==1)change(o->{
                JSONObject flags=o.optJSONObject("disabled");
                if(flags==null)flags=new JSONObject();
                o.put("disabled",flags.put(key,!disabled));
            });
            else async(a,()->store.references(key,config),count->{
                AlertDialog.Builder confirm=new GalleryDialogBuilder(a,count==0).setTitle(config.label(a,key))
                        .setMessage(a.getString(R.string.origin_references,count)).setNegativeButton(android.R.string.cancel,null);
                if(count==0)confirm.setPositiveButton(R.string.origin_remove,(v,w)->change(o->{
                    o.getJSONObject("custom").remove(key);
                    if(o.has("disabled"))o.getJSONObject("disabled").remove(key);
                }));
                confirm.show();
            });
        }).show();
    }
    private void folder(BiConsumer<String,Boolean> selected){
        async(a,()->new ImageSearchScopePicker(store.db,true),picker->{
            if(!sheet.isShowing())return;
            picker.show(a,new LibraryQuery(),(scope,label)->{
                CheckBox nested=new CheckBox(a);
                nested.setText(R.string.origin_children);
                nested.setChecked(true);
                new GalleryDialogBuilder(a).setTitle(SmartValues.folderLabel(scope.folder)).setView(nested)
                        .setPositiveButton(android.R.string.ok,(d,i)->selected.accept(scope.folder,nested.isChecked()))
                        .setNegativeButton(android.R.string.cancel,null).show();
            });
        });
    }

    private void addRule(){
        new GalleryDialogBuilder(a).setTitle(R.string.origin_add_rule).setItems(R.array.origin_rule_types,(d,type)->{
            if(type==0)folder((key,children)->target("folder",key,children));
            else Ui.input(a,a.getResources().getStringArray(R.array.origin_rule_types)[type],
                    a.getString(R.string.origin_pattern),"",value->target(TYPES.get(type),value,false));
        }).show();
    }
    private void target(String type,String value,boolean children){
        LinearLayout content=TagUi.column(a);
        List<String> keys=config.keys(false);
        keys.remove(OriginRules.UNKNOWN);
        List<String> labels=new ArrayList<>();
        for(String key:keys)labels.add(config.label(a,key));
        SearchStyle ui = new SearchStyle(a);
        content.setPadding(ui.side,ui.dp(8),ui.side,0);
        RuleChoice platform = RuleChoice.catalog(ui,a.getString(R.string.origin_choose),
                labels.toArray(new String[0]));
        content.addView(platform,new LinearLayout.LayoutParams(-1,-2));
        CheckBox automatic=new CheckBox(a);
        automatic.setChecked(type.equals("folder")||type.equals("prefix"));
        automatic.setText(R.string.origin_direct);
        content.addView(automatic);
        String title=type.equals("folder")?SmartValues.folderLabel(value):value;
        AlertDialog dialog = new GalleryDialogBuilder(a).setTitle(title).setView(content)
                .setPositiveButton(a.getString(R.string.origin_sample,OriginStore.PAGE),(d,i)->{
                    String key=keys.get(platform.getSelectedItemPosition());
                    OriginRules before=config;
                    boolean direct=automatic.isChecked();
                    async(a,()->{
                        OriginRules.Rule rule=new OriginRules.Rule(type,value,key,children,direct);
                        JSONObject cfg=new JSONObject(before.json);
                        JSONArray rules=cfg.optJSONArray("rules");
                        if(rules==null)rules=new JSONArray();
                        cfg.put("rules",rules.put(rule.json()));
                        OriginRules draft=new OriginRules(cfg.toString());
                        var history=new OriginHistory(store,before,type.equals("folder")?value:"",children,true);
                        return new Proposal(history,draft,cfg);
                    },draft->run(draft.task,false,draft.rules,()->async(a,()->{
                        store.save(before,draft.data);
                        return true;
                    },ok->refresh())));
                }).setNegativeButton(android.R.string.cancel,null).show();
        ui.dialog(dialog);
    }
    private record Proposal(OriginHistory task,OriginRules rules,JSONObject data){}

    private void preview(String path,boolean children,boolean recheck){
        OriginRules snapshot=config;
        async(a,()->new OriginHistory(store,snapshot,path,children,recheck),
                history->run(history,false,null,null));
    }

    private void run(OriginHistory task,boolean apply,OriginRules draft,Runnable save){
        if(!sheet.isShowing())return;
        if(OriginHistory.running.get()){Ui.toast(a,a.getString(R.string.origin_busy));return;}
        AtomicBoolean cancelled=new AtomicBoolean();
        AlertDialog progress=new GalleryDialogBuilder(a)
                .setTitle(apply?R.string.origin_history:R.string.origin_preview)
                .setMessage(a.getString(R.string.origin_working,0))
                .setNegativeButton(apply?R.string.origin_stop:android.R.string.cancel,(d,w)->cancelled.set(true)).create();
        progress.setOnCancelListener(d->cancelled.set(true));
        progress.setCanceledOnTouchOutside(false);
        progress.show();
        // Pause heavy work when the user switches windows or returns to browsing.
        AtomicBoolean background=new AtomicBoolean();
        progress.getWindow().getDecorView().getViewTreeObserver()
                .addOnWindowFocusChangeListener(focused->background.set(!focused));
        task.background=background::get;
        OriginHistory.worker.execute(()->{
            boolean success;
            try{
                task.run(apply,draft,()->cancelled.get()||a.isDestroyed()||a.isFinishing(),count->{
                    if(count%200==0)a.runOnUiThread(()->{
                        if(live(a)&&progress.isShowing())progress.setMessage(a.getString(R.string.origin_working,count));
                    });
                });
                success=true;
            }catch(Exception failure){success=false;}
            boolean complete=success;
            a.runOnUiThread(()->{
                if(!live(a))return;
                progress.dismiss();
                if(!sheet.isShowing())return;
                if(!complete||cancelled.get()){
                    Ui.toast(a,a.getString(complete?R.string.origin_paused:R.string.origin_failed));
                    refresh();
                    return;
                }
                if(apply){
                    Ui.toast(a,a.getString(R.string.origin_saved,task.written));
                    refresh();
                    return;
                }
                ScrollView scroll=new ScrollView(a);
                LinearLayout results=TagUi.column(a);
                int padding=Ui.dp(a,20);
                results.setPadding(padding,padding,padding,0);
                results.addView(Ui.muted(a,a.getString(R.string.origin_summary,task.processed,
                        task.automatic,task.manual,task.conflicts,task.hints,task.unmatched,task.skipped,task.kept)));
                for(var change:task.sample){
                    var row=change.before();
                    String title=row.name()+" · "+summary(a,config,change.after());
                    results.addView(SettingsUi.row(a,title,clues(a,config,change.after()),()->
                            async(a,()->{
                                store.check(task.rules);
                                if(!row.equals(store.get(row.id())))throw new IllegalStateException();
                                return store.db.getMedia(row.id());
                            },item->{
                                if(item!=null&&!item.hidden&&sheet.isShowing())
                                    StackConflictWorkbenchDialog.preview(a,item);
                            })));
                }
                scroll.addView(results);
                AlertDialog.Builder confirm=new GalleryDialogBuilder(a).setTitle(draft==null?
                        a.getString(R.string.origin_preview):a.getString(R.string.origin_sample,OriginStore.PAGE))
                        .setView(scroll).setNegativeButton(android.R.string.cancel,null);
                if(save!=null)confirm.setPositiveButton(R.string.origin_save_rule,(d,w)->save.run());
                else if(task.automatic+task.hints+task.conflicts>0)
                    confirm.setPositiveButton(R.string.origin_apply,(d,w)->run(task,true,null,null));
                confirm.show();
            });
        });
    }
}
