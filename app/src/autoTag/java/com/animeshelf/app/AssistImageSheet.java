package com.animeshelf.app;

import android.app.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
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
    final RecyclerView grid;
    private final AssistThumbnailAdapter thumbnails;
    private final TextView heading;
    final TextView count;
    AssistDialogs.Navigator navigation=new AssistDialogs.Navigator();
    Set<Long> existing=Collections.emptySet();
    private Map<Long,Integer> scores=Collections.emptyMap();
    private LongConsumer editablePreview;
    private final List<java.util.function.Consumer<View>> callbacks=new ArrayList<>();
    private final List<String> labels=new ArrayList<>();
    private final Set<Integer> attached=new HashSet<>();
    private final LinearLayout quickRow;
    private final HorizontalScrollView quickBar;
    private final LinearLayout quickActions;
    private final Button more;
    private int filterMode=FILTER_ALL;
    private boolean quickBuilt;
    private TextView filterUnlabeledButton,filterSelectedButton;
    AssistImageSheet(Activity activity,String title,List<Models.MediaItem> images,Set<Long> checked,LongConsumer preview){
        this.activity=activity;this.images=new ArrayList<>(images);this.checked=checked;
        if(checked!=null){Set<Long> valid=new HashSet<>();for(Models.MediaItem image:images)valid.add(image.id);checked.retainAll(valid);}
        body=TagUi.column(activity);body.setPadding(Ui.dp(activity,12),Ui.dp(activity,8),Ui.dp(activity,12),Ui.dp(activity,8));
        LinearLayout header=new LinearLayout(activity);header.setGravity(Gravity.CENTER_VERTICAL);
        heading=Ui.title(activity,title,18);heading.setMaxLines(2);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);heading.setContentDescription(title);header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton close=ToolbarIcons.button(activity,"close","关闭核对窗口",()->{});header.addView(close);body.addView(header);
        count=Ui.muted(activity,"");count.setPadding(0,Ui.dp(activity,4),0,Ui.dp(activity,8));body.addView(count);
        quickRow=new LinearLayout(activity);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        quickRow.setPadding(0,0,0,Ui.dp(activity,6));
        quickRow.setVisibility(View.GONE);
        quickBar=new HorizontalScrollView(activity);
        quickBar.setHorizontalScrollBarEnabled(false);
        quickBar.setVisibility(View.INVISIBLE);
        quickActions=new LinearLayout(activity);
        quickActions.setGravity(Gravity.CENTER_VERTICAL);
        quickBar.addView(quickActions,new FrameLayout.LayoutParams(-2,-2));
        quickRow.addView(quickBar,new LinearLayout.LayoutParams(0,-2,1));
        more=AssistDialogs.button(activity,"查看其余图片");
        more.setVisibility(View.GONE);
        quickRow.addView(more,new LinearLayout.LayoutParams(-2,-2));
        body.addView(quickRow,new LinearLayout.LayoutParams(-1,-2));
        grid=new RecyclerView(activity);
        grid.setLayoutManager(new GridLayoutManager(activity,AssistThumbnailAdapter.COLUMNS));
        grid.setItemAnimator(null);
        body.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        actions=new LinearLayout(activity);actions.setGravity(Gravity.CENTER_VERTICAL);body.addView(actions);
        dialog=new AlertDialog.Builder(activity).setView(body).create();close.setOnClickListener(v->dialog.dismiss());
        thumbnails=new AssistThumbnailAdapter(grid,images,checked!=null,id->checked!=null&&checked.contains(id),
                id->existing.contains(id),id->scores.get(id),(position,longPress)->{
            long id=thumbnailsId(position);
            if(longPress){
                if(editablePreview!=null)toggle(position,id);
                else preview.accept(id);
            }else if(editablePreview!=null)editablePreview.accept(id);
            else if(checked==null)preview.accept(id);
            else toggle(position,id);
        });
        grid.setAdapter(thumbnails);
        sync();
    }

    AssistImageSheet copyTitle(String label){
        heading.setOnLongClickListener(v->{
            var clipboard=activity.getSystemService(android.content.ClipboardManager.class);
            if(clipboard==null)return false;
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("标签名",label));
            if(android.os.Build.VERSION.SDK_INT<33)Ui.toast(activity,"已复制标签名");
            return true;
        });
        return this;
    }

    private long thumbnailsId(int position){return thumbnails.getItemId(position);}

    private void toggle(int position,long id){
        if(!checked.remove(id))checked.add(id);
        if(filterMode==FILTER_SELECTED&&!checked.contains(id))thumbnails.hide(position);
        else thumbnails.checkChanged(position);
        sync();
    }

    void select(Collection<Long> selected){
        checked.clear();
        Set<Long> ids=new HashSet<>(selected);
        for(Models.MediaItem item:images)if(ids.contains(item.id))checked.add(item.id);
        if(filterMode==FILTER_SELECTED)applyFilter();
        updateChecks();
    }

    private void updateChecks(){
        thumbnails.checksChanged();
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
            quickBar.setVisibility(View.INVISIBLE);
            updateQuickRow();
            return;
        }
        quickBar.setVisibility(View.VISIBLE);
        updateQuickRow();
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
            for(Models.MediaItem item:thumbnails.items())checked.add(item.id);
        }else if(filterMode==FILTER_ALL){
            checked.clear();
        }else{
            for(Models.MediaItem item:thumbnails.items())checked.remove(item.id);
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
        List<Models.MediaItem> visible=new ArrayList<>();
        for(Models.MediaItem item:images){
            if(filterMode==FILTER_UNLABELED&&existing.contains(item.id))continue;
            if(filterMode==FILTER_SELECTED&&(checked==null||!checked.contains(item.id)))continue;
            visible.add(item);
        }
        thumbnails.show(visible);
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
        updateQuickRow();
        more.setOnClickListener(v->load.run());
    }

    void append(AssistStore.ReviewImages page,boolean hasMore){
        images.addAll(page.eligible());
        existing.addAll(page.tagged());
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

    private void updateQuickRow(){
        quickRow.setVisibility(quickBar.getVisibility()==View.VISIBLE||more.getVisibility()==View.VISIBLE
                ?View.VISIBLE:View.GONE);
    }

    AssistImageSheet scores(Map<Long,Integer> scores){this.scores=scores;return this;}
    AssistImageSheet action(String label,Runnable callback){labels.add(label);callbacks.add(v->callback.run());return this;}
    AssistImageSheet open(String label,Runnable callback){return popup(label,v->callback.run());}
    AssistImageSheet popup(String label,java.util.function.Consumer<View> callback){attached.add(labels.size());labels.add(label);callbacks.add(callback);return this;}
    AssistImageSheet details(String text){
        ScrollView scroll=new ScrollView(activity);TextView description=Ui.muted(activity,text);scroll.addView(description);
        int height=Math.min(110,Math.max(44,text.split("\n").length*18));
        int insertAt=body.indexOfChild(quickRow);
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
        String filtered=switch(filterMode){
            case FILTER_SELECTED -> " · 仅显示已选 "+thumbnails.getItemCount()+" 张";
            case FILTER_UNLABELED -> " · 仅显示未标 "+thumbnails.getItemCount()+" 张";
            default -> "";
        };
        count.setText(checked==null?images.size()+" 张 · 点缩略图预览大图":"已选 "+checked.size()+" / "+images.size()+" 张"
                +filtered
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
        int columns=AssistThumbnailAdapter.COLUMNS;
        long rows=(images.size()+columns-1L)/columns;
        int content=(int)Math.min(Ui.dp(activity,activity.getResources().getConfiguration().screenHeightDp),
                rows*thumbnails.edge()+Math.max(0,rows-1)*thumbnails.gap());
        AssistDialogs.fit(activity,dialog,grid,content,.9f);
    }
}
