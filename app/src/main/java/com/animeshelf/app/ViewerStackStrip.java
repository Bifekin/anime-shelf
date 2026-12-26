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
    private final int ink;
    private final RecyclerView tiles;
    private final Versions versions = new Versions();
    private final LibraryQuery query;
    private final SwitchVersion switchVersion;
    private final AtomicInteger generation = new AtomicInteger();
    private StackRepository.VersionGroup current;
    private final ShuffleViewer shuffle;
    private ShuffleOrder boundOrder;
    private Models.MediaItem pending;
    private long[] pendingOrder;
    private Runnable coverChanged;
    private Runnable groupReady;
    private final android.widget.ImageButton cover;
    private Boolean primaryState;
    private int selected = RecyclerView.NO_POSITION;
    private final CenteredStrip focus;
    private final android.widget.Button previous,next;
    private int requested=-1;
    private boolean controls = true;
    private boolean enabled = true;

    ViewerStackStrip(Activity activity, LinearLayout bottom, LibraryQuery query, SwitchVersion switchVersion) {
        this.activity = activity;
        this.query = query;
        shuffle=activity instanceof ViewerActivity viewer ? viewer.shuffle : null;
        this.switchVersion = switchVersion;
        shell = new LinearLayout(activity);
        int surface=activity instanceof ViewerActivity viewer?viewer.barColor():GalleryTone.of(activity).viewerBar();
        ink=GalleryTone.barInk(surface);
        shell.setBackgroundColor(Ui.alpha(surface,232));
        tiles = new RecyclerView(activity){
            @Override protected void onSizeChanged(int w,int h,int oldWidth,int oldHeight){
                super.onSizeChanged(w,h,oldWidth,oldHeight);
                if(w!=oldWidth&&focus!=null){
                    invalidateItemDecorations();
                    focus.center(selected);
                }
            }
        };
        int stride=Ui.dp(activity,54)+2*Ui.dp(activity,3);
        tiles.setLayoutManager(new LinearLayoutManager(activity,RecyclerView.HORIZONTAL,false){
            @Override protected void calculateExtraLayoutSpace(@NonNull RecyclerView.State state,@NonNull int[] space){
                // Keep one neighbouring thumbnail ready even if the viewport is a single tile.
                space[0]=space[1]=getPaddingLeft()+stride;
            }
        });
        tiles.setHasFixedSize(true);
        tiles.setItemAnimator(null);
        tiles.setAdapter(versions);
        focus=new CenteredStrip(tiles,stride,this::select);
        focus.comparison=false;
        previous=arrow("‹",R.string.compare_previous,-1);
        next=arrow("›",R.string.compare_next,1);
        LinearLayout dock=new LinearLayout(activity){
            @Override protected void dispatchDraw(android.graphics.Canvas canvas){
                super.dispatchDraw(canvas);
                int line=Ui.dp(activity,1);
                canvas.drawRect(getWidth()-line,0,getWidth(),getHeight(),vertical);
                canvas.drawRect(0,getHeight()/2f,getWidth()-line,getHeight()/2f+line,horizontal);
            }
            final android.graphics.Paint vertical=divider(Ui.alpha(ink,38)),horizontal=divider(Ui.alpha(ink,26));
            private android.graphics.Paint divider(int color){
                var paint=new android.graphics.Paint();
                paint.setColor(color);
                return paint;
            }
        };
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setBackgroundColor(Ui.alpha(ink,14));
        var grid=ToolbarIcons.button(activity,"grid","打开版本组网格",()->{
            if(current!=null)StackUi.openStackGrid(activity,current.id(),query);
        });
        grid.setImageDrawable(new ToolbarIcons.Icon("grid",ink));
        cover=ToolbarIcons.button(activity,"starOutline","设为当前主图",()->{
            if(current==null||selected<0||requested!=selected)return;
            long id=current.images().get(selected).id;
            if(id!=current.cover())StackUi.cover(activity,current.id(),id,query,coverChanged);
        });
        for(var button:List.of(grid,cover)){
            ActionStyle.icon(button,ink);
            int x=Ui.dp(activity,11),y=Ui.dp(activity,8);
            button.setPadding(x,y,x,y);
            button.setScaleType(ImageView.ScaleType.FIT_CENTER);
            dock.addView(button,new LinearLayout.LayoutParams(-1,0,1));
        }
        // The standard grid and cover editor operate on a whole stack, outside a temporary round.
        if (shuffle==null) shell.addView(dock,new LinearLayout.LayoutParams(Ui.dp(activity,38),-1));
        shell.addView(previous,new LinearLayout.LayoutParams(Ui.dp(activity,26),-1));
        shell.addView(tiles,new LinearLayout.LayoutParams(0,Ui.dp(activity,64),1));
        shell.addView(next,new LinearLayout.LayoutParams(Ui.dp(activity,26),-1));
        shell.setId(R.id.viewerStackStrip);
        View info=bottom.findViewById(R.id.viewerInformation);
        int insertAt=info!=null&&info.getParent()==bottom
                ?bottom.indexOfChild(info)+1:Math.max(0,bottom.getChildCount()-1);
        bottom.addView(shell,insertAt,
                new LinearLayout.LayoutParams(-1,Ui.dp(activity,64)));
        shell.setVisibility(View.GONE);
    }

    private android.widget.Button arrow(String text,int description,int delta){
        var button=Ui.dialogActionButton(activity,text);
        button.setTextColor(ink);
        button.setTextSize(20);
        button.setPadding(0,0,0,0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setContentDescription(activity.getString(description));
        button.setOnClickListener(v->select(requested+delta));
        return button;
    }
    private void select(int position){
        if(current==null||position<0||position>=current.images().size())return;
        requested=position;
        arrows();
        switchVersion.open(shuffle!=null?shuffle.member(position):current.images().get(position).id,position);
    }
    private void arrows(){
        previous.setEnabled(requested>0);
        next.setEnabled(current!=null&&requested+1<current.images().size());
        previous.setAlpha(previous.isEnabled()?1f:.35f);
        next.setAlpha(next.isEnabled()?1f:.35f);
        if (shuffle!=null) return;
        boolean primary=current!=null&&selected>=0&&current.images().get(selected).id==current.cover();
        if(primaryState==null||primaryState!=primary){
            primaryState=primary;
            cover.setSelected(primary);
            int gold=ink==android.graphics.Color.WHITE?0xffffe08c:0xff8b5700;
            cover.setImageDrawable(new ToolbarIcons.Icon(primary?"star":"starOutline",primary?gold:ink));
            String hint=primary?"当前已是主图":"设为当前主图";
            cover.setContentDescription(hint);
            cover.setTooltipText(hint);
        }
        cover.setClickable(!primary&&requested==selected);
    }
    void recenter(){requested=selected;focus.center(selected);arrows();}

    void onCoverChanged(Runnable callback){coverChanged=callback;}
    void onGroupReady(Runnable callback){groupReady=callback;}

    List<Models.MediaItem> neighborVersions(int radius){
        if(!enabled||current==null||selected<0||radius<=0)return List.of();
        var images=current.images();
        List<Models.MediaItem> result=new java.util.ArrayList<>();
        for(int step=1;step<=radius&&step<images.size();step++){
            if(selected+step<images.size() && images.get(selected+step)!=null)result.add(images.get(selected+step));
            if(selected>=step && images.get(selected-step)!=null)result.add(images.get(selected-step));
        }
        return result;
    }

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
        if (shuffle!=null) {
            int size=shuffle.members(), at=shuffle.selected();
            if (size<2 || at<0) { show(null,RecyclerView.NO_POSITION); return; }
            if (current!=null && boundOrder==shuffle.state.order && current.id()==image.stackId
                    && current.images().size()==size && clickedPosition>=0) {
                show(current,at);
                return;
            }
            // Keep RecyclerView's full scroll range without materializing all the media objects.
            List<Models.MediaItem> window=new java.util.AbstractList<>() {
                @Override public int size() { return size; }
                @Override public Models.MediaItem get(int position) {
                    return shuffle.checked(shuffle.member(position));
                }
            };
            boundOrder=shuffle.state.order;
            show(new StackRepository.VersionGroup(image.stackId,0,window),at);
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

    void controls(boolean visible, boolean enabled) {
        boolean changed = this.enabled != enabled;
        this.enabled = enabled;
        controls = visible && enabled;
        if (controls && pending != null) load(pending, RecyclerView.NO_POSITION, pendingOrder);
        // Only a transient controls collapse keeps the row measured for its animation.
        if (controls || !enabled) updateVisibility();
        if (changed && current != null && groupReady != null) groupReady.run();
    }

    private void updateVisibility() { shell.setVisibility(controls && current != null ? View.VISIBLE : View.GONE); }

    void show(StackRepository.VersionGroup group, int position) {
        if (group==null) boundOrder=null;
        int previous = selected;
        selected = position;
        boolean newGroup=current!=group;
        if(newGroup){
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
        // Cached selections are retained by ViewerActivity.load after it updates gallery neighbors.
        if(newGroup&&group!=null&&groupReady!=null)groupReady.run();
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
            if (payloads.isEmpty() || shuffle!=null) onBindViewHolder(tile, position);
            else bindState(tile, position,current.images().get(position));
        }

        @Override public void onBindViewHolder(@NonNull Tile tile, int position) {
            if (shuffle!=null) {
                tile.itemView.setContentDescription(null);
                tile.itemView.setForeground(null);
                tile.star.setVisibility(View.GONE);
                tile.itemView.setEnabled(false);
                long id=shuffle.member(position);
                shuffle.thumbnail(tile.thumb,id,current.id(),image->{
                    if (current==null || position>=current.images().size() || shuffle.member(position)!=id) return;
                    tile.itemView.setEnabled(true);
                    ThumbnailLoader.get(activity).load(image,tile.thumb,192);
                    bindState(tile,position,image);
                });
                return;
            }
            Models.MediaItem image = current.images().get(position);
            ThumbnailLoader.get(activity).load(image, tile.thumb, 192);
            bindState(tile, position,image);
        }

        private void bindState(Tile tile, int position,Models.MediaItem image) {
            boolean active = position == selected;
            boolean cover = shuffle==null ? image.id == current.cover() : image.stackPrimary;
            tile.itemView.setForeground(active ? tile.border : null);
            tile.itemView.setSelected(active);
            androidx.core.view.ViewCompat.setStateDescription(tile.itemView,activity.getString(
                    R.string.compare_jump,position+1,current.images().size(),image.name));
            tile.star.setVisibility(cover ? View.VISIBLE : View.GONE);
            tile.itemView.setContentDescription(image.name + (active ? "，当前版本" : "") + (cover ? "，主图" : ""));
        }

        @Override public void onViewRecycled(@NonNull Tile tile) {
            if(shuffle!=null)shuffle.unbind(tile.thumb);
            ThumbnailLoader.get(activity).cancel(tile.thumb);
        }
    }

    private final class Tile extends RecyclerView.ViewHolder {
        final ImageView thumb = new ImageView(activity);
        final TextView star = Ui.muted(activity, "★");
        final GradientDrawable border = new GradientDrawable();

        Tile(FrameLayout tile) {
            super(tile);
            int edge = Ui.dp(activity, 54);
            int margin = Ui.dp(activity, 3);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(edge, edge);
            params.setMargins(margin, margin, margin, margin);
            tile.setLayoutParams(params);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(thumb, new FrameLayout.LayoutParams(-1, -1));
            star.setTextColor(0xffffe08c);
            tile.addView(star);
            border.setColor(0);
            border.setStroke(Ui.dp(activity, 2), ink);
        }
    }
}
