package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.InsetDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.List;

final class BookmarkPanel {
    private static final String HELP="要添加一个书签，请长按一个相册、文件夹、标签、评级、嵌套文件夹或模型推荐标签，然后选择「添加到书签」。";
    private final Activity activity;
    private final Dialog drawer;
    private final LinearLayout body;
    private final View header;
    private final ImageView arrow;
    private final TextView count;
    private static boolean expandedInProcess;
    private boolean expanded=expandedInProcess;
    private int generation;

    BookmarkPanel(Activity a,Dialog drawer,LinearLayout root,LinearLayout header,TextView count){
        activity=a;
        this.drawer=drawer;
        this.header=header;
        this.count=count;
        body=TagUi.column(a);
        body.setVisibility(expanded?View.VISIBLE:View.GONE);
        arrow=new ImageView(a);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams arrowSize=new LinearLayout.LayoutParams(Ui.dp(a,18),Ui.dp(a,18));
        arrowSize.setMarginStart(Ui.dp(a,8));
        header.addView(arrow,arrowSize);
        root.addView(header);
        root.addView(body);
        header.setOnClickListener(v->{
            expanded=!expanded;
            expandedInProcess=expanded;
            body.setVisibility(expanded?View.VISIBLE:View.GONE);
            updateHeader();
            if(expanded)reload();
            else generation++;
        });
        updateHeader();
    }

    void reload(){
        int token=++generation;
        boolean show=expanded;
        TaskUi.worker.execute(()->{
            AppDatabase db=AppDatabase.get(activity);
            try{
                List<Bookmarks.Card> cards=show?Bookmarks.cards(db):null;
                int total=show?cards.size():Bookmarks.rows(db.getReadableDatabase()).size();
                activity.runOnUiThread(()->{
                    if(token!=generation||!drawer.isShowing()||activity.isFinishing())return;
                    count.setText(java.text.NumberFormat.getIntegerInstance().format(total));
                    updateHeader();
                    if(show)render(cards);
                });
            }catch(Exception error){activity.runOnUiThread(()->{
                if(token==generation&&drawer.isShowing())Ui.toast(activity,SidecarManager.message(error));
            });}
        });
    }

    private void updateHeader(){
        arrow.setImageDrawable(new ToolbarIcons.Icon("down",0xffd0d0d0));
        arrow.setRotation(expanded?180:0);
        header.setContentDescription("书签"+(count.length()==0?"":"，"+count.getText())+(expanded?"，已展开":"，已折叠"));
    }

    private void render(List<Bookmarks.Card> cards){
        body.removeAllViews();
        if(cards.isEmpty()){
            TextView note=SettingsUi.note(activity,HELP);
            note.setTextColor(0xffdddddd);
            body.addView(note);
            return;
        }
        int size=Ui.dp(activity,88),gap=Ui.dp(activity,4);
        for(int i=0;i<cards.size();i+=3){
            LinearLayout row=new LinearLayout(activity);
            row.setPadding(0,gap,0,0);
            body.addView(row);
            for(int col=0;col<3;col++){
                Bookmarks.Card card=i+col<cards.size()?cards.get(i+col):null;
                View tile=card==null?new Space(activity):tile(activity,row,card);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,size,1);
                if(col>0)lp.setMarginStart(gap);
                row.addView(tile,lp);
                if(card==null)continue;
                tile.setFocusable(true);
                tile.setOnClickListener(v->{if(Bookmarks.open(activity,card.row()))drawer.dismiss();});
                tile.setOnLongClickListener(v->{menu(card.row());return true;});
            }
        }
    }

    static View tile(Activity a,ViewGroup parent,Bookmarks.Card card){
        FrameLayout tile=(FrameLayout)CoverCards.collection(a,null,parent,CategoryView.GRID,
                card.row().name(),card.count(),"",card.cover(),3);
        ImageView icon=new ImageView(a);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        icon.setBackgroundColor(0xa6000000);
        icon.setImageDrawable(new InsetDrawable(new ToolbarIcons.Icon(Bookmarks.icon(card.row().query()),Color.WHITE),Ui.dp(a,3)));
        int size=Ui.dp(a,23);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(size,size,Gravity.TOP|Gravity.START);
        lp.setMarginStart(Ui.dp(a,3));
        lp.topMargin=Ui.dp(a,3);
        tile.addView(icon,lp);
        return tile;
    }

    private void menu(Bookmarks.Row row){
        String[] choices={"删除该书签","重命名该书签","自定义排序"};
        DisplayOptions.plain(new AlertDialog.Builder(activity).setTitle("书签").setItems(choices,(d,n)->{
            AppDatabase db=AppDatabase.get(activity);
            if(n==0)TaskUi.load(activity,"删除书签",()->{Bookmarks.remove(db,row);return true;},ok->reload());
            else if(n==1)TagUi.input(activity,"重命名该书签","书签名称",row.name(),name->{
                Bookmarks.rename(db,row,name);
                reload();
            });
            else activity.startActivity(new Intent(activity,BookmarkOrderActivity.class));
        }).show());
    }
}
