package com.animeshelf.app;

import android.graphics.Rect;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import java.util.*;
import java.util.function.Consumer;

/** A measured preview of the draft's existing selections. Never loads the source catalogs. */
final class ShuffleChips extends LinearLayout {
    private static final int PREVIEW_LINES=3,BATCH=12;
    private final SearchStyle ui;
    private final String label;
    private final SearchWrap flow;
    private final Button toggle;
    private final ArrayList<Chip> bound=new ArrayList<>();
    private final Runnable batch=this::appendBatch;
    private Consumer<String> remove;
    private List<Item> items=List.of();
    private boolean all,queued,disposed,revealTop;
    private int measuredFor=-1,preview;

    ShuffleChips(SearchStyle ui,String label,Map<String,String> items,boolean showAll,Consumer<String> remove){
        super(ui.a);
        this.ui=ui;
        this.label=label;
        this.remove=remove;
        this.all=showAll;
        setOrientation(VERTICAL);
        flow=new SearchWrap(ui.a);
        addView(flow,Ui.lp(-1,-2));
        toggle=ui.action(this,"",this::toggleAll);
        ActionStyle.secondary(toggle);
        ActionStyle.compactSize(toggle,0,32);
        toggle.setTextSize(13);
        var lp=Ui.lp(-2,-2);
        lp.gravity=Gravity.END;
        lp.topMargin=ui.dp(4);
        toggle.setLayoutParams(lp);
        toggle.setVisibility(GONE);
        this.items=describe(items);
    }

    boolean showingAll(){return all;}

    /** Keep the same controls and scroll position on deletion. Put new choices in view
     * without changing the order of the underlying filter or its persisted IDs. */
    void update(Map<String,String> next){
        if(disposed)return;
        stop();
        var existing=new HashSet<String>();
        for(var item:items)existing.add(item.key);
        var ordered=new LinkedHashMap<String,String>();
        for(var entry:next.entrySet())if(!existing.contains(entry.getKey()))ordered.put(entry.getKey(),entry.getValue());
        revealTop=!ordered.isEmpty();
        for(var item:items)if(next.containsKey(item.key))ordered.put(item.key,next.get(item.key));
        items=describe(ordered);
        int focus=-1;
        for(int i=bound.size()-1;i>=0;i--){
            var old=bound.get(i);
            if(!next.containsKey(old.item.key)){
                if(old.row.hasFocus())focus=i;
                flow.removeViewAt(i);
                bound.remove(i);
            }
        }
        if(revealTop)trim(0);
        else for(int i=0;i<bound.size();i++)bound.get(i).bind(items.get(i));
        if(focus>=0&&!bound.isEmpty()&&!isInTouchMode())
            bound.get(Math.min(focus,bound.size()-1)).close.requestFocus();
        invalidatePreview();
    }

    private void invalidatePreview(){
        measuredFor=-1;
        requestLayout();
    }

    private void toggleAll(){
        if(disposed||preview>=items.size())return;
        all=!all;
        if(all){
            if(toggle.hasFocus()&&!isInTouchMode()&&!bound.isEmpty())
                bound.get(bound.size()-1).text.requestFocus();
            schedule();
        }else{
            stop();
            trim(preview);
            revealTop=true;
        }
        refreshToggle();
    }

    private void refreshToggle(){
        boolean overflow=preview<items.size();
        if(!overflow)all=false;
        toggle.setVisibility(overflow?VISIBLE:GONE);
        if(overflow)toggle.setText(all?"收起":"展开全部（"+items.size()+" 项）");
    }

