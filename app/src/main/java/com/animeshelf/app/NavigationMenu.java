package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Typeface;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.IntConsumer;

/** Primary navigation; counters use the same predicates as destination galleries. */
public final class NavigationMenu {
    public static final int SEARCH=0,BOOKMARKS=1,ALBUMS=2,FOLDERS=3,NESTED=4,TAGS=5,ALL=6,PENDING=7,TRASH=8,RATINGS=9,OFFLINE=10,VIDEOS=11,FAVORITES=12,UNTAGGED=13,IMPORT=14,SETTINGS=15,PROTECTION=16,METADATA_TASKS=17,FILE_TASKS=18,MODEL_TASKS=19,MODEL_RECOMMENDATIONS=20;
    public static final int IMAGE_SEARCH=21,HIDDEN=22,IMAGE_STACKS=23;
    // A temporary action. It is never a selected destination or a startup preference.
    static final int SHUFFLE=24;
    static final String[] LABELS={"搜索","书签","相册","文件夹","嵌套文件夹","标签组","全部媒体","更新元数据","回收站","评分","离线媒体","视频","收藏夹","无标签","全量扫描图库","设置","加密保险箱","元数据任务","文件任务","模型任务","模型推荐标签","以图搜图","隐藏媒体","图片堆叠"};
    static final int[] LABEL_RES={R.string.nav_dest_search,R.string.nav_dest_bookmarks,R.string.nav_dest_albums,R.string.nav_dest_folders,R.string.nav_dest_nested,R.string.nav_dest_tags,R.string.nav_dest_all,R.string.nav_dest_pending,R.string.nav_dest_trash,R.string.nav_dest_ratings,R.string.nav_dest_offline,R.string.nav_dest_videos,R.string.nav_dest_favorites,R.string.nav_dest_untagged,R.string.nav_dest_import,R.string.nav_dest_settings,R.string.nav_dest_protection,R.string.nav_dest_metadata_tasks,R.string.nav_dest_file_tasks,R.string.nav_dest_model_tasks,R.string.nav_dest_model_recommendations,R.string.nav_dest_image_search,R.string.nav_dest_hidden,R.string.nav_dest_image_stacks};
    static String label(Context context,int index){return context.getString(LABEL_RES[index]);}
    static final String[] ICONS={"search","bookmark","album","folder","nested","tag","photos","metadataUpdate","trash","star","offline","video","heart","tag","sync","settings","lock","metadataTasks","fileTasks","modelTasks","modelRecommendations","imageSearch","hidden","imageStacks"};
    static final int[] IDS={R.id.navigationSearch,R.id.navigationBookmarks,R.id.navigationAlbums,R.id.navigationFolders,R.id.navigationNested,R.id.navigationTags,R.id.navigationAll,R.id.navigationPending,R.id.navigationTrash,R.id.navigationRatings,R.id.navigationOffline,R.id.navigationVideos,R.id.navigationFavorites,R.id.navigationUntagged,R.id.navigationImport,R.id.navigationSettings,R.id.navigationProtection,R.id.navigationMetadataTasks,R.id.navigationFileTasks,R.id.navigationModelTasks,R.id.navigationModelRecommendations,R.id.navigationImageSearch,R.id.navigationHidden,R.id.navigationImageStacks};
    static int scalar(AppDatabase db,String sql){try(Cursor c=db.getReadableDatabase().rawQuery(sql,null)){return c.moveToFirst()?c.getInt(0):0;}}
    // Full counts for non-drawer consumers. The actual drawer has its own bookmark
    // panel and no "untagged" tile, so it never requests these two lookups.
    public static Map<Integer,Integer> counts(AppDatabase db){
        Map<Integer,Integer> result=new HashMap<>(db.menuCounts.read(db,()->false));
        LibraryQuery q=new LibraryQuery();
        q.filter="untagged";
        result.put(UNTAGGED,q.count(db));
        result.put(BOOKMARKS,Bookmarks.rows(db.getReadableDatabase()).size());
        return result;
    }
    static final int TILE_LABEL_SP=12;
    private static final int[] COLLECTIONS=new int[]{ALBUMS,FOLDERS,TAGS,RATINGS,NESTED,MODEL_RECOMMENDATIONS};
    private static final int[] BROWSE={ALL,FAVORITES,PENDING,TRASH,OFFLINE,VIDEOS};
    private static final int[] TOOLS=new int[]{SEARCH,IMAGE_SEARCH,IMAGE_STACKS,IMPORT,PROTECTION,HIDDEN};
    private static final int[] TASKS=new int[]{METADATA_TASKS,FILE_TASKS,MODEL_TASKS};

