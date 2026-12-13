package com.animeshelf.app;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

final class ViewerStackStrip {
    interface SwitchVersion { void open(long id, int position); }

    private final Activity activity;
    private final LinearLayout shell;
    private final RecyclerView tiles;
    private final Versions versions = new Versions();
    private final LibraryQuery query;
    private final SwitchVersion switchVersion;
    private final AtomicInteger generation = new AtomicInteger();
    private StackRepository.VersionGroup current;
    private Models.MediaItem pending;
    private long[] pendingOrder;
    private Runnable coverChanged;
    private int selected = RecyclerView.NO_POSITION;
    private final CenteredStrip focus;
    private final android.widget.Button previous,next;
    private int requested=-1;
    private boolean controls = true;

    ViewerStackStrip(Activity activity, LinearLayout bottom, LibraryQuery query, SwitchVersion switchVersion) {
        this.activity = activity;
        this.query = query;
        this.switchVersion = switchVersion;
        shell = new LinearLayout(activity);
        shell.setBackgroundColor(0xbf172035);
        tiles = new RecyclerView(activity){
            @Override protected void onSizeChanged(int w,int h,int oldWidth,int oldHeight){
                super.onSizeChanged(w,h,oldWidth,oldHeight);
                if(w!=oldWidth&&focus!=null){
                    invalidateItemDecorations();
                    focus.center(selected);
                }
            }
        };
        tiles.setLayoutManager(new LinearLayoutManager(activity,RecyclerView.HORIZONTAL,false){
            @Override protected void calculateExtraLayoutSpace(@NonNull RecyclerView.State state,@NonNull int[] space){
                // Keep one neighbouring thumbnail ready even if the viewport is a single tile.
                space[0]=space[1]=getPaddingLeft()+Ui.dp(activity,64);
            }
        });
        tiles.setHasFixedSize(true);
        tiles.setItemAnimator(null);
        tiles.setAdapter(versions);
        focus=new CenteredStrip(tiles,Ui.dp(activity,56)+2*Ui.dp(activity,4),this::select);
        previous=arrow("‹",R.string.compare_previous,-1);
        next=arrow("›",R.string.compare_next,1);
        shell.addView(previous,new LinearLayout.LayoutParams(Ui.dp(activity,48),-1));
        shell.addView(tiles, new LinearLayout.LayoutParams(0, Ui.dp(activity, 64), 1));
        shell.addView(next,new LinearLayout.LayoutParams(Ui.dp(activity,48),-1));
        var cover=StackUi.action(activity,"设主图",()->{
            if(current!=null&&selected>=0)
                StackUi.cover(activity,current.id(),current.images().get(selected).id,query,coverChanged);
        });
        cover.setTextSize(13);
        cover.setPadding(0,0,0,0);
        cover.setMinWidth(0);
        cover.setMinimumWidth(0);
        int control=Math.max(Ui.dp(activity,48),(int)Math.ceil(cover.getPaint().measureText("设主图"))+Ui.dp(activity,4));
        shell.addView(cover,new LinearLayout.LayoutParams(control,-1));
        var grid=ToolbarIcons.button(activity,"grid","打开版本组网格",()->{
            if(current!=null)StackUi.openStackGrid(activity,current.id(),query);
        });
        shell.addView(grid,0,new LinearLayout.LayoutParams(control,-1));
        bottom.addView(shell,Math.max(0,bottom.getChildCount()-1),
                new LinearLayout.LayoutParams(-1,Ui.dp(activity,64)));
        shell.setVisibility(View.GONE);
    }

    private android.widget.Button arrow(String text,int description,int delta){
        var button=Ui.dialogActionButton(activity,text);
        button.setTextColor(android.graphics.Color.WHITE);
        button.setTextSize(24);
        button.setContentDescription(activity.getString(description));
        button.setOnClickListener(v->select(requested+delta));
        return button;
    }
    private void select(int position){
        if(current==null||position<0||position>=current.images().size())return;
        requested=position;
        arrows();
        switchVersion.open(current.images().get(position).id,position);
    }
    private void arrows(){
        previous.setEnabled(requested>0);
        next.setEnabled(current!=null&&requested+1<current.images().size());
    }
    void recenter(){requested=selected;focus.center(selected);arrows();}

    void onCoverChanged(Runnable callback){coverChanged=callback;}

    void load(Models.MediaItem image,int clickedPosition){
        load(image,clickedPosition,null);
    }

