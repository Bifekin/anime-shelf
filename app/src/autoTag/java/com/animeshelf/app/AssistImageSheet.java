package com.animeshelf.app;

import android.app.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.LongConsumer;

/** Shared thumbnail surface for previewing, confirming, rejecting and undoing labels. */
final class AssistImageSheet {
    private static final int HIGH_CONFIDENCE=204;
    private static final int FILTER_ALL=0, FILTER_UNLABELED=1, FILTER_SELECTED=2;
    final Activity activity;
    final List<Models.MediaItem> images;
    final Set<Long> checked;
    final AlertDialog dialog;
    final LinearLayout body,actions;
    final GridView grid;
    final TextView count;
    AssistDialogs.Navigator navigation=new AssistDialogs.Navigator();
    Set<Long> existing=Collections.emptySet();
    private Map<Long,Integer> scores=Collections.emptyMap();
    private LongConsumer editablePreview;
    private final List<java.util.function.Consumer<View>> callbacks=new ArrayList<>();
    private final List<String> labels=new ArrayList<>();
    private final Set<Integer> attached=new HashSet<>();
    private final List<Models.MediaItem> visible=new ArrayList<>();
    private final HorizontalScrollView quickBar;
    private final LinearLayout quickActions;
    private final Button more;
    private int filterMode=FILTER_ALL;
    private boolean quickBuilt;
    private TextView filterUnlabeledButton,filterSelectedButton;
    AssistImageSheet(Activity activity,String title,List<Models.MediaItem> images,Set<Long> checked,LongConsumer preview){
        this.activity=activity;this.images=new ArrayList<>(images);this.checked=checked;
        this.visible.addAll(images);
        if(checked!=null){Set<Long> valid=new HashSet<>();for(Models.MediaItem image:images)valid.add(image.id);checked.retainAll(valid);}
        body=TagUi.column(activity);body.setPadding(Ui.dp(activity,12),Ui.dp(activity,8),Ui.dp(activity,12),Ui.dp(activity,8));
        LinearLayout header=new LinearLayout(activity);header.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading=Ui.title(activity,title,18);heading.setMaxLines(2);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);heading.setContentDescription(title);header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton close=ToolbarIcons.button(activity,"close","关闭核对窗口",()->{});header.addView(close);body.addView(header);
        count=Ui.muted(activity,"");count.setPadding(0,Ui.dp(activity,4),0,Ui.dp(activity,8));body.addView(count);
        quickBar=new HorizontalScrollView(activity);quickBar.setHorizontalScrollBarEnabled(false);quickBar.setVisibility(View.GONE);
        quickBar.setPadding(0,0,0,Ui.dp(activity,6));
        quickActions=new LinearLayout(activity);quickActions.setOrientation(LinearLayout.HORIZONTAL);quickActions.setGravity(Gravity.CENTER_VERTICAL);
        quickBar.addView(quickActions,new FrameLayout.LayoutParams(-2,-2));
        body.addView(quickBar,new LinearLayout.LayoutParams(-1,-2));
        more=Ui.button(activity,"查看其余图片");
        more.setVisibility(View.GONE);
        body.addView(more,new LinearLayout.LayoutParams(-1,-2));
        grid=new GridView(activity);grid.setNumColumns(3);grid.setHorizontalSpacing(Ui.dp(activity,3));grid.setVerticalSpacing(Ui.dp(activity,3));
        body.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        actions=new LinearLayout(activity);actions.setGravity(Gravity.CENTER_VERTICAL);body.addView(actions);
        dialog=new AlertDialog.Builder(activity).setView(body).create();close.setOnClickListener(v->dialog.dismiss());
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return visible.size();}public Models.MediaItem getItem(int position){return visible.get(position);}public long getItemId(int position){return getItem(position).id;}
            public View getView(int position,View recycled,ViewGroup parent){
                FrameLayout tile=(FrameLayout)recycled;
                if(tile==null){
                    tile=new FrameLayout(activity);ImageView picture=new ImageView(activity);picture.setScaleType(ImageView.ScaleType.CENTER_CROP);tile.addView(picture,new FrameLayout.LayoutParams(-1,-1));
                    TextView tick=new TextView(activity);tick.setText("✓");tick.setTextSize(18);tick.setGravity(Gravity.CENTER);tick.setTextColor(0xffffffff);tick.setBackgroundColor(activity.getColor(R.color.toolbar));tile.addView(tick,new FrameLayout.LayoutParams(Ui.dp(activity,28),Ui.dp(activity,28),Gravity.TOP|Gravity.END));
                    TextView already=new TextView(activity);already.setText("已有标签");already.setTextSize(11);already.setTextColor(0xffffffff);already.setBackgroundColor(0xaa202020);already.setPadding(Ui.dp(activity,4),Ui.dp(activity,2),Ui.dp(activity,4),Ui.dp(activity,2));tile.addView(already,new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START));
                    TextView score=new TextView(activity);score.setTextSize(12);score.setTextColor(0xffffffff);
                    score.setBackgroundColor(0xbb202020);score.setPadding(Ui.dp(activity,5),Ui.dp(activity,2),Ui.dp(activity,5),Ui.dp(activity,2));
                    tile.addView(score,new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.END));
                }
                Models.MediaItem image=getItem(position);int edge=Math.max(Ui.dp(activity,64),grid.getColumnWidth());tile.setLayoutParams(new AbsListView.LayoutParams(-1,edge));
                boolean selected=checked!=null&&checked.contains(image.id),have=existing.contains(image.id);
                Integer raw=scores.get(image.id);
                TextView score=(TextView)tile.getChildAt(3);
                String percent=raw==null?"":AssistRank.percent(raw);
                score.setText(percent);score.setVisibility(raw==null?View.GONE:View.VISIBLE);
                tile.setContentDescription(image.name+(checked==null?"":selected?"，已选":"，未选")+(have?"，已有此标签":"")+(raw==null?"":"，模型分 "+percent));
                View tick=tile.getChildAt(1);
                FrameLayout.LayoutParams tickSize=(FrameLayout.LayoutParams)tick.getLayoutParams();
                int gravity=(raw==null?Gravity.TOP:Gravity.BOTTOM)|Gravity.END;
                if(tickSize.gravity!=gravity){tickSize.gravity=gravity;tick.setLayoutParams(tickSize);}
                tick.setVisibility(selected?View.VISIBLE:View.GONE);
                tile.getChildAt(2).setVisibility(have?View.VISIBLE:View.GONE);
                ThumbnailLoader.get(activity).load(image,(ImageView)tile.getChildAt(0),Math.min(edge,256));return tile;
            }
        };
        grid.setAdapter(adapter);grid.setOnItemClickListener((p,v,position,id)->{
            if(editablePreview!=null)editablePreview.accept(id);
            else if(checked==null)preview.accept(id);
            else toggle(id);
        });
        if(checked!=null)grid.setOnItemLongClickListener((p,v,position,id)->{
            if(editablePreview!=null)toggle(id);
            else preview.accept(id);
            return true;
        });
        sync();
    }

    private void toggle(long id){
        if(!checked.remove(id))checked.add(id);
        updateChecks();
    }

    void select(Collection<Long> selected){
        checked.clear();
        Set<Long> ids=new HashSet<>(selected);
        for(Models.MediaItem item:images)if(ids.contains(item.id))checked.add(item.id);
        if(filterMode==FILTER_SELECTED)applyFilter();
        updateChecks();
    }

    private void updateChecks(){
        ((BaseAdapter)grid.getAdapter()).notifyDataSetChanged();
        sync();
    }

    private boolean hasHighConfidence(){
        if(scores.isEmpty())return false;
        for(Models.MediaItem item:images){
            Integer raw=scores.get(item.id);
            if(raw!=null&&raw>=HIGH_CONFIDENCE)return true;
        }
        return false;
    }

    private void buildQuickActions(){
        if(quickBuilt)return;
        quickBuilt=true;
        if(checked==null||images.size()<=1){
            quickBar.setVisibility(View.GONE);
            return;
        }
        quickBar.setVisibility(View.VISIBLE);
        quickChip("全选",()->selectVisible(true));
        quickChip("清空",()->selectVisible(false));
        if(hasHighConfidence())quickChip("高置信",this::selectHighConfidence);
        if(!existing.isEmpty())filterUnlabeledButton=quickChip("仅未标",()->toggleFilter(FILTER_UNLABELED));
        filterSelectedButton=quickChip("仅已选",()->toggleFilter(FILTER_SELECTED));
        updateFilterChips();
    }

    private TextView quickChip(String label,Runnable onClick){
        TextView chip=new TextView(activity);
        chip.setText(label);
        chip.setTextSize(12);
        chip.setSingleLine(true);
        chip.setGravity(Gravity.CENTER);
        chip.setClickable(true);
        chip.setFocusable(true);
        chip.setContentDescription(label);
        chip.setMinHeight(Ui.dp(activity,32));
        chip.setPadding(Ui.dp(activity,10),Ui.dp(activity,5),Ui.dp(activity,10),Ui.dp(activity,5));
        styleChip(chip,false);
        chip.setOnClickListener(v->onClick.run());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,-2);
        params.rightMargin=Ui.dp(activity,6);
        quickActions.addView(chip,params);
        return chip;
    }

    private void styleChip(TextView chip,boolean active){
        GradientDrawable bg=new GradientDrawable();
        bg.setCornerRadius(Ui.dp(activity,14));
        bg.setColor(activity.getColor(active?R.color.toolbar:R.color.surface2));
        chip.setBackground(bg);
        chip.setTextColor(active?0xffffffff:activity.getColor(R.color.dialog_action));
    }

    private void selectVisible(boolean selectAll){
        if(checked==null)return;
        if(selectAll){
            for(Models.MediaItem item:visible)checked.add(item.id);
        }else if(filterMode==FILTER_ALL){
            checked.clear();
        }else{
            for(Models.MediaItem item:visible)checked.remove(item.id);
        }
        if(filterMode==FILTER_SELECTED)applyFilter();
        updateChecks();
    }

    private void selectHighConfidence(){
        if(checked==null||scores.isEmpty())return;
        checked.clear();
        for(Models.MediaItem item:images){
            Integer raw=scores.get(item.id);
            if(raw!=null&&raw>=HIGH_CONFIDENCE)checked.add(item.id);
        }
        if(filterMode!=FILTER_ALL)applyFilter();
        updateChecks();
    }

    private void toggleFilter(int mode){
        filterMode=filterMode==mode?FILTER_ALL:mode;
        applyFilter();
        updateFilterChips();
        updateChecks();
    }

    private void applyFilter(){
        visible.clear();
        for(Models.MediaItem item:images){
            if(filterMode==FILTER_UNLABELED&&existing.contains(item.id))continue;
            if(filterMode==FILTER_SELECTED&&(checked==null||!checked.contains(item.id)))continue;
            visible.add(item);
        }
    }

    private void updateFilterChips(){
        if(filterUnlabeledButton!=null)styleChip(filterUnlabeledButton,filterMode==FILTER_UNLABELED);
        if(filterSelectedButton!=null)styleChip(filterSelectedButton,filterMode==FILTER_SELECTED);
    }

    AssistImageSheet editInViewer(LongConsumer open){
        editablePreview=open;
        return this;
    }
    void more(Runnable load){
        more.setVisibility(View.VISIBLE);
        more.setOnClickListener(v->load.run());
    }

    void append(AssistStore.ReviewImages page,boolean hasMore){
        images.addAll(page.eligible());
        existing.addAll(page.tagged());
        more.setText("继续查看其余图片");
        more.setVisibility(hasMore?View.VISIBLE:View.GONE);
        quickActions.removeAllViews();
        filterSelectedButton=null;
        filterUnlabeledButton=null;
        quickBuilt=false;
        buildQuickActions();
        applyFilter();
        updateChecks();
        sizeGrid();
    }

    AssistImageSheet scores(Map<Long,Integer> scores){this.scores=scores;return this;}
    AssistImageSheet action(String label,Runnable callback){labels.add(label);callbacks.add(v->callback.run());return this;}
    AssistImageSheet open(String label,Runnable callback){return popup(label,v->callback.run());}
    AssistImageSheet popup(String label,java.util.function.Consumer<View> callback){attached.add(labels.size());labels.add(label);callbacks.add(callback);return this;}
    AssistImageSheet details(String text){
        ScrollView scroll=new ScrollView(activity);TextView description=Ui.muted(activity,text);scroll.addView(description);
        int height=Math.min(110,Math.max(44,text.split("\n").length*18));
        int insertAt=body.indexOfChild(quickBar);
        body.addView(scroll,insertAt>=0?insertAt:2,new LinearLayout.LayoutParams(-1,Ui.dp(activity,height)));return this;
    }
    List<Models.MediaItem> picked(){return picked(false);}
    List<Models.MediaItem> pickedNew(){return picked(true);}
    private List<Models.MediaItem> picked(boolean onlyNew){
        List<Models.MediaItem> selected=new ArrayList<>();
        for(Models.MediaItem image:images)
            if((checked==null||checked.contains(image.id))&&(!onlyNew||!existing.contains(image.id)))selected.add(image);
        return selected;
    }
    void sync(){
        String filtered=filterMode==FILTER_ALL?"":" · 显示 "+visible.size()+" 张";
        count.setText(checked==null?images.size()+" 张 · 点缩略图预览大图":"已选 "+checked.size()+" / "+images.size()+" 张"
                +filtered
                +(editablePreview==null?" · 点选调整，长按预览":" · 点缩略图查看大图，长按选中或取消")
                +(existing.isEmpty()?"":"\n已有标签的图片会保留原有标注"));
    }
    AlertDialog show(){return show(navigation);}
    AlertDialog show(AssistDialogs.Navigator parent){
        navigation=parent;
        buildQuickActions();
        for(int i=0;i<labels.size();i++){int index=i;Button button=AssistDialogs.button(activity,labels.get(i));
            actions.addView(button,new LinearLayout.LayoutParams(0,-2,1));
            button.setOnClickListener(v->{if(!attached.contains(index))dialog.dismiss();callbacks.get(index).accept(v);});
        }
        sync();navigation.push(dialog);
        sizeGrid();
        return dialog;
    }

    private void sizeGrid(){
        grid.setVisibility(images.isEmpty()?View.GONE:View.VISIBLE);
        AssistDialogs.fit(activity,dialog,grid,Ui.dp(activity,64),.9f);
        int edge=Math.max(Ui.dp(activity,64),(grid.getMeasuredWidth()-2*grid.getHorizontalSpacing())/3);
        long rows=(images.size()+2L)/3;
        int content=(int)Math.min(Ui.dp(activity,activity.getResources().getConfiguration().screenHeightDp),rows*edge+Math.max(0,rows-1)*grid.getVerticalSpacing());
        AssistDialogs.fit(activity,dialog,grid,content,.9f);
    }
}