    public static void show(Activity activity,int selected,IntConsumer select){
        show(activity,selected,select,null);
    }
    static void show(Activity activity,int selected,IntConsumer select,Runnable back){
        Dialog dialog=new Dialog(activity){
            @Override public void onBackPressed(){
                dismiss();if(back!=null)back.run();
            }
        };
        dialog.setOnKeyListener((d,key,event)->{
            if(key!=KeyEvent.KEYCODE_BACK)return false;
            if(event.getAction()==KeyEvent.ACTION_UP&&!event.isCanceled())dialog.onBackPressed();
            return true;
        });
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        int drawerBackground=GalleryTone.of(activity).drawer;
        ScrollView scroll=new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(drawerBackground);
        LinearLayout root=TagUi.column(activity);
        root.setPadding(Ui.dp(activity,12),Ui.dp(activity,12),Ui.dp(activity,12),Ui.dp(activity,16));
        ThemeSurface art=null;
        if(activity instanceof MainActivity home&&home.allowsWallpaper(true)){
            ThemeSpec theme=home.appearance();
            TextView banner=theme.headerId().isEmpty()?null:header(home,root);
            if(theme.hasBackground()||banner!=null)art=ThemeSurface.drawer(home,scroll,root,banner);
        }
        scroll.addView(root);

        int drawerWidth=drawerWidth(activity);
        int columns=drawerWidth>=Ui.dp(activity,282)
                &&activity.getResources().getConfiguration().fontScale<=1.2f?3:2;
        Map<Integer,TextView> badges=new HashMap<>();
        IntConsumer open=index->{dialog.dismiss();select.accept(index);};
        LinearLayout bookmarkButton=button(activity,BOOKMARKS,selected,false,badges,open);
        BookmarkPanel bookmarks=new BookmarkPanel(activity,dialog,root,bookmarkButton,badges.remove(BOOKMARKS));
        section(activity,root,activity.getString(R.string.nav_section_collections),COLLECTIONS,columns,selected,badges,open);
        section(activity,root,activity.getString(R.string.nav_section_browse),BROWSE,columns,selected,badges,open);
        section(activity,root,activity.getString(R.string.nav_section_tools),TOOLS,columns,selected,badges,open);
        section(activity,root,activity.getString(R.string.nav_section_tasks),TASKS,columns,selected,badges,open);
        divider(activity,root);
        root.addView(button(activity,SETTINGS,selected,false,badges,open));

        dialog.setContentView(scroll);
        Window window=dialog.getWindow();
        if(window!=null){
            window.setWindowAnimations(R.style.NavigationSlide);
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setGravity(Gravity.START);
            window.setDimAmount(Ui.isLight(activity)?.35f:.5f);
            window.setNavigationBarColor(drawerBackground);
            Ui.applySystemBarContrast(window,false,android.graphics.Color.luminance(drawerBackground)>0.5f);
        }
        dialog.show();
        if(window!=null)window.setLayout(drawerWidth,-1);
        final ThemeSurface surface=art;
        if(surface!=null&&activity instanceof MainActivity home){
            if(home.drawerArt!=null)home.drawerArt.clear();
            home.drawerArt=surface;
            surface.refresh();
        }

        var revision = new java.util.concurrent.atomic.AtomicInteger();
        var taskRevision = new java.util.concurrent.atomic.AtomicInteger();
        Runnable refresh = () -> {
            int token = revision.incrementAndGet();
            int tasks = taskRevision.incrementAndGet();
            long privacy = com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
            TaskUi.worker.execute(() -> {
                if (token != revision.get()) return;
                try {
                    AppDatabase db = AppDatabase.get(activity);
                    Map<Integer,Integer> values = db.menuCounts.read(db, () -> token != revision.get());
                    if (values.isEmpty() || token != revision.get()) return;
                    int jobs = FileJobs.get(activity).countLogs(true);
                    int models = new ModelTasks(db).count();
                    activity.runOnUiThread(() -> {
                        if (token != revision.get() || !dialog.isShowing() || activity.isFinishing()) return;
                        if (privacy != com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision()) return;
                        for (var item : badges.entrySet()) {
                            Integer count = values.get(item.getKey());
                            if (count != null) showCount(activity,dialog,item.getValue(),item.getKey(),count);
                        }
                        showCount(activity,dialog,badges.get(FILE_TASKS),FILE_TASKS,jobs);
                        if (tasks == taskRevision.get()) showCount(activity,dialog,badges.get(MODEL_TASKS),MODEL_TASKS,models);
                    });
                } catch (android.database.SQLException error) {
                    android.util.Log.w("NavigationMenu","Could not update counters",error);
                }
            });
        };
        BroadcastReceiver changes=new BroadcastReceiver(){@Override public void onReceive(Context context,Intent intent){
            if ((activity.getPackageName()+Bookmarks.CHANGED).equals(intent.getAction())) {
                bookmarks.reload();
            } else if ((activity.getPackageName()+ModelTasks.CHANGED).equals(intent.getAction())) {
                int tasks = taskRevision.incrementAndGet();
                TaskUi.worker.execute(() -> {
                    if (tasks != taskRevision.get()) return;
                    int count;
                    try { count = new ModelTasks(AppDatabase.get(activity)).count(); }
                    catch (android.database.SQLException error) {
                        android.util.Log.w("NavigationMenu","Could not update task count",error);
                        return;
                    }
                    activity.runOnUiThread(() -> {
                        if (tasks == taskRevision.get()) showCount(activity,dialog,badges.get(MODEL_TASKS),MODEL_TASKS,count);
                    });
                });
            } else if (!intent.getBooleanExtra("running",false)) {
                refresh.run();
            }
        }};
        IntentFilter changesFilter=new IntentFilter(activity.getPackageName()+Bookmarks.CHANGED);
        changesFilter.addAction(activity.getPackageName()+".FILES_CHANGED");
        changesFilter.addAction(activity.getPackageName()+SimilarReview.CHANGED);
        changesFilter.addAction(activity.getPackageName()+ModelTasks.CHANGED);
        if(android.os.Build.VERSION.SDK_INT>=33)activity.registerReceiver(changes,changesFilter,Context.RECEIVER_NOT_EXPORTED);
        else activity.registerReceiver(changes,changesFilter);
        dialog.setOnDismissListener(d -> {
            if(surface!=null&&activity instanceof MainActivity home){
                surface.clear();
                if(home.drawerArt==surface)home.drawerArt=null;
            }
            revision.incrementAndGet();
            taskRevision.incrementAndGet();
            activity.unregisterReceiver(changes);
        });
        bookmarks.reload();
        refresh.run();
    }
    static int drawerWidth(Context context){
        int screenWidth=context.getResources().getDisplayMetrics().widthPixels;
        return Math.max(1,Math.min(Ui.dp(context,316),screenWidth-Ui.dp(context,36)));
    }
    static int headerHeightDp(Context context){
        var config=context.getResources().getConfiguration();
        return config.screenHeightDp<480||config.screenWidthDp>config.screenHeightDp?68:104;
    }
    private static TextView header(MainActivity home,LinearLayout root){
        TextView name=Ui.title(home,"次元相册",17);
        name.setAccessibilityHeading(true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setGravity(Gravity.START|Gravity.BOTTOM);
        name.setPaddingRelative(Ui.dp(home,18),0,Ui.dp(home,12),Ui.dp(home,8));
        int inset=Ui.dp(home,12);
        var size=new LinearLayout.LayoutParams(-1,Ui.dp(home,headerHeightDp(home)));
        size.setMargins(-inset,-inset,-inset,0);
        root.setClipToPadding(false);
        root.addView(name,size);
        return name;
    }
    private static void showCount(Activity activity,Dialog dialog,TextView badge,int index,int count){
        if(!dialog.isShowing()||activity.isFinishing()||activity.isDestroyed())return;
        String value=index==IMAGE_STACKS&&count<0?"待刷新":Ui.integer(count);badge.setText(value);
        String dest=label(activity,index);
        int description=index==IMAGE_STACKS?R.string.nav_desc_pending_groups
                :index==FILE_TASKS||index==MODEL_TASKS?R.string.nav_desc_pending_tasks:R.string.nav_desc_count;
        View item=dialog.findViewById(IDS[index]);
        item.setContentDescription(activity.getString(description,dest,value));
        item.setTooltipText(item.getContentDescription());
    }

    private static void section(Activity activity,LinearLayout root,String title,int[] destinations,int columns,
                                int selected,Map<Integer,TextView> badges,IntConsumer open){
        TextView heading=Ui.muted(activity,title);
        heading.setTextColor(GalleryPalette.readable(activity.getColor(R.color.drawer_muted),
                GalleryTone.of(activity).drawer,Ui.isLight(activity)));
        heading.setTextSize(12);
        heading.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        heading.setAccessibilityHeading(true);
        heading.setPaddingRelative(Ui.dp(activity,8),Ui.dp(activity,12),Ui.dp(activity,8),Ui.dp(activity,6));
        int gap=Ui.dp(activity,8);
        if(destinations==BROWSE){
            var ui=new SearchStyle(activity);
            var bar=ui.row();
            bar.setPadding(0,gap,0,Ui.dp(activity,6));
            heading.setPaddingRelative(gap,0,0,0);
            bar.addView(heading,Ui.lp(0,-2,1));
            var action=ui.action(bar,activity.getString(R.string.shuffle_browse),()->open.accept(SHUFFLE));
            action.setId(R.id.navigationShuffle);
            var palette=GalleryPalette.of(activity);
            int accent=palette.menuAccent(activity,palette.tone);
            ActionStyle.tinted(action,accent,false,true);
            var glyph=new ToolbarIcons.Icon("shuffle",accent);
            glyph.setBounds(0,0,ui.dp(16),ui.dp(16));
            action.setCompoundDrawablesRelative(glyph,null,null,null);
            action.setCompoundDrawablePadding(ui.dp(5));
            action.setLayoutParams(Ui.lp(-2,-2));
            root.addView(bar);
        }else root.addView(heading);
        for(int offset=0;offset<destinations.length;offset+=columns){
            LinearLayout row=new LinearLayout(activity);
            LinearLayout.LayoutParams rowSize=new LinearLayout.LayoutParams(-1,-2);
            if(offset>0)rowSize.topMargin=gap;
            root.addView(row,rowSize);
            for(int column=0;column<columns;column++){
                int position=offset+column;
                View cell=position<destinations.length
                        ?button(activity,destinations[position],selected,true,badges,open):new Space(activity);
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,-1,1);
                if(column>0)size.setMarginStart(gap);
                row.addView(cell,size);
            }
        }
    }

