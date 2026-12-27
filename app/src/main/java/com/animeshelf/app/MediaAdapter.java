package com.animeshelf.app;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MediaAdapter extends BaseAdapter {
    private static final java.util.regex.Pattern EMULATED_ROOT=java.util.regex.Pattern.compile("^/storage/emulated/[0-9]+/");
    static final int OFFLINE_PLACEHOLDER_COLOR=0xff252936;
    private static final long ASYNC_FADE_MS=120L;

    public static final class FadeImageView extends ImageView {
        private boolean pendingAsyncFade;
        private ObjectAnimator fadeAnimator;

        FadeImageView(Context context){
            super(context);
        }

        private void cancelFade(){
            if(fadeAnimator!=null){
                fadeAnimator.cancel();
                fadeAnimator=null;
            }
        }

        public void prepareForBind(boolean expectAsync){
            cancelFade();
            setAlpha(1f);
            pendingAsyncFade=expectAsync;
        }

        private boolean scrolling(){
            if(!(getParent() instanceof View tile))return false;
            // Info rows wrap the same thumbnail tile in an extra FrameLayout.
            var host=tile.getParent();
            if(host instanceof MediaInfoRow row)host=row.getParent();
            if(!(host instanceof androidx.recyclerview.widget.RecyclerView grid))return false;
            if(grid.getScrollState()!=androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE)return true;
            if(grid instanceof com.animeshelf.app.grid.MediaRecyclerView media){
                var thumb=media.touchOverlay();
                return thumb!=null&&(thumb.isDragging()||thumb.isSeeking());
            }
            return false;
        }

        @Override
        public void setImageBitmap(Bitmap bm){
            super.setImageBitmap(bm);
            if(pendingAsyncFade&&bm!=null){
                pendingAsyncFade=false;
                cancelFade();
                if(isAttachedToWindow()&&!scrolling()&&android.animation.ValueAnimator.areAnimatorsEnabled()){
                    setAlpha(0f);
                    fadeAnimator=ObjectAnimator.ofFloat(this,View.ALPHA,0f,1f);
                    fadeAnimator.setDuration(ASYNC_FADE_MS);
                    fadeAnimator.start();
                }else{
                    setAlpha(1f);
                }
            }else{
                pendingAsyncFade=false;
                if(getAlpha()!=1f||fadeAnimator!=null){
                    cancelFade();
                    setAlpha(1f);
                }
            }
        }

        @Override
        protected void onDetachedFromWindow(){
            cancelFade();
            setAlpha(1f);
            pendingAsyncFade=false;
            super.onDetachedFromWindow();
        }
    }

    static final class CellHolder {
        final ImageView image;
        final View overlay;
        final TextView filename;
        final TextView badge;
        CellHolder(View v){
            image=v.findViewById(R.id.image);
            overlay=v.findViewById(R.id.selectionOverlay);
            filename=v.findViewById(R.id.mediaFilename);
            badge=v.findViewById(R.id.imageSearchOriginalBadge);
        }
    }

    private final Context context;
    private final ThumbnailLoader loader;
    private final SharedPreferences displayPrefs;
    private final SharedPreferences.OnSharedPreferenceChangeListener displayListener=(pref,k)->refreshDisplayPrefs();
    private final boolean animatePress;
    private boolean showShortPaths;
    private boolean fitCenter;
    private MediaOverlay overlay;
    private java.util.Map<Long,String> badgeLabels;
    private final List<Models.MediaItem> items = new ArrayList<>();
    final StackSelection selected = new StackSelection();
    java.util.function.Function<Set<Long>,List<Long>> selectionOrder;
    private boolean selectionMode;
    public long dataVersion;

    public MediaAdapter(Context context) {
        this(context,true);
    }

    public MediaAdapter(Context context,boolean animatePress) {
        this.context = context;
        this.loader = ThumbnailLoader.get(context);
        this.displayPrefs = context.getSharedPreferences("display",0);
        this.animatePress = animatePress;
        this.displayPrefs.registerOnSharedPreferenceChangeListener(displayListener);
        refreshDisplayPrefs();
    }

    public static ImageView upgradeFadeImage(View root){
        View existing=root.findViewById(R.id.image);
        if(existing instanceof FadeImageView)return (FadeImageView)existing;
        if(existing instanceof ImageView&&existing.getParent() instanceof ViewGroup){
            ImageView old=(ImageView)existing;
            ViewGroup parent=(ViewGroup)old.getParent();
            int index=parent.indexOfChild(old);
            FadeImageView upgraded=new FadeImageView(old.getContext());
            upgraded.setId(old.getId());
            upgraded.setScaleType(old.getScaleType());
            upgraded.setContentDescription(old.getContentDescription());
            upgraded.setLayoutParams(old.getLayoutParams());
            parent.removeViewAt(index);
            parent.addView(upgraded,index);
            return upgraded;
        }
        return existing instanceof ImageView?(ImageView)existing:null;
    }

    public void refreshDisplayPrefs(){
        fitCenter=MediaPresentation.flag(displayPrefs,"fit",false);
        overlay=MediaOverlay.read(displayPrefs);
    }

    public boolean isFitCenter(){return fitCenter;}
    public MediaOverlay mediaOverlay(){return overlay;}
    public boolean isShowFilenames(){return (overlay.captions()&MediaOverlay.NAME)!=0;}
    public boolean isShowShortPaths(){return showShortPaths;}

    public static int thumbBucket(int side){
        if(side<=200)return 200;
        if(side<=360)return 320;
        return 512;
    }

    public void showShortPaths(boolean enabled){
        showShortPaths=enabled;
    }

    public void setBadgeLabels(java.util.Map<Long,String> labels){
        badgeLabels=labels;
    }

    public static String shortPath(Models.MediaItem item){
        String path=item.path;
        if(path!=null&&!path.isEmpty())return EMULATED_ROOT.matcher(path).replaceFirst("");
        String folder=item.relativePath;
        if(folder==null||folder.isEmpty())return item.name;
        return folder.endsWith("/")?folder+item.name:folder+"/"+item.name;
    }

    public void setItems(List<Models.MediaItem> list) {
        selected.clear();
        replaceWindow(list);
    }

    void replaceWindow(List<Models.MediaItem> list){
        items.clear();
        if(list!=null)items.addAll(list);
        dataVersion++;
        notifyDataSetChanged();
    }

    public void refreshRows(java.util.Map<Long,Models.MediaItem> rows,java.util.Set<Long> remove){
        items.removeIf(item->remove.contains(item.id));selected.removeAll(remove);
        for(int i=0;i<items.size();i++){Models.MediaItem newer=rows.get(items.get(i).id);if(newer!=null)items.set(i,newer);}dataVersion++;notifyDataSetChanged();
    }
    public void append(List<Models.MediaItem> page){items.addAll(page);dataVersion++;notifyDataSetChanged();}

    public List<Models.MediaItem> getItems() {
        return items;
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public void setSelectionMode(boolean mode) {
        selectionMode = mode;
        if (!mode) selected.clear();
        notifyDataSetChanged();
    }

    public void toggle(long id) {
        if (selected.contains(id)) selected.remove(id);
        else selected.add(id);
        notifyDataSetChanged();
    }

    public boolean isSelected(long id) {
        return selected.contains(id);
    }
    public void toggleFromTap(long id){toggle(id);if(selected.isEmpty())setSelectionMode(false);}

    public Set<Long> getSelected() {
        return selected;
    }
    public boolean removeSubmittedSelection(Set<Long> ids){
        if(!selectionMode||!selected.removeAll(ids))return false;
        setSelectionMode(!selected.isEmpty());
        return true;
    }

    public List<Long> getSelectedList() {
        if(selectionOrder!=null)return selected.snapshot(selectionOrder.apply(selected));
        List<Long> ordered=new ArrayList<>();Set<Long> seen=new HashSet<>();for(Models.MediaItem item:items)if(selected.contains(item.id)){ordered.add(item.id);seen.add(item.id);}for(long id:selected)if(!seen.contains(id))ordered.add(id);return selected.snapshot(ordered);
    }

    public void clearSelection() {
        selected.clear();
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return items.size();
    }

    @Override
    public Models.MediaItem getItem(int position) {
        return items.get(position);
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id;
    }

    @Override
    public void notifyDataSetChanged() {
        refreshDisplayPrefs();
        super.notifyDataSetChanged();
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View v = convertView;
        CellHolder holder;
        if (v == null) {
            v = LayoutInflater.from(context).inflate(R.layout.item_media, parent, false);
            upgradeFadeImage(v);
            holder = new CellHolder(v);
            v.setTag(R.id.image, holder);
            if (animatePress) ThumbnailPress.attach(v, holder.image);
            ThumbnailDecorations.initialize(v);
        } else {
            Object cached = v.getTag(R.id.image);
            holder = cached instanceof CellHolder ? (CellHolder) cached : new CellHolder(v);
            if (!(cached instanceof CellHolder)) v.setTag(R.id.image, holder);
        }
        int side = context.getResources().getDisplayMetrics().widthPixels;
        if (parent instanceof android.widget.GridView) {
            android.widget.GridView grid = (android.widget.GridView) parent;
            int columns = Math.max(1, grid.getNumColumns());
            side = ThumbnailDecorations.side(grid, columns);
            int targetH = Math.max(Ui.dp(context, 40), side);
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (!(lp instanceof android.widget.AbsListView.LayoutParams) || lp.height != targetH) {
                v.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, targetH));
            }
        }
        Models.MediaItem item = getItem(position);
        v.setTag(item.id);
        v.setContentDescription(item.name);
        ImageView image = holder.image;
        ThumbnailPress.reset(image);
        image.setAlpha(1f);
        ImageView.ScaleType targetScale = fitCenter ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP;
        if (image.getScaleType() != targetScale) image.setScaleType(targetScale);
        if (item.offline) {
            if (image instanceof FadeImageView) ((FadeImageView) image).prepareForBind(false);
            loader.cancel(image);
            image.setImageDrawable(new ColorDrawable(context.getColor(R.color.media_offline)));
        } else {
            loader.load(item, image, thumbBucket(side));
        }
        boolean showFilenames=isShowFilenames();
        ThumbnailDecorations.bind(v, item, side, !showFilenames && !showShortPaths, true);
        TextView filename = holder.filename;
        if (showFilenames || showShortPaths) {
            String caption = item.name;
            if (showShortPaths) {
                caption = shortPath(item);
                int slash = caption.lastIndexOf('/');
                if (showFilenames && slash >= 0) caption = caption.substring(0, slash + 1) + "\n" + item.name;
            }
            filename.setText(caption);
            filename.setVisibility(View.VISIBLE);
        } else {
            filename.setText(item.name);
            if (filename.getVisibility() != View.GONE) filename.setVisibility(View.GONE);
        }
        if (holder.badge != null && badgeLabels != null) {
            String badgeText = badgeLabels.get(item.id);
            if (badgeText != null && !badgeText.isEmpty()) {
                holder.badge.setText(badgeText);
                if (holder.badge.getVisibility() != View.VISIBLE) holder.badge.setVisibility(View.VISIBLE);
            } else {
                if (holder.badge.getVisibility() != View.GONE) holder.badge.setVisibility(View.GONE);
            }
        }
        boolean sel = selectionMode && selected.contains(item.id);
        holder.overlay.setVisibility(sel ? View.VISIBLE : View.GONE);
        v.setSelected(sel);
        v.setActivated(sel);
        return v;
    }
}
