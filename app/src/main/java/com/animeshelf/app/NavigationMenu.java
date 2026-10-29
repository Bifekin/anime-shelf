package com.animeshelf.app;
import android.app.*;
import android.database.Cursor;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.IntConsumer;

/** Primary navigation; counters use the same predicates as destination galleries. */
public final class NavigationMenu {
    public static final int SEARCH=0,BOOKMARKS=1,ALBUMS=2,FOLDERS=3,NESTED=4,TAGS=5,ALL=6,PENDING=7,TRASH=8,RATINGS=9,OFFLINE=10,VIDEOS=11,FAVORITES=12,UNTAGGED=13,IMPORT=14,SETTINGS=15;
    static final String[] LABELS={"搜索","书签","相册","文件夹","嵌套文件夹","标签组","全部媒体","更新元数据","回收站","评分","离线媒体","视频","收藏夹","无标签","扫描图库","设置与工具"};
    static final String[] ICONS={"search","bookmark","album","folder","nested","tag","photos","sync","trash","star","offline","video","heart","tag","sync","settings"};
    static final int[] IDS={R.id.navigationSearch,R.id.navigationBookmarks,R.id.navigationAlbums,R.id.navigationFolders,R.id.navigationNested,R.id.navigationTags,R.id.navigationAll,R.id.navigationPending,R.id.navigationTrash,R.id.navigationRatings,R.id.navigationOffline,R.id.navigationVideos,R.id.navigationFavorites,R.id.navigationUntagged,R.id.navigationImport,R.id.navigationSettings};
    static int scalar(AppDatabase db,String sql){try(Cursor c=db.getReadableDatabase().rawQuery(sql,null)){return c.moveToFirst()?c.getInt(0):0;}}
    public static Map<Integer,Integer> counts(AppDatabase db){
        Map<Integer,Integer> result=new HashMap<>();String[] filters={"all","pending","trash","rated","offline","videos","favorites","untagged"};int[] destinations={ALL,PENDING,TRASH,RATINGS,OFFLINE,VIDEOS,FAVORITES,UNTAGGED};
        for(int i=0;i<filters.length;i++){LibraryQuery q=new LibraryQuery();q.filter=filters[i];result.put(destinations[i],q.count(db));}
        result.put(ALBUMS,scalar(db,"SELECT COUNT(*) FROM albums"));result.put(TAGS,scalar(db,"SELECT COUNT(*) FROM tags"));result.put(FOLDERS,scalar(db,"SELECT COUNT(*) FROM (SELECT volume,folder_key FROM media WHERE deleted=0 AND excluded=0 GROUP BY volume,folder_key)"));result.put(BOOKMARKS,scalar(db,"SELECT COUNT(*) FROM bookmarks"));return result;
    }
    public static void show(Activity a,int selected,IntConsumer select){
        Dialog dialog=new Dialog(a);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);ScrollView scroll=new ScrollView(a);scroll.setFillViewport(true);scroll.setBackgroundColor(0xff383838);LinearLayout root=new LinearLayout(a);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(0,Ui.dp(a,8),0,Ui.dp(a,16));scroll.addView(root);
        TextView heading=new TextView(a);heading.setText("次元相册");heading.setTextColor(0xffc2c2c2);heading.setTextSize(13);heading.setPadding(Ui.dp(a,20),Ui.dp(a,8),0,Ui.dp(a,8));root.addView(heading);Map<Integer,TextView> badges=new HashMap<>();
        for(int i=0;i<LABELS.length;i++){
            if(i==IMPORT||i==SETTINGS){View line=new View(a);line.setBackgroundColor(0xff505050);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Ui.dp(a,1));lp.topMargin=Ui.dp(a,8);lp.bottomMargin=Ui.dp(a,8);root.addView(line,lp);}
            final int index=i;boolean active=i==selected;int color=active?0xffffd54f:0xffeeeeee;LinearLayout row=new LinearLayout(a);row.setId(IDS[i]);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(Ui.dp(a,18),0,Ui.dp(a,18),0);row.setContentDescription(LABELS[i]);row.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22ffffff),new android.graphics.drawable.ColorDrawable(active?0xff424242:0xff383838),null));
            ImageView icon=new ImageView(a);icon.setImageDrawable(new ToolbarIcons.Icon(ICONS[i],active?color:0xffbdbdbd));row.addView(icon,new LinearLayout.LayoutParams(Ui.dp(a,24),Ui.dp(a,24)));TextView label=new TextView(a);label.setText(LABELS[i]);label.setTextSize(16);label.setTextColor(color);LinearLayout.LayoutParams textLp=new LinearLayout.LayoutParams(0,-2,1);textLp.leftMargin=Ui.dp(a,28);row.addView(label,textLp);TextView badge=new TextView(a);badge.setTextColor(active?color:0xffb0b0b0);badge.setTextSize(14);row.addView(badge);badges.put(i,badge);root.addView(row,new LinearLayout.LayoutParams(-1,Ui.dp(a,50)));row.setOnClickListener(v->{dialog.dismiss();select.accept(index);});
        }
        dialog.setContentView(scroll);dialog.show();Window w=dialog.getWindow();if(w!=null){w.setBackgroundDrawableResource(android.R.color.transparent);w.setLayout(Math.min(Ui.dp(a,304),a.getResources().getDisplayMetrics().widthPixels-Ui.dp(a,56)),-1);w.setGravity(Gravity.START);w.setDimAmount(.5f);}
        TaskUi.worker.execute(()->{try{Map<Integer,Integer> values=counts(AppDatabase.get(a));a.runOnUiThread(()->{if(dialog.isShowing()&&!a.isFinishing())for(Map.Entry<Integer,Integer> entry:values.entrySet())badges.get(entry.getKey()).setText(java.text.NumberFormat.getIntegerInstance().format(entry.getValue()));});}catch(Exception ignored){}});
    }
}
