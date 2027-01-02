package com.animeshelf.app;
import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;

public final class SelectionUi {
    static void applyCloseButton(View button,String contentDescription,Runnable onCancel){
        if(button instanceof ImageView iv){
            Drawable icon=iv.getContext().getDrawable(R.drawable.ic_nav_close);
            if(icon!=null){
                icon=icon.mutate();
                icon.setTint(Color.WHITE);
            }
            iv.setImageDrawable(icon);
            iv.setScaleType(ImageView.ScaleType.CENTER);
        }else if(button instanceof TextView tv){
            Ui.setVectorIcon(tv,R.drawable.ic_nav_close);
        }
        button.setContentDescription(contentDescription);
        button.setTooltipText(contentDescription);
        if(onCancel!=null)button.setOnClickListener(v->onCancel.run());
    }

    static ImageButton closeButton(Activity a,String contentDescription,Runnable onCancel){
        ImageButton b=ToolbarIcons.button(a,"close",contentDescription,onCancel);
        applyCloseButton(b,contentDescription,onCancel);
        return b;
    }

    static void bindCountButton(TextView view,int selected,int total,String unit,Runnable onToggleAll){
        MarqueeTitleUi.disable(view);
        view.setText(selected+" / "+total+" ▾");
        view.setTextColor(Color.WHITE);
        view.setTextSize(16);
        view.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        view.setMinHeight(Ui.dp(view.getContext(),48));
        view.setContentDescription("已选 "+selected+" "+unit+"，共 "+total+" "+unit+"；点击全选或取消全选");
        view.setOnClickListener(onToggleAll==null?null:v->onToggleAll.run());
        view.setClickable(onToggleAll!=null);
    }

    static void count(TextView title, StackSelection selection, int total) {
        count(title,selection.size(),total);

    }

    public static void count(TextView title,int selected,int total){
        title.setText(selected+" / "+total+" ▾");
        title.setContentDescription(title.getContext().getString(R.string.stack_scope_total,selected,total));
        SelectionToolbar.bind(title,total);
    }
    // Stack selections are already detached snapshots and carry the whole-group target IDs.
    static List<Long> snapshot(List<Long> ids){
        return ids instanceof StackSelection.Targets ? ids : new ArrayList<>(ids);
    }

    static <T> void check(Activity activity,List<Long> ids,java.util.function.Supplier<T> read,
                          java.util.function.Consumer<T> ready){
        if(ids.size()>=BulkMetadataEdit.PAGE)TaskUi.loadRead(activity,"检查所选媒体",read::get,ready);
        else ready.accept(read.get());
    }

