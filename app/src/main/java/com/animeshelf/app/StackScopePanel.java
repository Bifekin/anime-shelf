package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;

/** Draft only. A fresh, validated coverage result enables Apply for that exact draft. */
public final class StackScopePanel {
    private static final int ALL=0, INCLUDE=1, EXCLUDE=2, INLINE=4;
    private static final String STATE="stackScopePanel";
    private final Activity owner;
    private final SearchStyle ui;
    private final ImageSearchIndex index;
    private final Consumer<LibraryQuery> applied;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final RadioButton[] modes=new RadioButton[3];
    private final ArrayList<String> paths=new ArrayList<>();
    private int mode;
    private volatile int generation;
    private AlertDialog dialog,child;
    private LinearLayout details;
    private Button apply,choose;
    private TextView totals;
    private LinearLayout counts;
    private final TextView[] amounts=new TextView[3];
    private LinkedHashSet<String> picking;
    private boolean[] retaining;
    private String term="";
    private LibraryQuery checked;

    public StackScopePanel(Activity owner,ImageSearchIndex index,Consumer<LibraryQuery> applied){
        this.owner=owner;
        this.ui=new SearchStyle(owner);
        this.index=index;
        this.applied=applied;
    }

    public static String label(LibraryQuery query){
        List<String> keys=ImageScope.folders(query);
        if(keys.isEmpty())return "全库";
        boolean excluded=ImageScope.excluded(query);
        if(keys.size()>1)return (excluded?"排除 ":"指定 ")+keys.size()+" 个文件夹";
        String key=keys.get(0);
        String path=key.substring(key.indexOf('|')+1);
        String title=path.isEmpty()?SmartValues.folderLabel(key):path.substring(path.lastIndexOf('/')+1);
        return (excluded?"排除 ":"")+title;
    }

    public void save(Bundle out){
        if(dialog==null||!dialog.isShowing())return;
        Bundle state=new Bundle();
        state.putInt("mode",mode);
        state.putStringArrayList("paths",new ArrayList<>(paths));
        if(retaining!=null)state.putBooleanArray("retaining",retaining.clone());
        if(picking!=null){
            state.putStringArrayList("picks",new ArrayList<>(picking));
            EditText filter=child==null?null:child.findViewById(android.R.id.edit);
            state.putString("term",filter==null?term:filter.getText().toString());
        }
        out.putBundle(STATE,state);
    }

    public void restore(Bundle saved){
        Bundle state=saved==null?null:saved.getBundle(STATE);
        if(state==null)return;
        close();
        mode=state.getInt("mode");
        paths.clear();
        paths.addAll(state.getStringArrayList("paths"));
        open();
        if(state.containsKey("retaining")){
            retaining=state.getBooleanArray("retaining");
            allPaths();
        }else if(state.containsKey("picks")){
            term=state.getString("term","");
            pick(new LinkedHashSet<>(state.getStringArrayList("picks")));
        }
    }

    public void close(){
        ++generation;
        main.removeCallbacksAndMessages(null);
        if(child!=null)child.dismiss();
        if(dialog!=null)dialog.dismiss();
        child=dialog=null;
        picking=null;
        retaining=null;
        term="";
    }

    public void show(LibraryQuery current){
        close();
        paths.clear();
        paths.addAll(ImageScope.folders(current));
        mode=paths.isEmpty()?ALL:ImageScope.excluded(current)?EXCLUDE:INCLUDE;
        open();
    }