    @Override protected void onMeasure(int widthSpec,int heightSpec){
        int width=MeasureSpec.getMode(widthSpec)==MeasureSpec.UNSPECIFIED
                ?Math.min(ui.dp(560),getResources().getDisplayMetrics().widthPixels):MeasureSpec.getSize(widthSpec);
        int available=width-getPaddingLeft()-getPaddingRight();
        if(!disposed&&available>0&&available!=measuredFor){
            measuredFor=available;
            int widthLimit=MeasureSpec.makeMeasureSpec(available,MeasureSpec.AT_MOST);
            int heightLimit=MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED);
            int used=0,lines=1;
            // Measure only the prefix and the first overflowing chip. SearchWrap
            // may rebalance its last pair, but that does not add a further row.
            for(preview=0;preview<items.size();preview++){
                if(bound.size()==preview)addChip(preview);
                var chip=bound.get(preview);
                chip.resize();
                chip.row.measure(widthLimit,heightLimit);
                int w=chip.row.getMeasuredWidth();
                if(used>0&&used+ui.dp(6)+w>available){
                    if(++lines>PREVIEW_LINES){
                        // The last short name can wrap onto its own row when opened.
                        // Keep only that requested detail visible until it is folded.
                        if(chip.expanded)preview++;
                        break;
                    }
                    used=0;
                }
                used+=w+(used==0?0:ui.dp(6));
            }
            refreshToggle();
            if(!all)trim(preview);
            else{
                for(int i=preview;i<bound.size();i++)bound.get(i).resize();
                schedule();
            }
        }
        super.onMeasure(widthSpec,heightSpec);
    }

    @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
        super.onLayout(changed,l,t,r,b);
        if(revealTop&&!disposed&&flow.getChildCount()>0){
            revealTop=false;
            var first=flow.getChildAt(0);
            first.requestRectangleOnScreen(new Rect(0,0,first.getWidth(),Math.min(first.getHeight(),ui.dp(42))),true);
        }
    }

    private void addChip(int index){
        bound.add(new Chip(items.get(index)));
    }
    private void trim(int count){
        if(count>=bound.size())return;
        flow.removeViews(count,bound.size()-count);
        bound.subList(count,bound.size()).clear();
    }
    private void schedule(){
        if(!all||queued||disposed||!isAttachedToWindow()||measuredFor<=0||bound.size()>=items.size())return;
        queued=true;
        postOnAnimation(batch);
    }
    private void appendBatch(){
        queued=false;
        if(!all||disposed||!isAttachedToWindow()||measuredFor<=0)return;
        int end=Math.min(items.size(),bound.size()+BATCH);
        while(bound.size()<end)addChip(bound.size());
        schedule();
    }
    private void stop(){
        if(queued)removeCallbacks(batch);
        queued=false;
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();schedule();}
    @Override protected void onDetachedFromWindow(){
        stop();
        super.onDetachedFromWindow();
    }
    void dispose(){
        disposed=true;
        stop();
        trim(0);
        items=List.of();
        remove=null;
    }

    private final class Chip {
        final LinearLayout row=ui.pill(flow,true,true);
        final Button text;
        final ImageButton close;
        Item item;
        boolean expanded;
        Chip(Item entry){
            text=ui.split(row,"",null,true,false,this::toggle);
            text.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            text.setOnLongClickListener(v->{toggle();return true;});
            close=ui.pillIcon(row,"close","",ui.accent,()->{
                if(!disposed&&row.getParent()==flow)remove.accept(item.key);
            });
            ((LayoutParams)close.getLayoutParams()).gravity=Gravity.TOP;
            bind(entry);
            resize();
        }
        void resize(){
            int max=Math.max(1,measuredFor-ui.dp(32)-ui.dp(1));
            if(text.getMaxWidth()!=max)text.setMaxWidth(max);
        }
        void bind(Item entry){
            if(entry.equals(item))return;
            item=entry;
            row.setTag(entry.key);
            text.setText(expanded?entry.full:entry.shortName);
            close.setContentDescription("移除"+label+" "+entry.shortName);
            close.setTooltipText(null);
        }
        void toggle(){
            if(disposed||row.getParent()!=flow)return;
            expanded=!expanded;
            text.setSingleLine(!expanded);
            text.setEllipsize(expanded?null:TextUtils.TruncateAt.MIDDLE);
            text.setText(expanded?item.full:item.shortName);
            invalidatePreview();
        }
    }

    private record Item(String key,String shortName,String full){}

    // Neighboring paths in reverse-component order have the longest common suffix.
    // This distinguishes equal leaves using the shortest necessary parent/volume.
    private List<Item> describe(Map<String,String> names){
        boolean folder="文件夹".equals(label),album="相册".equals(label);
        List<Item> result=new ArrayList<>(names.size());
        if(!folder&&!album){
            names.forEach((key,name)->result.add(new Item(key,name,name)));
            return result;
        }
        var paths=new LinkedHashMap<String,String[]>();
        names.forEach((key,name)->{
            if(folder){
                int split=key.indexOf('|');
                String volume=key.substring(0,split);
                String path=key.substring(split+1);
                paths.put(key,path.isEmpty()?new String[]{volume}:(volume+"/"+path).split("/"));
            }else paths.put(key,name.split(" / "));
        });
        var sorted=new ArrayList<>(paths.keySet());
        sorted.sort((a,b)->compare(paths.get(a),paths.get(b)));
        Map<String,String> labels=new HashMap<>();
        for(int i=0;i<sorted.size();i++){
            String key=sorted.get(i);
            String[] parts=paths.get(key);
            int left=i==0?0:common(parts,paths.get(sorted.get(i-1)));
            int right=i+1==sorted.size()?0:common(parts,paths.get(sorted.get(i+1)));
            int shared=Math.max(left,right);
            String text=String.join(" / ",Arrays.copyOfRange(parts,Math.max(0,parts.length-shared-1),parts.length));
            if(shared==parts.length&&album)text+=" · #"+key;
            if(folder&&parts.length==1&&"primary".equals(text))text="内部存储";
            labels.put(key,text);
        }
        names.forEach((key,name)->result.add(new Item(key,labels.get(key),folder?String.join("/",paths.get(key)):name)));
        return result;
    }

    private static int compare(String[] a,String[] b){
        int n=common(a,b);
        if(n==a.length||n==b.length)return Integer.compare(a.length,b.length);
        return a[a.length-n-1].compareTo(b[b.length-n-1]);
    }

    private static int common(String[] a,String[] b){
        int n=0;
        while(n<Math.min(a.length,b.length)&&a[a.length-n-1].equals(b[b.length-n-1]))n++;
        return n;
    }
}