    /** Sized from the parent's content width, including in split windows and floating panels. */
    private static final class SelectionBar extends LinearLayout {
        private final int cell,edge;
        private final SelectionMotion motion;
        final java.util.function.Supplier<List<Long>> ids;
        final java.util.function.Supplier<LibraryQuery> query;
        volatile long readGeneration;
        boolean previewQueued,smartPreview;
        final Runnable preview=()->{
            previewQueued=false;
            readFavorite(this,readGeneration,smartPreview,false);
        };
        void cancelPreview(){
            if(previewQueued)removeCallbacks(preview);
            previewQueued=false;
        }
        StackSelection selection;
        LinearLayout top;
        void files(boolean restricted,boolean offlineOnly){
            int visibility=restricted?GONE:VISIBLE;
            findViewById(R.id.btnFileTools).setVisibility(visibility);
            findViewById(R.id.btnViewerSave).setVisibility(visibility);
            if(top==null)return;
            View remove=top.findViewById(R.id.btnDelete);
            if(remove==null)return;
            top.findViewById(R.id.btnShare).setVisibility(visibility);
            top.findViewById(R.id.btnSlideshow).setVisibility(visibility);
            remove.setVisibility(restricted&&!offlineOnly?GONE:VISIBLE);
            remove.setTag(R.id.btnDelete,offlineOnly);
            String label=offlineOnly?"移除离线记录":"删除所选图片";
            remove.setContentDescription(label);
            remove.setTooltipText(label);
        }
        SelectionBar(Activity a,java.util.function.Supplier<List<Long>> ids,
                     java.util.function.Supplier<LibraryQuery> query){
            super(a);
            this.ids=ids;
            this.query=query;
            cell=Ui.dp(a,48);
            edge=Ui.dp(a,4);
            setOrientation(HORIZONTAL);
            // Consume taps in the closing gap instead of opening a thumbnail behind it.
            setClickable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setFocusable(false);
            setGravity(Gravity.CENTER);
            setBaselineAligned(false);
            setPadding(edge,0,edge,0);
            GradientDrawable background=new GradientDrawable();
            background.setColor(GalleryPalette.toolbar(a));
            background.setCornerRadius(Ui.dp(a,8));
            setBackground(background);
            setElevation(Ui.dp(a,4));
            setClipToOutline(true);
            motion=new SelectionMotion(this,Ui.dp(a,8));
        }
        @Override protected void onVisibilityChanged(View changed,int visibility){
            super.onVisibilityChanged(changed,visibility);
            if(visibility!=VISIBLE&&motion!=null)motion.finish();
        }
        @Override protected void onDetachedFromWindow(){
            ++readGeneration;
            cancelPreview();
            motion.reset();
            super.onDetachedFromWindow();
        }
        @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
            super.onLayout(changed,l,t,r,b);
            motion.layout();
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int available=MeasureSpec.getMode(widthSpec)==MeasureSpec.UNSPECIFIED?Integer.MAX_VALUE:
                    Math.max(0,MeasureSpec.getSize(widthSpec)-2*edge);
            int count=getChildCount();
            int visible=0;
            for(int i=0;i<count;i++)if(getChildAt(i).getVisibility()!=GONE)visible++;
            int iconWidth=Math.min(cell,available/Math.max(1,visible));
            int needed=0;
            boolean labels=true;
            for(int i=0;i<count;i++){
                ViewerButton item=(ViewerButton)getChildAt(i);
                // Keep one caption policy across both states, even near the wide breakpoint.
                if(item.getVisibility()==GONE&&item.getId()!=R.id.btnOnlineSearch)continue;
                needed+=item.labelledWidth();
                if(item.getLineHeight()>cell-edge*2)labels=false;
            }
            labels&=available>=Math.max(Ui.dp(getContext(),480),needed);
            motion.compactCell=labels?0:Math.min(cell,available/Math.max(1,visible-1));
            for(int i=0;i<count;i++){
                ViewerButton item=(ViewerButton)getChildAt(i);
                item.labelVisible(labels);
                item.getLayoutParams().width=labels?item.labelledWidth():iconWidth;
            }
            super.onMeasure(widthSpec,heightSpec);
        }
    }

    public static LinearLayout bar(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query,Runnable changed){
        return bar(a,ids,query,changed,null);
    }
    static LinearLayout bar(Activity a,java.util.function.Supplier<List<Long>> ids,
                            java.util.function.Supplier<LibraryQuery> query,Runnable changed,ShuffleActions shuffle){
        SelectionBar row=new SelectionBar(a,ids,query);
        int[] keys={R.id.btnFileTools,R.id.btnViewerSave,R.id.btnTag,R.id.btnFav,R.id.btnOnlineSearch,R.id.btnMoreViewer};
        String[] icons={"rename","metadataUpdate","tag","favoriteAction","onlineSearch","more"};
        String[] labels={"重命名","保存元数据","编辑标签","收藏所选图片","网络搜图","更多操作"};
        String[] shortLabels={"重命名","保存标注","标签","收藏","网络搜图","更多"};
        for(int i=0;i<keys.length;i++){
            final int n=i;
            ViewerButton button=button(a,icons[i],labels[i]);
            button.setId(keys[i]);
            if(keys[i]==R.id.btnOnlineSearch)button.setVisibility(View.GONE);
            button.caption(shortLabels[i]);
            row.addView(button,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));
            button.setOnClickListener(v->{
                if(!button.isEnabled()||button.getVisibility()!=View.VISIBLE)return;
                if(shuffle!=null){shuffle.bottom(n,button);return;}
                LibraryQuery current=query.get();
                if(button.getId()==R.id.btnMoreViewer){
                    List<Long> selection=ids.get();
                    if(!selection.isEmpty())menu(a,button,selection,current,changed);
                    return;
                }
                List<Long> chosen=snapshot(ids.get());
                if(chosen.isEmpty())return;
                if(n==4){
                    if(chosen.size()==1)SelectionActions.online(a,button,chosen,current,
                            ()->button.isShown()&&button.isEnabled()&&ids.get().equals(chosen));
                    return;
                }
                LibraryQuery scope=LibraryQuery.parse(current.json());
                Runnable apply=()->StackUi.withScope(a,chosen,scope,resolved->{
                    switch(n){
                        case 0:FileActionUi.perform(a,resolved,"rename");break;
                        case 1:SelectionActions.metadata(a,resolved,false,changed);break;
                        case 2:TagEditorActivity.open(a,resolved);break;
                        case 3:favorite(a,resolved,()->{
                            // The user can switch sections while the write is in progress.
                            if(!row.isAttachedToWindow())return;
                            enabled(row,!ids.get().isEmpty());
                            changed.run();
                        });break;
                    }
                });
                if("smart".equals(scope.mode)){
                    AppDatabase db=AppDatabase.get(a);
                    check(a,chosen,()->TrashUi.archivedCount(db,chosen),archived->{
                        if(archived>0)Ui.toast(a,"请先从回收站恢复所选媒体");
                        else if(button.isAttachedToWindow())apply.run();
                    });
                }else apply.run();
            });
        }
        row.motion.bind(row.findViewById(R.id.btnOnlineSearch));
        return row;
    }
    static boolean allFavorite(AppDatabase db,List<Long> ids){
        return allFavorite(db,ids,()->true);
    }

    static boolean allFavorite(AppDatabase db,List<Long> ids,java.util.function.BooleanSupplier current){
        if(ids.isEmpty())return false;
        for(int start=0;start<ids.size();start+=BulkMetadataEdit.PAGE){
            if(!current.getAsBoolean())return false;
            List<Long> page=ids.subList(start,Math.min(start+BulkMetadataEdit.PAGE,ids.size()));
            try(android.database.Cursor rows=db.getReadableDatabase().rawQuery(
                    // The favorite index can otherwise visit every live item for each 128-ID page.
                    "SELECT COUNT(*),SUM(favorite=1) FROM media NOT INDEXED WHERE deleted=0 AND id IN("
                            +BulkMetadataEdit.marks(page.size())+")",page.stream().map(String::valueOf).toArray(String[]::new))){
                rows.moveToFirst();
                if(rows.getInt(0)!=page.size()||rows.getInt(1)!=page.size())return false;
            }
        }
        return true;
    }

    // Only for the selection bar. A tap resolves its own exact IDs again via allFavorite
    // and writes by ID; ranges are never returned or passed to a mutation.
    static boolean favoritePreview(AppDatabase db,List<Long> ids,java.util.function.BooleanSupplier current){
        if(ids.size()<1024||ids.size()>100_000)return allFavorite(db,ids,current);
        if(!current.getAsBoolean())return false;
        long[] sorted=new long[ids.size()];
        int i=0;
        boolean ordered=true;
        for(Long id:ids){
            if(i>0&&i%BulkMetadataEdit.PAGE==0&&!current.getAsBoolean())return false;
            if(id==null||id<=0)return false;
            if(i>0&&sorted[i-1]>id)ordered=false;
            sorted[i++]=id;
        }
        if(!ordered)Arrays.sort(sorted);
        // Construct the entire plan before the first query. Missing IDs between segments
        // never participate. Count exact unique members, even with repeated input IDs.
        long[] first=new long[8],last=new long[8];
        int n=0;
        for(long id:sorted){
            if(n>0&&id==last[n-1])continue;
            if(n>0&&id-last[n-1]==1){last[n-1]=id;continue;}
            if(n==first.length)return allFavorite(db,ids,current);
            first[n]=last[n]=id;
            n++;
        }
        for(i=0;i<n;i++){
            if(!current.getAsBoolean())return false;
            long expected=last[i]-first[i]+1;
            try(var rows=db.getReadableDatabase().rawQuery(
                    "SELECT COUNT(*),SUM(favorite=1) FROM media NOT INDEXED WHERE deleted=0 AND id BETWEEN ? AND ?",
                    new String[]{Long.toString(first[i]),Long.toString(last[i])})){
                if(!rows.moveToFirst()||rows.getLong(0)!=expected||rows.getLong(1)!=expected)return false;
            }
        }
        return n>0;
    }

    static void favorite(Activity a,List<Long> ids,Runnable changed){
        BatchMenu.toggleFavorite(a,ids,changed);
    }
    static ViewerButton button(Activity a,String icon,String label){ViewerButton b=new ViewerButton(a);b.glyph(icon,false);b.setContentDescription(label);b.setTooltipText(label);return b;}
    private static void markDelete(ViewerButton button){
        Context c=button.getContext();
        int radius=Ui.dp(c,6);
        // Both appearance modes use the same dark toolbar.
        int ink=0xffffaaa3,color=Ui.alpha(0xffff746b,30);
        Drawable mark=ActionStyle.feedback(Ui.roundRect(color,radius),color,ink,radius);
        button.setBackground(new android.graphics.drawable.InsetDrawable(mark,Ui.dp(c,6)));
        button.icon=new ToolbarIcons.Icon("trash",ink);
    }

    public static LinearLayout top(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query){return top(a,ids,query,false);}
    public static LinearLayout top(Activity a,java.util.function.Supplier<List<Long>> ids,java.util.function.Supplier<LibraryQuery> query,boolean trash){
        return top(a,ids,query,trash,null);
    }
    static LinearLayout top(Activity a,java.util.function.Supplier<List<Long>> ids,
                            java.util.function.Supplier<LibraryQuery> query,boolean trash,ShuffleActions shuffle){
        LinearLayout row=new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if(trash){
            ViewerButton restore=button(a,"restore","恢复所选图片"),purge=button(a,"trash","永久删除所选图片");
            markDelete(purge);
            row.addView(restore,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));
            row.addView(purge,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));
            restore.setOnClickListener(v->TrashUi.restore(a,ids.get()));
            purge.setOnClickListener(v->TrashUi.purge(a,ids.get()));
        }else{
            LinearLayout.LayoutParams scope=new LinearLayout.LayoutParams(-2,Ui.dp(a,44));
            scope.setMarginEnd(Ui.dp(a,4));
            row.addView(new StackScopePill(a),scope);
            ViewerButton share=button(a,"share","分享所选图片"),delete=button(a,"trash","删除所选图片"),
                    slideshow=button(a,"play","播放所选图片");
            share.setId(R.id.btnShare);delete.setId(R.id.btnDelete);slideshow.setId(R.id.btnSlideshow);
            markDelete(delete);
            for(View b:new View[]{share,slideshow,delete})row.addView(b,new LinearLayout.LayoutParams(Ui.dp(a,48),Ui.dp(a,48)));
            if(shuffle!=null){
                share.setOnClickListener(v->shuffle.share());
                delete.setOnClickListener(v->shuffle.delete());
                slideshow.setOnClickListener(v->shuffle.play());
            }else{
                share.setOnClickListener(v->StackUi.withScope(a,ids.get(),query.get(),chosen->share(a,chosen)));
                delete.setOnClickListener(v->{
                    List<Long> selected=ids.get();
                    if("offline".equals(query.get().filter)||Boolean.TRUE.equals(v.getTag(R.id.btnDelete))){
                        TrashUi.confirmOffline(a,selected);return;
                    }
                    Boolean whole=StackUi.targets(selected)==null?null:StackUi.wholeGroupEnabled(a);
                    StackUi.withScope(a,selected,query.get(),chosen->TrashUi.confirm(a,chosen,whole));
                });
                slideshow.setOnClickListener(v->{
                    LibraryQuery current=query.get();
                    String spec=current.json();
                    StackUi.withScope(a,ids.get(),current,chosen->{
                        if(chosen.isEmpty()||!row.isAttachedToWindow())return;
                        Context app=a.getApplicationContext();
                        TaskUi.loadRead(a,"准备播放",()->SelectionStore.save(app,chosen),token->{
                            if(row.isAttachedToWindow())a.startActivity(new Intent(a,ViewerActivity.class)
                                    .putExtra("selection",token).putExtra("query",spec).putExtra("slideshow",true));
                        });
                    });
                });
            }
        }
        row.setVisibility(View.GONE);
        return row;
    }

    static void updateScope(LinearLayout row,StackSelection selection){
        updateScope(row,selection,null);
    }

    static void updateScope(LinearLayout row, StackSelection selection, LinearLayout actions) {
        if(actions instanceof SelectionBar bar){bar.selection=selection;bar.top=row;}
        if(row.getChildAt(0) instanceof StackScopePill pill){
            pill.actions=actions;
            pill.bind(selection);
        }
    }

    static void shuffleScope(LinearLayout top,ShuffleSelection selected){
        var pill=(StackScopePill)top.getChildAt(0);
        if(!selected.hasFolded()){pill.setVisibility(View.GONE);return;}
        pill.setVisibility(View.VISIBLE);
        pill.setOnClickListener(v->{if(selected.active()&&!selected.busy())selected.whole(!selected.whole());});
        pill.bindCounts(selected.whole(),selected.size(),selected.expandedSize());
        String description=selected.whole()?"范围内成员，已选 ":"仅代表图，已选 ";
        pill.setContentDescription(description+selected.size()+" 张，点击切换堆叠范围");
        pill.setTooltipText(pill.getContentDescription());
    }

    private static final class StackScopePill extends FrameLayout {
        private final TextView label;
        private StackSelection selection;
        private LinearLayout actions;
        private Boolean boundWhole;
        private int boundCount=-1;
        private int digits;
        private final java.text.NumberFormat number=java.text.NumberFormat.getIntegerInstance();
        private final android.graphics.Paint rear=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        @Override protected void dispatchDraw(android.graphics.Canvas canvas){
            if(Boolean.TRUE.equals(boundWhole)){
                float offset=Ui.dp(getContext(),3),radius=Ui.dp(getContext(),7);
                int save=canvas.save();
                canvas.clipOutRect(label.getLeft(),label.getTop(),label.getRight(),label.getBottom());
                canvas.drawRoundRect(label.getLeft()+offset,label.getTop()-offset,label.getRight()+offset,
                        label.getBottom()-offset,radius,radius,rear);
                canvas.restoreToCount(save);
            }
            super.dispatchDraw(canvas);
        }

        StackScopePill(Activity activity){
            super(activity);
            label=new TextView(activity);
            label.setGravity(Gravity.CENTER);
            label.setTextSize(12);
            number.setGroupingUsed(false);
            label.setSingleLine(true);
            label.setIncludeFontPadding(false);
            rear.setStyle(android.graphics.Paint.Style.STROKE);
            rear.setStrokeWidth(Ui.dp(activity,1.5f));
            rear.setColor(0xffffffff);
            setPadding(Ui.dp(activity,4),0,Ui.dp(activity,4),0);
            setMinimumWidth(Ui.dp(activity,44));
            android.util.TypedValue out=new android.util.TypedValue();
            if(activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,out,true)&&out.resourceId!=0)
                setForeground(activity.getDrawable(out.resourceId));
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(label,new FrameLayout.LayoutParams(-2,Ui.dp(activity,30),Gravity.CENTER));
            setVisibility(View.GONE);
            setFocusable(true);
            setOnClickListener(v->{
                if(selection==null||selection.stacks()==0)return;
                StackUi.setWholeGroupEnabled(activity,!StackUi.wholeGroupEnabled(activity));
                bind(selection);
                if(actions!=null)enabled(actions,!selection.isEmpty());
            });
        }

        void bind(StackSelection selection){
            this.selection=selection;
            if(selection.stacks()==0){setVisibility(View.GONE);return;}
            setVisibility(View.VISIBLE);
            Context context=getContext();
            boolean whole=StackUi.wholeGroupEnabled((Activity)context);
            int count=whole?selection.expandedSize():selection.size();
            bindCounts(whole,count,selection.expandedSize());
        }
        void bindCounts(boolean whole,int count,int expanded){
            Context context=getContext();
            if(boundWhole==null||boundWhole!=whole){
                int color=whole?GalleryPalette.toolbar(context):0xe0ffffff;
                GradientDrawable shape=new GradientDrawable();
                shape.setColor(whole?0xebffffff:0x38000000);
                shape.setCornerRadius(Ui.dp(context,7));
                if(!whole)shape.setStroke(Ui.dp(context,1),0xd9ffffff);
                label.setBackground(shape);
                int padding=Ui.dp(context,8);
                label.setPaddingRelative(padding,0,padding,0);
                label.setTextColor(color);
                label.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));
            }else if(count==boundCount&&digits==Integer.toString(expanded).length())return;
            boundWhole=whole;
            boundCount=count;
            int widthDigits=Integer.toString(expanded).length();
            if(widthDigits!=digits){
                digits=widthDigits;
                float widest=0;
                for(char c='0';c<='9';c++)widest=Math.max(widest,label.getPaint().measureText(String.valueOf(c)));
                label.setMinWidth((int)Math.ceil(widest*digits)+label.getPaddingLeft()+label.getPaddingRight());
            }
            label.setText(number.format(count));
            invalidate();
            setContentDescription(context.getString(whole?R.string.stack_scope_whole:R.string.stack_scope_single,count));
        }
    }

    private static void bindFavorite(ViewerButton button,boolean remove){
        String action=remove?"取消收藏所选图片":"收藏所选图片";
        if(action.contentEquals(button.getContentDescription()))return;
        button.glyph("favoriteAction",remove);
        button.caption(remove?"取消收藏":"收藏");
        button.setContentDescription(action);
        button.setTooltipText(action);
    }

    private record SmartState(boolean favorite,int offline,boolean searchable) {}
    // Read the availability bit with the favorite summary, never probe files on selection.
    private static SmartState smartState(AppDatabase db,List<Long> ids,java.util.function.BooleanSupplier current){
        if(ids.size()==1){
            try(var row=db.getReadableDatabase().rawQuery("SELECT favorite,offline,is_video=0 AND offline=0"
                    +" AND hidden=0 AND excluded=0"+com.animeshelf.app.hidden.HiddenSql.notPending("m")
                    +" FROM media m WHERE id=? AND deleted=0",new String[]{ids.get(0).toString()})){
                return row.moveToFirst()?new SmartState(row.getInt(0)!=0,row.getInt(1),row.getInt(2)!=0)
                        :new SmartState(false,0,false);
            }
        }
        int favorites=0,offline=0;
        for(int offset=0;offset<ids.size();offset+=400){
            if(!current.getAsBoolean())return null;
            String[] args=ids.subList(offset,Math.min(ids.size(),offset+400)).stream().map(String::valueOf).toArray(String[]::new);
            try(var c=db.getReadableDatabase().rawQuery("SELECT SUM(favorite),SUM(offline) FROM media NOT INDEXED"
                    +" WHERE deleted=0 AND id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                if(c.moveToFirst()){favorites+=c.getInt(0);offline+=c.getInt(1);}
            }
        }
        return new SmartState(favorites==ids.size(),offline,false);
    }

    public static void enabled(LinearLayout row,boolean enabled){
        enabled(row,enabled,false);
    }
    static void enabled(LinearLayout row,boolean enabled,boolean frozen){
        buttonsEnabled(row,enabled);
        if(!(row instanceof SelectionBar bar))return;
        long token=++bar.readGeneration;
        ViewerButton heart=bar.findViewById(R.id.btnFav);
        // Revoke the action immediately, but keep the last glyph until the read resolves.
        bar.motion.authorize(false);
        if(!enabled){bar.cancelPreview();bar.motion.exit();return;}
        LibraryQuery scopeQuery=bar.query.get();
        boolean smart=scopeQuery!=null&&"smart".equals(scopeQuery.mode);
        if(bar.selection!=null&&bar.selection.size()!=1)bar.motion.show(false);
        if(scopeQuery!=null&&"offline".equals(scopeQuery.filter))bar.files(true,true);
        else if(smart&&bar.top!=null){
            // Stale actions must not submit a file operation while the selection changes.
            for(int key:new int[]{R.id.btnFileTools,R.id.btnViewerSave})bar.findViewById(key).setEnabled(false);
            buttonsEnabled(bar.top,false);
        }
        // A drag can change the range many times in one frame. Do not copy it until
        // the preview is due. Clicks still resolve and check their own full selection.
        if(!frozen&&bar.isAttachedToWindow()){
            bar.smartPreview=smart;
            if(!bar.previewQueued){
                bar.previewQueued=true;
                bar.postOnAnimation(bar.preview);
            }
            return;
        }
        bar.cancelPreview();
        readFavorite(bar,token,smart,frozen);
    }

    private static void readFavorite(SelectionBar bar,long token,boolean smart,boolean frozen){
        ViewerButton heart=bar.findViewById(R.id.btnFav);
        // All-favorite reads do not need to sort the selection in visual order.
        List<Long> chosen=frozen?bar.ids.get():bar.selection==null?snapshot(bar.ids.get()):
                bar.selection.snapshot(new ArrayList<>(bar.selection));
        if(chosen.isEmpty()){bar.motion.show(false);bindFavorite(heart,false);return;}
        StackSelection.Targets cards=StackUi.targets(chosen);
        String filter=bar.query.get().filter;
        boolean online=chosen.size()==1&&SelectionActions.onlineScope(filter);
        if(!online)bar.motion.show(false);
        String scope=cards!=null&&StackUi.wholeGroupEnabled(bar.getContext())?bar.query.get().json():null;
        Context app=bar.getContext().getApplicationContext();
        TaskUi.worker.execute(()->{
            // Only UI reads share this generation. Never cancel or discard a write.
            if(token!=bar.readGeneration)return;
            java.util.function.BooleanSupplier current=()->token==bar.readGeneration;
            try{
                AppDatabase db=AppDatabase.get(app);
                List<Long> targets=scope==null?chosen:new StackRepository(db).expand(
                        chosen,cards.stacks,LibraryQuery.parse(scope),current);
                SmartState state=smart||targets.size()==1?smartState(db,targets,current):null;
                boolean all=state!=null?state.favorite:favoritePreview(db,targets,current);
                boolean searchable=online&&(targets.size()==1?state!=null&&state.searchable:
                        OnlineImageSearch.eligible(new ImageSearchIndex(db).media(chosen.get(0))));
                if(current.getAsBoolean())heart.post(()->{
                    if(!current.getAsBoolean())return;
                    if(smart&&state!=null){
                        boolean only=state.offline>0&&state.offline==targets.size();
                        bar.files(state.offline>0,only);
                        for(int key:new int[]{R.id.btnFileTools,R.id.btnViewerSave})bar.findViewById(key).setEnabled(state.offline==0);
                        if(bar.top!=null)buttonsEnabled(bar.top,true);
                    }
                    bar.motion.show(searchable);
                    bindFavorite(heart,all);
                });
            }catch(RuntimeException unavailable){
                if(current.getAsBoolean())heart.post(()->{
                    if(!current.getAsBoolean())return;
                    bar.motion.show(false);
                    heart.setContentDescription("切换所选图片的收藏状态");
                    heart.setTooltipText(heart.getContentDescription());
                });
                android.util.Log.w("SelectionUi","Unable to resolve favorite state",unavailable);
            }
        });
    }
    static void buttonsEnabled(LinearLayout row,boolean enabled){
        for(int i=0;i<row.getChildCount();i++){
            View child=row.getChildAt(i);
            if(child.getId()!=R.id.btnOnlineSearch)child.setEnabled(enabled);
        }
    }
    static void share(Activity a,List<Long> ids){
        if(ids.isEmpty())return;
        if(ids.size()>200){Ui.toast(a,"单次分享最多 200 张，请减少选择");return;}
        Context app=a.getApplicationContext();
        List<Long> chosen=ids instanceof ShuffleGrant?ids:new ArrayList<>(ids);
        TaskUi.loadRead(a,"准备分享",()->{ShuffleGrant.require(app,chosen);return shareUris(app,chosen);},uris->{
            if(uris.isEmpty()){
                Ui.toast(a,"所选媒体已隐藏或不可用，请检查后重试");
                return;
            }
            Intent it=new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ClipData clip=ClipData.newRawUri("图片",uris.get(0));
            for(int i=1;i<uris.size();i++)clip.addItem(new ClipData.Item(uris.get(i)));
            it.setClipData(clip);
            try{a.startActivity(Intent.createChooser(it,"分享图片"));}
            catch(Exception e){Ui.toast(a,"没有可接收的应用");}
        });
    }

    // Resolve one snapshot and preserve the user's order. Never silently share a partial list.
    private static ArrayList<android.net.Uri> shareUris(Context app,List<Long> ids){
        String sql="SELECT m.* FROM media m WHERE m.deleted=0 AND m.offline=0 AND m.hidden=0"
                +com.animeshelf.app.hidden.HiddenSql.notPending("m")+" AND m.id IN("+BulkMetadataEdit.marks(ids.size())+")";
        Map<Long,Models.MediaItem> available=new HashMap<>();
        for(Models.MediaItem item:AppDatabase.get(app).rawMedia(sql,StackRepository.args(ids),false))
            available.put(item.id,item);
        ArrayList<android.net.Uri> uris=new ArrayList<>(ids.size());
        for(long id:ids){
            Models.MediaItem item=available.get(id);
            if(item==null)return new ArrayList<>();
            uris.add(ShareProvider.shareUri(app,item));
        }
        return uris;
    }

    public static PopupMenu menu(Activity a,View anchor,List<Long> ids,LibraryQuery query,Runnable done){return SelectionActions.show(a,anchor,ids,query,done);}
}
