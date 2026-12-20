package com.animeshelf.app;

import android.app.*;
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
    Set<Long> checked;
    AssistReviewPane pane;
    final AlertDialog dialog;
    final LinearLayout body,actions;
    final AssistThumbnailGrid grid;
    private AssistThumbnailGrid.Anchor moreAnchor;
    final AssistThumbnailAdapter thumbnails;
    final TextView heading;
    final TextView count;
    AssistDialogs.Navigator navigation=new AssistDialogs.Navigator();
    Set<Long> existing=new HashSet<>();
    private Map<Long,Integer> scores=Collections.emptyMap();
    AssistRank.RowScores rawScores;
    private Integer badge(long id){
        if(pane!=null)return pane.rawScore(id);
        if(rawScores==null)return scores.get(id);
        int raw=rawScores.rawScore(id);
        return raw<0?null:raw;
    }
    private LongConsumer editablePreview;
    private Runnable onReview;
    private final List<java.util.function.Consumer<View>> callbacks=new ArrayList<>();
    private final List<String> labels=new ArrayList<>();
    private final Set<Integer> attached=new HashSet<>();
    final LinearLayout quickRow;
    final LinearLayout quickActions;
    final Button more;
    private int filterMode=FILTER_ALL;
    private boolean quickBuilt;
    private TextView filterUnlabeledButton,filterSelectedButton;
    AssistImageSheet(Activity activity,String title,List<Models.MediaItem> images,Set<Long> checked,LongConsumer preview){
        this.activity=activity;this.images=new ArrayList<>(images);this.checked=checked;
        if(checked!=null){Set<Long> valid=new HashSet<>();for(Models.MediaItem image:images)valid.add(image.id);checked.retainAll(valid);}
        body=TagUi.column(activity);body.setPadding(Ui.dp(activity,12),Ui.dp(activity,8),Ui.dp(activity,12),Ui.dp(activity,8));
        LinearLayout header=new LinearLayout(activity);header.setGravity(Gravity.CENTER_VERTICAL);
        heading=Ui.title(activity,title,16);heading.setMaxLines(2);heading.setEllipsize(android.text.TextUtils.TruncateAt.END);heading.setContentDescription(title);header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        ImageButton close=ToolbarIcons.button(activity,"close","关闭核对窗口",()->{});header.addView(close);body.addView(header);
        count=Ui.muted(activity,"");count.setPadding(0,Ui.dp(activity,4),0,Ui.dp(activity,8));body.addView(count);
        quickRow=new LinearLayout(activity);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        quickRow.setPadding(0,0,0,Ui.dp(activity,6));
        quickRow.setVisibility(View.GONE);
        quickActions=new SearchWrap(activity);
        quickActions.setVisibility(View.GONE);
        quickRow.addView(quickActions,new LinearLayout.LayoutParams(0,-2,1));
        more=AssistDialogs.button(activity,"查看其余图片");
        ActionStyle.compactSize(more,0,32);
        more.setVisibility(View.GONE);
        quickRow.addView(more,new LinearLayout.LayoutParams(-2,-2));
        body.addView(quickRow,new LinearLayout.LayoutParams(-1,-2));
        grid=new AssistThumbnailGrid(activity);
        body.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
        actions=new SearchWrap(activity,Gravity.END);
        body.addView(actions,new LinearLayout.LayoutParams(-1,-2));
        dialog=new GalleryDialogBuilder(activity).setView(body).create();close.setOnClickListener(v->dialog.dismiss());
        thumbnails=new AssistThumbnailAdapter(grid,images,checked!=null,id->this.checked!=null&&this.checked.contains(id),
                id->existing.contains(id),this::badge,(position,longPress)->{
            long id=thumbnailsId(position);
            if(longPress||this.checked==null){
                if(editablePreview!=null)editablePreview.accept(id);
                else preview.accept(id);
            }else toggle(position,id);
        });
        grid.setAdapter(thumbnails);
        sync();
    }

    AssistImageSheet browseProgress(){
        // The count and optional quick row already reserve 8dp and 6dp below their content.
        // Reuse that padding irrespective of wrapping without changing dialog or grid height.
        BrowseProgress line=new BrowseProgress(activity);
        int height=BrowseProgress.height(activity);
        var params=new LinearLayout.LayoutParams(-1,height);
        params.topMargin=-height;
        body.addView(line,body.indexOfChild(grid),params);
        grid.track(line);
        return this;
    }

    private TextView titleHint;
    private void hideTitleHint(){
        if(titleHint!=null&&titleHint.getParent() instanceof ViewGroup parent)parent.removeView(titleHint);
        titleHint=null;
    }
    private void showTitleHint(){
        String text=heading.getText().toString();
        if(heading.getLineCount()<2||!(body.getParent() instanceof FrameLayout content)){
            Toast.makeText(activity,text,Toast.LENGTH_LONG).show();
            return;
        }
        // A system toast can truncate the same long name. Overlay the dialog without
        // changing the grid height, scroll anchor or the hit targets of the footer.
        hideTitleHint();
        var hint=new TextView(activity);
        titleHint=hint;
        int pad=Ui.dp(activity,12);
        hint.setText(text);
        hint.setTextSize(14);
        hint.setTextColor(activity.getColor(R.color.snackbar_text));
        hint.setPadding(pad,pad,pad,pad);
        Ui.bg(hint,activity.getColor(R.color.snackbar_bg),8);
        var params=new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER);
        params.setMargins(body.getPaddingLeft(),body.getPaddingTop(),body.getPaddingRight(),body.getPaddingBottom());
        content.addView(hint,params);
        hint.setOnClickListener(v->hideTitleHint());
        hint.postDelayed(()->{if(titleHint==hint)hideTitleHint();},4500);
    }
    AssistImageSheet copyTitle(String label){
        return copyTitle(label,false);
    }
    AssistImageSheet copyTitle(String label,boolean showFullTitle){
        hideTitleHint();
        heading.setOnLongClickListener(v->{
            var clipboard=activity.getSystemService(android.content.ClipboardManager.class);
            if(clipboard==null)return false;
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("标签名",label));
            if(showFullTitle){
                showTitleHint();
            }else if(android.os.Build.VERSION.SDK_INT<33)Ui.toast(activity,"已复制标签名");
            return true;
        });
        return this;
    }

    private long thumbnailsId(int position){return thumbnails.getItemId(position);}

    private void toggle(int position,long id){
        if(pane!=null){pane.toggle(position,id);return;}
        if(!checked.remove(id))checked.add(id);
        if(filterMode==FILTER_SELECTED&&!checked.contains(id)){
            var anchor=grid.anchor();
            thumbnails.hide(position);
            if(anchor!=null&&position<=anchor.position())
                grid.restore(anchor,anchor.position()-(position<anchor.position()?1:0));
        }else thumbnails.checkChanged(position);
        sync();
    }

    void select(Collection<Long> selected){
        if(pane!=null){pane.viewer(selected);return;}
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
        if(quickBuilt||pane!=null)return;
        quickBuilt=true;
        if(checked==null||images.size()<=1){
            quickActions.setVisibility(View.GONE);
            updateQuickRow();
            return;
        }
        quickActions.setVisibility(View.VISIBLE);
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
        chip.setSingleLine(true);
        chip.setClickable(true);
        chip.setFocusable(true);
        chip.setContentDescription(label);
        ActionStyle.choice(chip,false);
        chip.setOnClickListener(v->onClick.run());
        quickActions.addView(chip,new LinearLayout.LayoutParams(-2,-2));
        return chip;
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

    private boolean included(Models.MediaItem item){
        if(filterMode==FILTER_UNLABELED)return !existing.contains(item.id);
        return filterMode!=FILTER_SELECTED||checked!=null&&checked.contains(item.id);
    }

    private void applyFilter(){
        var anchor=grid.anchor();
        int target=0;
        List<Models.MediaItem> visible=new ArrayList<>();
        for(Models.MediaItem item:images){
            // Counting preceding survivors also gives the next item if the anchor drops out.
            if(anchor!=null&&item.id==anchor.id())target=visible.size();
            if(included(item))visible.add(item);
        }
        thumbnails.show(visible);
        grid.restore(anchor,target);
    }

    private void updateFilterChips(){
        if(filterUnlabeledButton!=null)ActionStyle.choice(filterUnlabeledButton,filterMode==FILTER_UNLABELED);
        if(filterSelectedButton!=null)ActionStyle.choice(filterSelectedButton,filterMode==FILTER_SELECTED);
    }

    AssistImageSheet editInViewer(LongConsumer open){
        editablePreview=open;
        return this;
    }
    void more(Runnable load){
        more.setVisibility(View.VISIBLE);
        updateQuickRow();
        more.setOnClickListener(v->{moreAnchor=grid.anchor();load.run();});
    }

    void append(AssistStore.ReviewImages page,boolean hasMore){
        var anchor=grid.forAppend(moreAnchor);
        if(pane!=null){
            pane.append(page,hasMore,anchor);
            moreAnchor=null;
            return;
        }
        moreAnchor=null;
        boolean rebuild=images.size()<=1||existing.isEmpty()&&!page.tagged().isEmpty();
        images.addAll(page.eligible());
        if(!page.tagged().isEmpty())existing.addAll(page.tagged());
        more.setVisibility(hasMore?View.VISIBLE:View.GONE);
        if(rebuild){
            quickActions.removeAllViews();
            filterSelectedButton=null;
            filterUnlabeledButton=null;
            quickBuilt=false;
            buildQuickActions();
        }else updateQuickRow();
        // Existing rows and their selections do not change on append. Filter only the new page.
        var added=new ArrayList<Models.MediaItem>(page.eligible().size());
        for(var item:page.eligible())if(included(item))added.add(item);
        thumbnails.append(added);
        sync();
        sizeGrid();
        if(anchor!=null)grid.restore(anchor,anchor.position());
    }

    private void updateQuickRow(){
        quickRow.setVisibility(quickActions.getVisibility()==View.VISIBLE||more.getVisibility()==View.VISIBLE
                ?View.VISIBLE:View.GONE);
    }

    AssistImageSheet scores(Map<Long,Integer> scores){this.scores=scores;return this;}
    AssistImageSheet action(String label,Runnable callback){labels.add(label);callbacks.add(v->callback.run());return this;}
    AssistImageSheet open(String label,Runnable callback){return popup(label,v->callback.run());}
    AssistImageSheet review(Runnable callback){onReview=callback;return this;}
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
        if(pane!=null){pane.count();return;}
        String filtered=switch(filterMode){
            case FILTER_SELECTED -> " · 仅显示已选 "+thumbnails.getItemCount()+" 张";
            case FILTER_UNLABELED -> " · 仅显示未标 "+thumbnails.getItemCount()+" 张";
            default -> "";
        };
        count.setText(checked==null?images.size()+" 张 · 点缩略图预览大图":"已选 "+checked.size()+" / "+images.size()+" 张"
                +filtered+" · 点按勾选，长按看大图"
                +(existing.isEmpty()?"":"\n已有标签的图片会保留原有标注"));
    }
    AlertDialog show(){return show(navigation);}
    AlertDialog show(AssistDialogs.Navigator parent){
        navigation=parent;
        if(pane!=null){navigation.push(dialog);sizeGrid();return dialog;}
        buildQuickActions();
        for(int i=0;i<labels.size();i++){int index=i;Button button=AssistDialogs.button(activity,labels.get(i));
            if(onReview!=null)ActionStyle.compactSize(button,0,34);
            actions.addView(button,new LinearLayout.LayoutParams(-2,-2));
            button.setOnClickListener(v->{if(!attached.contains(index))dialog.dismiss();callbacks.get(index).accept(v);});
        }
        if(onReview!=null){
            actions.setPadding(0,Ui.dp(activity,6),0,0);
            Button confirm=AssistDialogs.button(activity,"核对");
            ActionStyle.primary(confirm);
            confirm.setOnClickListener(v->{if(pane==null&&navigation.top(dialog))onReview.run();});
            actions.addView(confirm,new LinearLayout.LayoutParams(-2,-2));
        }
        sync();navigation.push(dialog);
        sizeGrid();
        return dialog;
    }

    void sizeGrid(){
        if(pane!=null&&pane.fullScreen()){pane.fit();return;}
        int display=pane==null?images.size():thumbnails.getItemCount();
        grid.setVisibility(display==0?View.GONE:View.VISIBLE);
        AssistDialogs.fit(activity,dialog,grid,Ui.dp(activity,64),.9f);
        int columns=thumbnails.columns();
        long rows=(display+columns-1L)/columns;
        int content=(int)Math.min(Ui.dp(activity,activity.getResources().getConfiguration().screenHeightDp),
                rows*thumbnails.edge()+Math.max(0,rows-1)*thumbnails.gap());
        AssistDialogs.fit(activity,dialog,grid,content,.9f);
    }
}