    void load(Models.MediaItem image, int clickedPosition,long[] orderedIds) {
        int token = generation.incrementAndGet();
        pending = null;
        pendingOrder = null;
        if (image == null || image.stackId == 0 || image.offline || image.video) {
            show(null, RecyclerView.NO_POSITION);
            return;
        }
        if(current!=null&&current.id()==image.stackId){
            int at=clickedPosition>=0&&clickedPosition<current.images().size()
                    &&current.images().get(clickedPosition).id==image.id?clickedPosition:indexOf(current,image.id);
            if(at>=0){show(current,at);return;}
        }
        if(current!=null)show(null,RecyclerView.NO_POSITION);
        if (!controls) {
            pending = image;
            pendingOrder = orderedIds;
            return;
        }
        TaskUi.interactionWorker.execute(() -> {
            if (generation.get() != token) return;
            StackRepository repository=new StackRepository(AppDatabase.get(activity));
            var bound=repository.bindOrdered(image.stackId,orderedIds,query);
            StackRepository.VersionGroup group=bound!=null?bound:
                    repository.groups(List.of(image.stackId),query).stream().findFirst().orElse(null);
            int position = indexOf(group, image.id);
            activity.runOnUiThread(() -> {
                if (generation.get() != token || activity.isFinishing() || activity.isDestroyed()) return;
                show(position < 0 ? null : group, position);
            });
        });
    }

    private static int indexOf(StackRepository.VersionGroup group, long id) {
        if (group != null) {
            for (int i = 0; i < group.images().size(); i++) {
                if (group.images().get(i).id == id) return i;
            }
        }
        return RecyclerView.NO_POSITION;
    }

    void controls(boolean visible) {
        controls = visible;
        if (visible && pending != null) load(pending, RecyclerView.NO_POSITION,pendingOrder);
        updateVisibility();
    }

    private void updateVisibility() { shell.setVisibility(controls && current != null ? View.VISIBLE : View.GONE); }

    void show(StackRepository.VersionGroup group, int position) {
        int previous = selected;
        selected = position;
        if (current != group) {
            int oldCount = versions.getItemCount();
            current = group;
            if (oldCount > 0) versions.notifyItemRangeRemoved(0, oldCount);
            if (current != null) versions.notifyItemRangeInserted(0, versions.getItemCount());

        } else if (position != previous) {
            versions.notifyItemChanged(previous, Boolean.TRUE);
            versions.notifyItemChanged(position, Boolean.TRUE);
        }
        recenter();
        updateVisibility();
    }

    private final class Versions extends RecyclerView.Adapter<Tile> {
        @Override public int getItemCount() { return current == null ? 0 : current.images().size(); }

        @NonNull @Override public Tile onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            Tile tile = new Tile(new FrameLayout(activity));
            tile.itemView.setOnClickListener(v -> {
                int position = tile.getBindingAdapterPosition();
                select(position);
            });
            return tile;
        }

        @Override public void onBindViewHolder(@NonNull Tile tile, int position, @NonNull List<Object> payloads) {
            if (payloads.isEmpty()) onBindViewHolder(tile, position);
            else bindState(tile, position);
        }

        @Override public void onBindViewHolder(@NonNull Tile tile, int position) {
            Models.MediaItem image = current.images().get(position);
            ThumbnailLoader.get(activity).load(image, tile.thumb, 192);
            bindState(tile, position);
        }

        private void bindState(Tile tile, int position) {
            Models.MediaItem image = current.images().get(position);
            boolean active = position == selected;
            boolean cover = image.id == current.cover();
            tile.itemView.setForeground(active ? tile.border : null);
            tile.itemView.setSelected(active);
            androidx.core.view.ViewCompat.setStateDescription(tile.itemView,activity.getString(
                    R.string.compare_jump,position+1,current.images().size(),image.name));
            tile.star.setVisibility(cover ? View.VISIBLE : View.GONE);
            tile.itemView.setContentDescription(image.name + (active ? "，当前版本" : "") + (cover ? "，主图" : ""));
        }

        @Override public void onViewRecycled(@NonNull Tile tile) {
            ThumbnailLoader.get(activity).cancel(tile.thumb);
        }
    }

    private final class Tile extends RecyclerView.ViewHolder {
        final ImageView thumb = new ImageView(activity);
        final TextView star = Ui.muted(activity, "★");
        final GradientDrawable border = new GradientDrawable();

        Tile(FrameLayout tile) {
            super(tile);
            int edge = Ui.dp(activity, 56);
            int margin = Ui.dp(activity, 4);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(edge, edge);
            params.setMargins(margin, margin, margin, margin);
            tile.setLayoutParams(params);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
            star.setTextColor(0xffffe08c);
            tile.addView(star);
            border.setColor(0);
            border.setStroke(Ui.dp(activity, 2), 0xffffffff);
        }
    }
}
