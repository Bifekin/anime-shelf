package com.animeshelf.app;

import android.os.Bundle;
import android.view.Gravity;
import android.widget.*;
import java.util.*;

public final class BookmarkOrderActivity extends BaseGalleryActivity {
    private final List<Bookmarks.Card> cards=new ArrayList<>();
    private LinearLayout rows;
    private ImageButton save;
    private boolean saving;

    @Override protected void onCreate(Bundle state){
        Ui.prepare(this);
        super.onCreate(state);
        LinearLayout page=TagUi.column(this);
        page.setFitsSystemWindows(true);
        LinearLayout bar=SettingsUi.toolbar(this,"书签自定义排序");
        save=ToolbarIcons.button(this,"check","确认排序",this::save);
        save.setImageDrawable(new ToolbarIcons.Icon("check",android.graphics.Color.WHITE));
        save.setEnabled(false);
        bar.addView(save);
        page.addView(bar);
        ScrollView scroll=new ScrollView(this);
        Ui.themeOverlay(scroll,GalleryTone.of(this).settings);
        rows=TagUi.column(this);
        scroll.addView(rows);
        page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(page);
        SettingsUi.chrome(this,page);
        long[] draft=state==null?null:state.getLongArray("order");
        TaskUi.load(this,"读取书签",()->Bookmarks.cards(AppDatabase.get(this)),loaded->{
            Map<Long,Bookmarks.Card> available=new LinkedHashMap<>();
            for(Bookmarks.Card card:loaded)available.put(card.row().id(),card);
            if(draft!=null)for(long id:draft){
                Bookmarks.Card card=available.remove(id);
                if(card!=null)cards.add(card);
            }
            cards.addAll(available.values());
            render();
        });
    }

    private void render(){
        rows.removeAllViews();
        save.setEnabled(!cards.isEmpty()&&!saving);
        for(int i=0;i<cards.size();i++){
            int position=i;
            Bookmarks.Card card=cards.get(i);
            LinearLayout row=new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this,12),Ui.dp(this,4),Ui.dp(this,8),Ui.dp(this,4));
            rows.addView(row);
            row.addView(BookmarkPanel.tile(this,row,card),new LinearLayout.LayoutParams(0,Ui.dp(this,88),1));
            ImageButton up=ToolbarIcons.button(this,"down",card.row().name()+"，上移",()->move(position,-1));
            up.setRotation(180);
            up.setEnabled(!saving&&i>0);
            row.addView(up);
            ImageButton down=ToolbarIcons.button(this,"down",card.row().name()+"，下移",()->move(position,1));
            down.setEnabled(!saving&&i+1<cards.size());
            row.addView(down);
        }
    }

    private void move(int index,int delta){
        if(saving)return;
        Collections.swap(cards,index,index+delta);
        render();
    }

    private void save(){
        if(saving)return;
        List<Long> ids=new ArrayList<>();
        for(Bookmarks.Card card:cards)ids.add(card.row().id());
        saving=true;
        render();
        TaskUi.worker.execute(()->{
            try{
                Bookmarks.saveOrder(AppDatabase.get(this),ids);
                runOnUiThread(()->{if(!isFinishing()&&!isDestroyed()){
                    Bookmarks.changed(this);
                    Ui.toast(this,"已保存书签顺序");
                    finish();
                }});
            }catch(Exception error){runOnUiThread(()->{if(!isFinishing()&&!isDestroyed()){
                saving=false;
                render();
                Ui.toast(this,SidecarManager.message(error));
            }});}
        });
    }

    @Override protected void onSaveInstanceState(Bundle out){
        out.putLongArray("order",cards.stream().mapToLong(card->card.row().id()).toArray());
        super.onSaveInstanceState(out);
    }
}
