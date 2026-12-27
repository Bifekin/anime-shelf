package com.animeshelf.app;

import android.app.Activity;
import android.content.Intent;
import android.os.*;
import android.view.*;
import java.util.*;
import com.animeshelf.app.ShuffleGridController.State;

/** Context-scoped entry. The home tab hosts the same controller without launching an activity. */
public final class ShuffleGridActivity extends BaseGalleryActivity {
    static final String TICKET="shuffleGallery";
    private static final Map<String,State> pending=new HashMap<>();
    private static final Handler main=new Handler(Looper.getMainLooper());
    ShuffleGridController controller;

    static void open(Activity from,LibraryQuery query,String label){
        if(from.isFinishing()||from.isDestroyed())return;
        if(!ShuffleSource.supports(query)){Ui.toast(from,"此范围暂时无法随机浏览");return;}
        var state=new State(new ShuffleSession(from,query,label),false);
        String key=state.token;
        pending.put(key,state);
        main.postDelayed(()->pending.remove(key),30_000);
        var intent=new Intent(from,ShuffleGridActivity.class).putExtra(TICKET,key);
        from.startActivity(intent);
    }

    @Override boolean browsingPage(){return true;}
    @Override protected boolean allowsAutoScan(){return false;}
    @Override public Object onRetainNonConfigurationInstance(){return controller==null?null:controller.retained();}
    @Override protected void onCreate(Bundle saved){
        Ui.prepare(this);
        super.onCreate(saved);
        String key=getIntent().getStringExtra(TICKET);
        State state=getLastNonConfigurationInstance() instanceof State retained?retained:pending.remove(key);
        if(state==null||!state.token.equals(key)||!state.session.current(this)){
            Ui.toast(this,"浏览范围或访问权限已变化，请重新进入");
            finish();
            return;
        }
        setContentView(R.layout.activity_gallery);
        Ui.blueChrome(this,((ViewGroup)findViewById(android.R.id.content)).getChildAt(0));
        controller=new ShuffleGridController(this,state,findViewById(R.id.galleryBody));
    }
    @Override protected void onResume(){
        super.onResume();
        if(controller!=null&&!themeRestarting())controller.resume();
    }
    @Override protected void onPause(){
        if(controller!=null)controller.pause();
        super.onPause();
    }
    @Override protected void onStop(){
        if(!isChangingConfigurations())ShuffleHistory.background();
        super.onStop();
    }
    @Override protected void onDestroy(){
        if(controller!=null)controller.detach();
        super.onDestroy();
    }
    @Override void onThemePrivacyChanged(){
        super.onThemePrivacyChanged();
        if(controller!=null)controller.checkPrivacy();
    }
    @Override public void onBackPressed(){
        if(controller==null||!controller.back())super.onBackPressed();
    }
    @Override public boolean onKeyShortcut(int code,KeyEvent event){
        return controller!=null&&controller.shortcut(code,event)||super.onKeyShortcut(code,event);
    }
    @Override protected void onFilesChanged(){if(controller!=null)controller.reload();}
    @Override protected void onModelStateChanged(){if(controller!=null)controller.reload();}
    @Override protected void clearSubmittedSelection(Set<Long> ids){
        if(controller!=null)controller.submitted(ids);
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(controller!=null)controller.result(request,result);
    }
}