    private static void divider(Activity activity,LinearLayout root){
        View line=new View(activity);
        line.setBackgroundColor(GalleryTone.of(activity).divider);
        LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(-1,Ui.dp(activity,1));
        size.topMargin=Ui.dp(activity,10);
        size.bottomMargin=Ui.dp(activity,9);
        root.addView(line,size);
    }

    private static LinearLayout button(Activity activity,int index,int selected,boolean tile,
                                       Map<Integer,TextView> badges,IntConsumer open){
        boolean active=index==selected;
        var palette=GalleryPalette.of(activity);
        int accent=palette.menuAccent(activity,palette.tone);
        int textColor=active?accent:activity.getColor(R.color.drawer_text);
        int iconColor=active?accent:activity.getColor(R.color.drawer_icon);
        int countColor=active?accent:activity.getColor(R.color.drawer_muted);
        LinearLayout button=new LinearLayout(activity);
        button.setId(IDS[index]);
        button.setOrientation(tile?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        button.setGravity(tile?Gravity.TOP:Gravity.CENTER_VERTICAL);
        int inset=Ui.dp(activity,8);
        button.setPadding(inset,Ui.dp(activity,6),inset,Ui.dp(activity,6));
        button.setMinimumHeight(Ui.dp(activity,tile?56:48));
        button.setFocusable(true);
        button.setSelected(active);
        String title=label(activity,index);
        button.setContentDescription(title);
        button.setPointerIcon(PointerIcon.getSystemIcon(activity,PointerIcon.TYPE_HAND));
        button.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);
                info.setClassName(Button.class.getName());
            }
        });

        int radius=Ui.dp(activity,4);
        int color=palette.menuFill(activity,palette.tone,active);
        int edge=palette.menuBorder(activity,palette.tone,active);
        GradientDrawable fill=Ui.roundRect(color,radius);
        fill.setStroke(Ui.dp(activity,1),new ColorStateList(
                new int[][]{{android.R.attr.state_focused},{}},new int[]{accent,edge}));
        button.setBackground(ActionStyle.feedback(fill,color,accent,radius));

        LinearLayout iconRow=new LinearLayout(activity);
        iconRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon=new ImageView(activity);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        icon.setImageDrawable(new ToolbarIcons.Icon(ICONS[index],iconColor));
        int iconSize=Ui.dp(activity,20);
        iconRow.addView(icon,new LinearLayout.LayoutParams(iconSize,iconSize));
        button.addView(iconRow,new LinearLayout.LayoutParams(tile?-1:-2,-2));
        TextView label=new TextView(activity);
        label.setText(title);
        label.setIncludeFontPadding(false);
        if(active)label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(textColor);
        label.setTextSize(tile?TILE_LABEL_SP:15);
        label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams labelSize=new LinearLayout.LayoutParams(tile?-1:0,-2,tile?0:1);
        if(tile)labelSize.topMargin=Ui.dp(activity,4);
        else labelSize.setMarginStart(Ui.dp(activity,10));
        button.addView(label,labelSize);

        button.setOnClickListener(view->open.accept(index));
        if(index==SETTINGS){
            ImageView arrow=new ImageView(activity);
            arrow.setImageDrawable(new ToolbarIcons.Icon("submenu",iconColor));
            if(activity.getResources().getConfiguration().getLayoutDirection()==View.LAYOUT_DIRECTION_RTL)arrow.setScaleX(-1f);
            arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            button.addView(arrow,new LinearLayout.LayoutParams(Ui.dp(activity,18),Ui.dp(activity,18)));
            return button;
        }
        TextView count=new TextView(activity);
        count.setTextColor(GalleryPalette.readable(countColor,color,Ui.isLight(activity)));
        count.setTextSize(tile?11:13);
        count.setFontFeatureSettings("tnum");
        count.setSingleLine(true);
        count.setEllipsize(android.text.TextUtils.TruncateAt.END);
        count.setGravity(Gravity.END);
        count.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams countSize=new LinearLayout.LayoutParams(tile?0:-2,-2,tile?1:0);
        countSize.setMarginStart(Ui.dp(activity,tile?3:8));
        (tile?iconRow:button).addView(count,countSize);
        badges.put(index,count);
        return button;
    }
}