    private void open(){
        ScrollView scroll=new ScrollView(owner);
        var body=TagUi.column(owner);
        body.setPadding(ui.side,ui.dp(8),ui.side,ui.dp(10));
        scroll.addView(body);
        var strip=new SearchWrap(owner);
        String[] labels={"全库","指定文件夹","排除文件夹"};
        for(int i=0;i<labels.length;i++){
            int value=i;
            RadioButton b=modes[i]=new RadioButton(owner);
            b.setText(labels[i]);
            b.setOnClickListener(v->{mode=value;refresh();});
            strip.addView(b,new LinearLayout.LayoutParams(-2,-2));
        }
        body.addView(strip);
        details=TagUi.column(owner);
        details.setPadding(0,ui.dp(10),0,ui.dp(4));
        body.addView(details);
        choose=Ui.button(owner,"选择文件夹");
        ActionStyle.similarFilter(choose,false);
        choose.setOnClickListener(v->pick(new LinkedHashSet<>(paths)));
        body.addView(choose,new LinearLayout.LayoutParams(-2,-2));
        totals=ui.text("",14,ui.ink,false);
        totals.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        totals.setPadding(0,ui.dp(12),0,0);
        body.addView(totals);
        counts=TagUi.column(owner);
        counts.setPadding(0,ui.dp(12),0,0);
        ui.line(counts,0);
        String[] titles={"参与图片","已建立索引","待补建索引"};
        for(int i=0;i<titles.length;i++){
            var row=ui.row();
            row.setPadding(0,ui.dp(7),0,0);
            row.addView(ui.text(titles[i],14,ui.muted,false),new LinearLayout.LayoutParams(0,-2,1));
            amounts[i]=ui.text("",14,i==2?ui.accent:ui.ink,i==2);
            row.addView(amounts[i],new LinearLayout.LayoutParams(-2,-2));
            counts.addView(row);
        }
        body.addView(counts);
        AlertDialog panel=new GalleryDialogBuilder(owner).setTitle("图片范围").setView(scroll)
                .setNeutralButton("重置",null).setNegativeButton("取消",null)
                .setPositiveButton("应用",null).show();
        dialog=panel;
        ui.dialog(panel);
        var window=panel.getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setLayout(Math.min(ui.dp(560),owner.getResources().getDisplayMetrics().widthPixels),-2);
        panel.setOnDismissListener(d->{if(dialog==panel)close();});
        panel.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
            mode=ALL;
            paths.clear();
            refresh();
        });
        apply=panel.getButton(AlertDialog.BUTTON_POSITIVE);
        apply.setOnClickListener(v->{
            LibraryQuery query=checked;
            if(query!=null&&alive(panel)){
                close();
                applied.accept(query);
            }
        });
        refresh();
    }

    private boolean alive(AlertDialog parent){
        return parent!=null&&parent==dialog&&parent.isShowing()&&!owner.isFinishing()&&!owner.isDestroyed();
    }

    private void refresh(){
        int request=++generation;
        checked=null;
        apply.setEnabled(false);
        counts.setVisibility(View.GONE);
        totals.setVisibility(View.VISIBLE);
        picking=null;
        choose.setEnabled(true);
        main.removeCallbacksAndMessages(null);
        for(int i=0;i<modes.length;i++)ActionStyle.similarFilter(modes[i],mode==i);
        choose.setVisibility(mode==ALL?View.GONE:View.VISIBLE);
        details.setVisibility(mode==ALL?View.GONE:View.VISIBLE);
        details.removeAllViews();
        if(mode!=ALL){
            if(paths.isEmpty()){
                totals.setText("请至少选择一个文件夹，自动包含其全部子目录");
                return;
            }
            String summary=(mode==EXCLUDE?"已排除 ":"已指定 ")+paths.size()+" 个文件夹，含子目录";
            details.addView(ui.text(summary,13,ui.muted,false));
            for(int i=0;i<Math.min(paths.size(),INLINE);i++){
                var row=ui.row();
                String key=paths.get(i);
                String label=SmartValues.folderLabel(key);
                row.addView(ui.text(label,14,ui.ink,false),new LinearLayout.LayoutParams(0,-2,1));
                var remove=ui.action(row,"×",()->{paths.remove(key);refresh();});
                remove.setContentDescription("移除 "+label);
                details.addView(row);
            }
            if(paths.size()>INLINE)ui.action(details,"查看全部 "+paths.size()+" 项",this::allPaths);
        }
        totals.setText("正在统计…");
        var parent=dialog;
        var keys=List.copyOf(paths);
        int draft=mode;
        main.postDelayed(()->TaskUi.interactionWorker.execute(()->{
            if(request!=generation)return;
            try{
                LibraryQuery query=draft==ALL?new LibraryQuery():ImageScope.stack(draft==EXCLUDE,keys);
                LibraryQuery valid=ImageScope.validate(index.library,query);
                var c=index.coverage(valid);
                var format=java.text.NumberFormat.getIntegerInstance(java.util.Locale.CHINA);
                String[] summary={format.format(c.total()),format.format(c.ready()),format.format(c.total()-c.ready())};
                main.post(()->{
                    if(request!=generation||!alive(parent))return;
                    totals.setVisibility(View.GONE);
                    for(int i=0;i<summary.length;i++)amounts[i].setText(summary[i]+" 张");
                    counts.setVisibility(View.VISIBLE);
                    checked=valid;
                    apply.setEnabled(true);
                });
            }catch(RuntimeException error){
                main.post(()->{if(request==generation&&alive(parent))totals.setText(SidecarManager.message(error));});
            }
        }),120);
    }

    // Bound the view count even with thousands of directories. The full list is recycled.
    private void allPaths(){
        if(retaining==null){
            retaining=new boolean[paths.size()];
            java.util.Arrays.fill(retaining,true);
        }
        boolean[] keep=retaining;
        String[] labels=paths.stream().map(SmartValues::folderLabel).toArray(String[]::new);
        child=new GalleryDialogBuilder(owner).setTitle("保留勾选的文件夹")
                .setMultiChoiceItems(labels,keep,(d,i,on)->keep[i]=on)
                .setNegativeButton("取消",null).setPositiveButton("完成",(d,w)->{
                    for(int i=keep.length-1;i>=0;i--)if(!keep[i])paths.remove(i);
                    refresh();
                }).show();
        child.setOnDismissListener(d->{if(child==d){child=null;retaining=null;}});
    }

    private void pick(LinkedHashSet<String> keys){
        AlertDialog parent=dialog;
        picking=keys;
        choose.setEnabled(false);
        TaskUi.interactionWorker.execute(()->{
            try{
                var picker=new ImageSearchScopePicker(index.library,true);
                main.post(()->{
                    if(!alive(parent)||picking!=keys)return;
                    choose.setEnabled(true);
                    child=picker.chooseFolders(owner,keys,()->{
                        paths.clear();
                        paths.addAll(keys);
                        refresh();
                    });
                    if(child==null){picking=null;return;}
                    if(!term.isEmpty())((EditText)child.findViewById(android.R.id.edit)).setText(term);
                    term="";
                    child.setOnDismissListener(d->{if(child==d){child=null;picking=null;}});
                });
            }catch(RuntimeException error){
                main.post(()->{
                    if(!alive(parent)||picking!=keys)return;
                    choose.setEnabled(true);
                    picking=null;
                    Ui.toast(owner,SidecarManager.message(error));
                });
            }
        });
    }
}
