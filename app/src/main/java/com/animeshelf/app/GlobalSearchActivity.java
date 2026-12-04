package com.animeshelf.app;

import android.content.Intent;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;


public final class GlobalSearchActivity extends BaseGalleryActivity {
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final EnumSet<GlobalSearch.Category> selected=EnumSet.noneOf(GlobalSearch.Category.class);
    private Map<GlobalSearch.Category,Integer> matches=Collections.emptyMap();
    private EditText input;
    private LinearLayout results;
    private Button open;
    private String term="";
    private int generation;
    private boolean focusSearchOnEntry;
    private CancellationSignal summaryCancellation,opening;

    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);
        super.onCreate(state);
        LinearLayout page=TagUi.column(this);
        page.setFitsSystemWindows(true);
        page.setFocusableInTouchMode(true);
        page.addView(SettingsUi.toolbar(this,"全局搜索"));
        LinearLayout form=new LinearLayout(this);
        form.setGravity(android.view.Gravity.CENTER_VERTICAL);
        form.setPadding(Ui.dp(this,12),Ui.dp(this,4),Ui.dp(this,8),Ui.dp(this,4));
        input=new EditText(this);
        input.setSingleLine(true);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(300)});
        input.setHint("文件名、标签、相册或媒体属性");
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        form.addView(input,new LinearLayout.LayoutParams(0,Ui.dp(this,52),1));
        Button submit=Ui.button(this,"搜索");
        submit.setOnClickListener(v->submit());
        form.addView(submit);
        page.addView(form);
        ScrollView scroll=new ScrollView(this);
        results=TagUi.column(this);
        scroll.addView(results);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        open=Ui.button(this,"查看所选结果");
        open.setOnClickListener(v->openResults());
        page.addView(open);
        setContentView(page);
        SettingsUi.chrome(this,page);
        focusSearchOnEntry=state==null;
        if(!focusSearchOnEntry)page.requestFocus();

        var saved=getSharedPreferences("globalSearch",0);
        term=state==null?saved.getString("term",""):state.getString("term","");
        String draft=state==null?term:state.getString("draft",term);
        Collection<String> names=state==null?saved.getStringSet("selected",Collections.emptySet())
                :state.getStringArrayList("selected");
        if(names!=null)for(GlobalSearch.Category category:GlobalSearch.Category.values()){
            if(names.contains(category.name()))selected.add(category);
        }
        input.setText(draft);
        input.setSelection(input.length());
        input.setOnEditorActionListener((v,action,event)->{submit();return true;});
        input.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void afterTextChanged(Editable text){}
            public void onTextChanged(CharSequence s,int start,int before,int count){
                if(!s.toString().trim().equals(term))cancelOpening();
                updateOpen();
            }
        });
        if(term.isEmpty())message("输入关键词后搜索，可勾选要查看的结果分类。");
        else search();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(hasFocus&&focusSearchOnEntry){
            focusSearchOnEntry=false;
            MediaBrowseUi.focusSearch(input);
        }
    }

    private void submit(){
        String text=input.getText().toString().trim();
        if(!text.equals(term))selected.clear();
        term=text;
        MediaBrowseUi.hideSearchKeyboard(input);
        input.clearFocus();
        persist();
        search();
    }

    private void search(){
        cancelOpening();
        if(summaryCancellation!=null)summaryCancellation.cancel();
        int token=++generation;
        matches=Collections.emptyMap();
        if(term.isEmpty()){
            message("输入关键词后搜索，可勾选要查看的结果分类。");
            return;
        }
        message("正在查找…");
        String keyword=term;
        CancellationSignal signal=new CancellationSignal();
        summaryCancellation=signal;
        worker.execute(()->{
            try{
                Map<GlobalSearch.Category,Integer> found=GlobalSearch.summaries(AppDatabase.get(this),keyword,signal);
                runOnUiThread(()->{if(current(token)&&!signal.isCanceled())render(found);});
            }catch(OperationCanceledException ignored){
            }catch(Exception error){runOnUiThread(()->{
                if(current(token)&&!signal.isCanceled())message("搜索失败："+SidecarManager.message(error));
            });}
        });
    }

    private void render(Map<GlobalSearch.Category,Integer> found){
        matches=found;
        selected.retainAll(found.keySet());
        persist();
        if(found.isEmpty()){
            message("没有找到匹配的媒体");
            return;
        }
        results.removeAllViews();
        for(var item:found.entrySet()){
            GlobalSearch.Category category=item.getKey();
            CheckBox box=new CheckBox(this);
            box.setText(category.label+"  "+item.getValue());
            box.setTextColor(getColor(R.color.text));
            box.setMinimumHeight(Ui.dp(this,44));
            box.setPadding(Ui.dp(this,12),0,Ui.dp(this,12),0);
            box.setChecked(selected.contains(category));
            box.setOnCheckedChangeListener((view,checked)->{
                if(checked)selected.add(category);
                else selected.remove(category);
                cancelOpening();
                persist();
                updateOpen();
            });
            results.addView(box);
            TextView detail=Ui.muted(this,category.description);
            detail.setTextSize(13);
            detail.setPadding(Ui.dp(this,48),0,Ui.dp(this,12),Ui.dp(this,10));
            results.addView(detail);
            SettingsUi.divider(results);
        }
        updateOpen();
    }

    private void message(String value){
        results.removeAllViews();
        results.addView(SettingsUi.note(this,value));
        updateOpen();
    }

    private boolean current(int token){return token==generation&&!isFinishing()&&!isDestroyed();}

    private void cancelOpening(){
        if(opening==null)return;
        CancellationSignal obsolete=opening;
        opening=null;
        obsolete.cancel();
    }

    private void updateOpen(){
        open.setText(opening!=null?"正在准备结果…":"查看所选结果");
        open.setEnabled(opening==null&&!matches.isEmpty()&&!selected.isEmpty()&&input.getText().toString().trim().equals(term));
    }

    private void openResults(){
        if(!open.isEnabled())return;
        String keyword=term;
        EnumSet<GlobalSearch.Category> categories=EnumSet.copyOf(selected);
        CancellationSignal signal=new CancellationSignal();
        opening=signal;
        updateOpen();
        worker.execute(()->{
            AppDatabase db=AppDatabase.get(getApplicationContext());
            try{
                LibraryQuery query=GlobalSearch.snapshot(db,keyword,categories,signal);
                runOnUiThread(()->{
                    if(opening!=signal||isFinishing()||isDestroyed()){
                        TaskUi.worker.execute(()->{
                            try{GlobalSearch.discardSnapshot(db,query.rule);}
                            catch(Exception error){android.util.Log.w("GlobalSearch","Cannot discard unused snapshot",error);}
                        });
                        return;
                    }
                    opening=null;
                    updateOpen();
                    startActivity(new Intent(this,GalleryActivity.class).putExtra("query",query.json())
                            .putExtra("title","全局搜索结果"));
                });
            }catch(Exception error){runOnUiThread(()->{
                if(opening!=signal||isFinishing()||isDestroyed())return;
                opening=null;
                updateOpen();
                if(!(error instanceof OperationCanceledException))Ui.toast(this,SidecarManager.message(error));
            });}
        });
    }

    private ArrayList<String> selectionNames(){
        ArrayList<String> names=new ArrayList<>();
        for(GlobalSearch.Category category:selected)names.add(category.name());
        return names;
    }

    private void persist(){
        getSharedPreferences("globalSearch",0).edit().putString("term",term)
                .putStringSet("selected",new HashSet<>(selectionNames())).apply();
    }

    @Override protected void onSaveInstanceState(Bundle out){
        out.putString("term",term);
        out.putString("draft",input.getText().toString());
        out.putStringArrayList("selected",selectionNames());
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy(){
        generation++;
        if(summaryCancellation!=null)summaryCancellation.cancel();
        cancelOpening();
        worker.shutdownNow();
        super.onDestroy();
    }
}
