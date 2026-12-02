package com.animeshelf.app;

import android.content.Context;
import android.database.DataSetObserver;
import android.util.AttributeSet;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.IntConsumer;

/** Recycles complete grid rows, allowing real full-width date headings. */
public final class MediaGridView extends GridView {
    private MediaAdapter media;private final Rows adapter=new Rows();private int columns=3,namePrefixChars=1;private String grouping="day",sort="date";private Map<String,Integer> totals=Collections.emptyMap();
    private final Map<String,Integer> groupNumbers=new HashMap<>();
    private List<MediaSections.Row> rows=Collections.emptyList();private long version=-1;private IntConsumer clicked;SelectionDrag drag;
    private BiConsumer<String,View> groupAction;
    private GestureDetector groupGestures;
    private ScaleGestureDetector pinchDetector;
    private float pinchAccumulator=1f;
    private boolean pinching;
    private boolean groupTouch;
    private String pressedGroup;
    interface Prefix {int count();View view(int position,View recycled,ViewGroup parent);}
    private Prefix prefix;private boolean prefixVisible=true,firstWindow=true;
    MediaFastScroll fastScroll;
    private MediaFastScroll boundFastScroll;
    private final MediaFastScroll.SectionLabelProvider sectionLabelProvider=this::currentSectionLabel;
    PagedGrid pagedGrid;
    private int touchRow=INVALID_POSITION,touchOffset;
    private boolean touchAtEnd;
    void setPrefix(Prefix value){prefix=value;adapter.notifyDataSetChanged();}
    int prefixCount(){return firstWindow&&prefixVisible&&prefix!=null?prefix.count():0;}
    boolean hasPrefix(){return prefixCount()>0;}
    public MediaGridView(Context c){this(c,null);}
    public MediaGridView(Context c,AttributeSet attrs){
        super(c,attrs);
        super.setNumColumns(1);
        setStretchMode(STRETCH_COLUMN_WIDTH);
        setVerticalSpacing(Ui.dp(c,2));
        setClipToPadding(false);
        pinchDetector=new ScaleGestureDetector(c,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScaleBegin(ScaleGestureDetector d){pinchAccumulator=1f;pinching=true;return true;}
            @Override public boolean onScale(ScaleGestureDetector d){
                pinchAccumulator*=d.getScaleFactor();
                if(pinchAccumulator>1.24f&&columns>2){
                    pinchAccumulator=1f;
                    stepPinchColumns(columns-1);
                }else if(pinchAccumulator<0.80f&&columns<6){
                    pinchAccumulator=1f;
                    stepPinchColumns(columns+1);
                }
                return true;
            }
            @Override public void onScaleEnd(ScaleGestureDetector d){pinching=false;pinchAccumulator=1f;}
        });
    }
    private void stepPinchColumns(int next){
        int clamped=Math.max(2,Math.min(6,next));
        if(clamped==columns)return;
        long[] anchor=scrollAnchor();
        columns=clamped;
        getContext().getSharedPreferences("display",0).edit().putInt("columns",clamped).apply();
        triggerColumnHaptic();
        if(media!=null)media.refreshDisplayPrefs();
        rebuild();
        restoreAnchor(anchor);
    }
    private void triggerColumnHaptic(){
        try{
            if(!performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)){
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
        }catch(RuntimeException ignored){}
    }
    void bindFastScrollSectionProvider(){
        if(fastScroll!=null&&boundFastScroll!=fastScroll){
            boundFastScroll=fastScroll;
            if(!fastScroll.hasSectionLabelProvider()){
                fastScroll.setSectionLabelProvider(sectionLabelProvider);
            }
        }
    }
    String currentSectionLabel(){
        if(!rows.isEmpty()){
            int first=Math.max(0,getFirstVisiblePosition()-prefixCount());
            int start=Math.min(first,rows.size()-1);
            for(int i=start;i>=0;i--){
                MediaSections.Row row=rows.get(i);
                if(row.header){
                    if(MediaSections.SIMILAR_GROUPS.equals(sort)){
                        return String.format(Locale.getDefault(),"%d",groupNumbers.getOrDefault(row.key,1));
                    }
                    return row.label!=null?row.label:"";
                }
            }
        }
        return pagedGrid!=null?pagedGrid.label(pagedGrid.firstVisibleIndex()):"";
    }
    final DataSetObserver observer=new DataSetObserver(){@Override public void onChanged(){if(media!=null&&version!=media.dataVersion){version=media.dataVersion;rebuild();}else refreshSelection();}};
    public void setMediaAdapter(MediaAdapter value){if(media!=null)media.unregisterDataSetObserver(observer);media=value;media.registerDataSetObserver(observer);super.setAdapter(adapter);rebuild();}
    public MediaAdapter mediaAdapter(){return media;}
    public int mediaColumns(){return columns;}
    public void refreshPresentation(){long[] anchor=scrollAnchor();columns=getContext().getSharedPreferences("display",0).getInt("columns",3);if(media!=null)media.refreshDisplayPrefs();rebuild();restoreAnchor(anchor);}
    public void setMediaColumns(int value){columns=Math.max(1,value);rebuild();}
    public void setOnMediaClickListener(IntConsumer listener){clicked=listener;}
    public void setOnGroupLongClickListener(BiConsumer<String,View> action){
        groupAction=action;
        groupGestures=new GestureDetector(getContext(),new GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(MotionEvent event){return true;}
            @Override public void onLongPress(MotionEvent event){
                GroupHeader header=pressedHeader(event);
                if(header!=null)header.performLongClick();
            }
        });
        groupGestures.setOnDoubleTapListener(null);
        adapter.notifyDataSetChanged();
    }
    public void configure(LibraryQuery query){prefixVisible=query.filename==null||query.filename.isEmpty();namePrefixChars=query.namePrefixChars;grouping=query.grouping;sort=query.sort;totals=Collections.emptyMap();groupNumbers.clear();rebuild();}
    public void setSectionCounts(Map<String,Integer> value){
        totals=value;
        groupNumbers.clear();
        if(MediaSections.SIMILAR_GROUPS.equals(sort)){
            int ordinal=0;
            for(String key:value.keySet())groupNumbers.put(key,++ordinal);
        }
        rebuild();
    }
    public int sectionCount(){return totals.size();}
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);if(w!=oldw&&adapter!=null)post(()->adapter.notifyDataSetChanged());}
    void rebuild(){if(media==null)return;rows=MediaSections.rows(media.getItems(),columns,grouping,sort,namePrefixChars,totals,TimeZone.getDefault());adapter.notifyDataSetChanged();}
    void refreshSelection(){
        if(media==null)return;
        boolean active=media.isSelectionMode();
        for(int row=0;row<getChildCount();row++){
            View view=getChildAt(row);
            if(!(view instanceof LinearLayout))continue;
            LinearLayout line=(LinearLayout)view;
            for(int col=0;col<line.getChildCount();col++){
                View cell=line.getChildAt(col);
                Object idTag=cell.getTag();
                if(!(idTag instanceof Long))continue;
                Object holderTag=cell.getTag(R.id.image);
                View overlay=holderTag instanceof MediaAdapter.CellHolder?((MediaAdapter.CellHolder)holderTag).overlay:cell.findViewById(R.id.selectionOverlay);
                boolean selected=active&&media.isSelected((Long)idTag);
                cell.setSelected(selected);cell.setActivated(selected);
                if(overlay!=null)overlay.setVisibility(selected?VISIBLE:GONE);
            }
        }
    }
    int firstMediaRowStartAtOrAfter(int minimum){
        for(MediaSections.Row row:rows)if(!row.header&&row.start>=minimum)return row.start;
        return minimum;
    }
    public int firstMediaPosition(){for(int row=Math.max(0,getFirstVisiblePosition()-prefixCount());row<rows.size();row++)if(!rows.get(row).header)return rows.get(row).start;return 0;}
    public int lastMediaPosition(){for(int row=Math.min(getLastVisiblePosition()-prefixCount(),rows.size()-1);row>=0;row--)if(!rows.get(row).header)return rows.get(row).end-1;return -1;}
    long[] scrollAnchor(){if(hasPrefix()&&getFirstVisiblePosition()<prefixCount()&&getChildCount()>0)return new long[]{Long.MIN_VALUE,getFirstVisiblePosition(),getChildAt(0).getTop()-getListPaddingTop()};for(int child=0;child<getChildCount();child++){int index=getFirstVisiblePosition()+child-prefixCount();if(index>=0&&index<rows.size()&&!rows.get(index).header)return new long[]{media.getItem(rows.get(index).start).id,getChildAt(child).getTop()-getListPaddingTop()};}return null;}
    void restoreAnchor(long[] anchor){if(anchor==null)return;if(anchor[0]==Long.MIN_VALUE){if(hasPrefix())setSelectionFromTop(Math.min((int)anchor[1],prefixCount()-1),(int)anchor[2]);return;}for(int row=0;row<rows.size();row++){MediaSections.Row value=rows.get(row);if(!value.header)for(int i=value.start;i<value.end;i++)if(media.getItem(i).id==anchor[0]){setSelectionFromTop(row+prefixCount(),(int)anchor[1]);return;}}}
    public int mediaPositionAt(float x,float y){int row=super.pointToPosition((int)x,(int)y)-prefixCount();if(row<0||row>=rows.size()||rows.get(row).header)return -1;MediaSections.Row value=rows.get(row);int col=Math.max(0,Math.min(columns-1,(int)((x-getPaddingLeft())*columns/Math.max(1,getWidth()-getPaddingLeft()-getPaddingRight()))));int index=value.start+col;return index<value.end?index:-1;}
    void setFirstWindow(boolean value){
        if(firstWindow==value)return;
        firstWindow=value;
        adapter.notifyDataSetChanged();
    }
    @Override public void setSelection(int position){
        touchRow=INVALID_POSITION;
        super.setSelection(position);
    }

    @Override public void setSelectionFromTop(int position,int offset){
        if(position<0||position>=adapter.getCount())return;
        if(isInTouchMode()){
            // GridView lays out from its selected row in setSelectionFromTop, but
            // there is no selected row in touch mode. GridView's own method uses
            // the requested touch position and keeps it within the adapter.
            touchRow=position;
            touchOffset=offset;
            touchAtEnd=false;
            super.setSelection(position);
        }else{
            touchRow=INVALID_POSITION;
            super.setSelectionFromTop(position,offset);
        }
    }

    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        int position=touchRow;
        touchRow=INVALID_POSITION;
        if(position==INVALID_POSITION)return;
        View row=getChildAt(position-getFirstVisiblePosition());
        if(row==null&&position<adapter.getCount()){
            // A replaced page can make GridView restore its old first row on
            // the first layout. Retry after that data synchronization.
            super.setSelection(position);
            layoutChildren();
            row=getChildAt(position-getFirstVisiblePosition());
        }
        if(row!=null){
            int target=touchAtEnd?getHeight()-getListPaddingBottom()-row.getHeight()
                    :getListPaddingTop()+touchOffset;
            int delta=row.getTop()-target;
            if(delta!=0)scrollListBy(delta);
        }
    }

    int scrollToMedia(int position,boolean beginning,boolean end){
        if(rows.isEmpty())return 0;
        if(beginning){setSelectionFromTop(0,0);return 0;}
        int low=0,high=rows.size()-1;
        while(low<high){
            int middle=(low+high+1)/2;
            if(rows.get(middle).start<=position)low=middle;
            else high=middle-1;
        }
        int offset=end?Math.max(0,getHeight()-getPaddingTop()-getPaddingBottom()-mediaSide()):0;
        setSelectionFromTop(low+prefixCount(),offset);
        touchAtEnd=end;
        return rows.get(low).start;
    }
    int mediaSide(){
        int width=(getWidth()>0?getWidth():getResources().getDisplayMetrics().widthPixels)-getPaddingLeft()-getPaddingRight();
        return Math.max(Ui.dp(getContext(),40),(width-Ui.dp(getContext(),2)*(columns-1))/columns);
    }
    @Override protected void dispatchDraw(android.graphics.Canvas canvas){
        super.dispatchDraw(canvas);
        if(fastScroll!=null){
            bindFastScrollSectionProvider();
            fastScroll.draw(canvas);
        }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        bindFastScrollSectionProvider();
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            GroupHeader header=groupAction==null?null:groupHeaderAt(event);
            groupTouch=header!=null;
            pressedGroup=groupTouch?header.key:null;
        }
        if(groupTouch){
            // Feed GridView its scroll gesture without dispatching a second click to the child.
            super.onTouchEvent(event);
            groupGestures.onTouchEvent(event);
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL){
                groupTouch=false;
                pressedGroup=null;
            }
            return true;
        }
        if(pinchDetector!=null&&event.getPointerCount()>=2&&(drag==null||!drag.active)&&(fastScroll==null||!fastScroll.dragging())){
            pinchDetector.onTouchEvent(event);
            if(pinching){
                MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);cancel.recycle();
                return true;
            }
        }
        if(pinching&&(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)){pinching=false;return true;}
        if(fastScroll!=null&&fastScroll.touch(event))return true;
        if(drag!=null&&drag.touch(event)){MotionEvent cancel=MotionEvent.obtain(event);cancel.setAction(MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();return true;}return super.dispatchTouchEvent(event);
    }
    private GroupHeader groupHeaderAt(MotionEvent event){
        int position=pointToPosition((int)event.getX(),(int)event.getY());
        View row=getChildAt(position-getFirstVisiblePosition());
        return row instanceof GroupHeader?(GroupHeader)row:null;
    }
    private GroupHeader pressedHeader(MotionEvent event){
        if(pressedGroup==null||!isAttachedToWindow())return null;
        GroupHeader header=groupHeaderAt(event);
        return header!=null&&pressedGroup.equals(header.key)?header:null;
    }
    void startRegularScroll(MotionEvent down){super.dispatchTouchEvent(down);}
    private final class GroupHeader extends MediaGroupHeader {
        String key;

        GroupHeader(){super(MediaGridView.this.getContext());}

        void bind(MediaSections.Row value){
            key=value.key;
            String heading=MediaSections.SIMILAR_GROUPS.equals(sort)
                    ?String.format(Locale.getDefault(),"%d",groupNumbers.getOrDefault(key,1)):value.label;
            boolean canHold=groupAction!=null;
            bind(heading,value.count,canHold?"，长按打开组操作":"");
            setOnLongClickListener(canHold?v->{groupAction.accept(key,v);return true;}:null);
            setLongClickable(canHold);
        }
    }
    private final View.OnClickListener cellClick=v->{
        Object tag=v.getTag(R.id.mediaFilename);
        if(clicked!=null&&tag instanceof Integer)clicked.accept((Integer)tag);
    };
    private final View.OnLongClickListener cellLongClick=v->{
        Object tag=v.getTag(R.id.mediaFilename);
        if(drag==null||!(tag instanceof Integer))return false;
        drag.begin((Integer)tag);
        return true;
    };
    final class Rows extends BaseAdapter{
        public int getCount(){return prefixCount()+rows.size();}public MediaSections.Row getItem(int position){return position<prefixCount()?null:rows.get(position-prefixCount());}public long getItemId(int position){if(position<0||position>=getCount())return AdapterView.INVALID_ROW_ID;if(position<prefixCount())return Long.MIN_VALUE/2+position;MediaSections.Row row=getItem(position);return row.header?Long.MIN_VALUE+position:media.getItem(row.start).id;}
        public int getViewTypeCount(){return 3;}public int getItemViewType(int position){return position<prefixCount()?2:getItem(position).header?0:1;}public boolean areAllItemsEnabled(){return false;}public boolean isEnabled(int position){return position>=prefixCount()&&(!getItem(position).header||groupAction!=null);}
        public View getView(int position,View recycled,ViewGroup parent){
            if(position<prefixCount())return prefix.view(position,recycled,parent);
            MediaSections.Row value=getItem(position);
            if(value.header){
                GroupHeader header=recycled instanceof GroupHeader?(GroupHeader)recycled:new GroupHeader();
                header.bind(value);
                return header;
            }
            LinearLayout line=recycled instanceof LinearLayout&&!(recycled instanceof GroupHeader)?(LinearLayout)recycled:new LinearLayout(getContext());
            int gap=Ui.dp(getContext(),2),side=mediaSide();
            line.setPadding(0,0,0,0);
            line.setBackgroundColor(android.graphics.Color.TRANSPARENT);
            ViewGroup.LayoutParams rlp=line.getLayoutParams();
            if(!(rlp instanceof AbsListView.LayoutParams)||rlp.height!=side){
                line.setLayoutParams(new AbsListView.LayoutParams(-1,side));
            }
            if(line.getChildCount()!=columns)line.removeAllViews();
            for(int col=0;col<columns;col++){
                int index=value.start+col;
                View old=line.getChildCount()>col?line.getChildAt(col):null;
                View cell;
                if(index<value.end){
                    cell=media.getView(index,old instanceof android.widget.FrameLayout?old:null,MediaGridView.this);
                    cell.setTag(R.id.mediaFilename,index);
                    cell.setVisibility(VISIBLE);
                    cell.setOnClickListener(cellClick);
                    cell.setOnLongClickListener(cellLongClick);
                }else{
                    cell=old==null?new View(getContext()):old;
                    cell.setTag(R.id.mediaFilename,null);
                    cell.setVisibility(INVISIBLE);
                    cell.setOnClickListener(null);
                    cell.setOnLongClickListener(null);
                }
                int rightMargin=col<columns-1?gap:0;
                ViewGroup.LayoutParams existingLp=cell.getLayoutParams();
                if(!(existingLp instanceof LinearLayout.LayoutParams)||existingLp.height!=side||((LinearLayout.LayoutParams)existingLp).rightMargin!=rightMargin){
                    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,side,1);
                    lp.rightMargin=rightMargin;
                    cell.setLayoutParams(lp);
                }
                if(cell!=old){if(old!=null)line.removeViewAt(col);line.addView(cell,col);}
            }
            return line;
        }
    }
}
