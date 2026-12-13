package com.animeshelf.app;

import android.app.AlertDialog;
import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.SimilarReview.Annotations;
import com.animeshelf.app.SimilarReview.Candidate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Two equal-width columns. Only the visible comparison cards own thumbnail requests. */
final class StackComparisonAdapter extends RecyclerView.Adapter<StackComparisonAdapter.Card> {
    private final Activity owner;
    private final Consumer<MediaItem> openPreview;
    private final LongConsumer choose;
    private final int height;
    private List<Candidate> items=List.of();
    private Map<Long,Annotations> annotations=Map.of();
    private Set<String> keptTags=Set.of(), keptAlbums=Set.of();
    private long selected;
    private boolean keptFavorite;
    private int keptRating;
    private boolean automatic;
    private boolean enabled;

    StackComparisonAdapter(Activity activity,LongConsumer choose,Consumer<MediaItem> preview,int height){
        owner=activity;
        openPreview=preview;
        this.choose=choose;
        this.height=height;
        setHasStableIds(true);
    }

    void replace(List<Candidate> next,Map<Long,Annotations> details){
        int old=items.size();
        items=List.of();
        if(old>0)notifyItemRangeRemoved(0,old);
        items=next;
        annotations=details;
        if(!items.isEmpty())notifyItemRangeInserted(0,items.size());
    }

    void select(long id,boolean byDefault){
        selected=id;
        for(Candidate candidate:items){
            MediaItem kept=candidate.image();
            if(kept.id==id){
                keptFavorite=kept.favorite;
                keptRating=kept.rating;
                break;
            }
        }
        automatic=byDefault;
        Annotations keep=annotations.get(id);
        keptTags=new HashSet<>(keep.tags());
        keptAlbums=new HashSet<>(keep.albums());
        notifyItemRangeChanged(0,items.size(),Boolean.TRUE);
    }

    void enabled(boolean value){enabled=value;}
    @Override public long getItemId(int position){return items.get(position).image().id;}
    @Override public int getItemCount(){return items.size();}

    @NonNull @Override public Card onCreateViewHolder(@NonNull ViewGroup parent,int type){
        return new Card(new LinearLayout(owner));
    }

    @Override public void onBindViewHolder(@NonNull Card card,int position){
        Candidate candidate=items.get(position);
        MediaItem image=candidate.image();
        String path=image.relativePath;
        if(TextUtils.isEmpty(path)){
            path=TextUtils.isEmpty(image.documentParent)?new java.io.File(image.path).getParent():image.documentParent;
        }
        String volume="primary".equalsIgnoreCase(image.volume)?"内部存储":image.volume;
        String directory=volume+(TextUtils.isEmpty(path)?"":" / "+path);
        card.path.setText(directory);
        card.name.setText(image.name);
        card.spec.setText(image.width+" × "+image.height+" · "+Ui.size(image.size));
        card.stats.setText(candidate.tagCount()+" 标签 · "+annotations.get(image.id).albums().size()+" 相册"
                +"\n"+(image.favorite?"已收藏":"未收藏")+" · "+(image.rating>0?image.rating+" 星":"未评分"));
        card.itemView.setOnClickListener(v->{if(enabled)choose.accept(image.id);});
        card.itemView.setOnLongClickListener(v->{
            if(enabled)openPreview.accept(image);
            return true;
        });
        ThumbnailLoader.get(owner).load(image,card.preview,480);
        bindSelection(card,image);
    }

    @Override public void onBindViewHolder(@NonNull Card card,int position,@NonNull List<Object> payloads){
        if(payloads.isEmpty())onBindViewHolder(card,position);
        else bindSelection(card,items.get(position).image());
    }

    private void bindSelection(Card card,MediaItem image){
        boolean keep=image.id==selected;
        card.itemView.setSelected(keep);
        card.outline.setStroke(dp(keep?2.5f:1),owner.getColor(keep?R.color.dialog_action:R.color.line));
        card.badge.setVisibility(keep?View.VISIBLE:View.GONE);
        card.badge.setText(automatic?"✓ 默认保留":"✓ 保留这张");
        card.changes.removeAllViews();
        Annotations details=annotations.get(image.id);
        List<String> additions=new ArrayList<>();
        if(!keep){
            for(String tag:details.tags())if(!keptTags.contains(tag))additions.add("+"+tag);
            for(String album:details.albums())if(!keptAlbums.contains(album))additions.add("+相册 · "+album);
            if(image.favorite&&!keptFavorite)additions.add("+收藏");
            if(image.rating>keptRating)additions.add("评分提升至 "+image.rating+" 星");
        }
        for(int i=0;i<Math.min(2,additions.size());i++){
            TextView chip=Ui.muted(owner,additions.get(i));
            chip.setTextColor(owner.getColor(R.color.dialog_action));
            chip.setPadding(dp(5),dp(2),dp(5),dp(2));
            chip.setSingleLine(true);
            chip.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            Ui.bg(chip,Ui.alpha(owner.getColor(R.color.dialog_action),32),6);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);
            lp.topMargin=dp(3);
            card.changes.addView(chip,lp);
        }
        if(additions.size()>2||image.name.length()>20||card.path.getText().length()>28){
            TextView more=Ui.muted(owner,owner.getString(R.string.stack_detail)+" ("+additions.size()+")");
            more.setMinHeight(dp(48));
            more.setGravity(Gravity.CENTER_VERTICAL);
            more.setOnClickListener(v->{
                if(enabled)new AlertDialog.Builder(owner).setTitle(R.string.stack_detail)
                        .setMessage(card.path.getText()+"\n"+image.name+"\n"+String.join("\n",additions))
                        .setPositiveButton(android.R.string.ok,null).show();
            });
            card.changes.addView(more);
        }
        card.itemView.setContentDescription((keep?"已选为保留图，":"")+card.path.getText()+image.name
                +"，"+card.spec.getText()+"，"+card.stats.getText()+"，点按选择，长按查看大图");
    }

    @Override public void onViewRecycled(@NonNull Card card){
        ThumbnailLoader.get(owner).cancel(card.preview);
    }

    private int dp(float value){return Ui.dp(owner,value);}

    final class Card extends RecyclerView.ViewHolder {
        final GradientDrawable outline=Ui.roundRect(owner.getColor(R.color.surface2),dp(10));
        final ImageView preview=new ImageView(owner);
        final TextView badge=Ui.title(owner,"",12);
        final TextView path=Ui.title(owner,"",13);
        final TextView name=Ui.muted(owner,"");
        final TextView spec=Ui.muted(owner,"");
        final TextView stats=Ui.muted(owner,"");
        final LinearLayout changes=new LinearLayout(owner);

        Card(LinearLayout root){
            super(root);
            RecyclerView.LayoutParams cell=new RecyclerView.LayoutParams(-1,-2);
            cell.setMargins(dp(4),dp(4),dp(4),dp(4));
            root.setLayoutParams(cell);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(outline);
            root.setPadding(dp(7),dp(7),dp(7),dp(9));
            root.setFocusable(true);
            FrameLayout frame=new FrameLayout(owner);
            Ui.bg(frame,owner.getColor(R.color.ink),6);
            frame.setClipToOutline(true);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            frame.addView(preview,new FrameLayout.LayoutParams(-1,-1));
            badge.setTextColor(Color.WHITE);
            badge.setPadding(dp(6),dp(3),dp(6),dp(3));
            Ui.bg(badge,0xe6283566,6);
            frame.addView(badge,new FrameLayout.LayoutParams(-2,-2,Gravity.START|Gravity.TOP));
            root.addView(frame,new LinearLayout.LayoutParams(-1,height));
            path.setMaxLines(2);
            path.setPadding(0,dp(6),0,dp(2));
            path.setEllipsize(TextUtils.TruncateAt.END);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setTextColor(owner.getColor(R.color.text));
            stats.setPadding(0,dp(4),0,0);
            for(TextView label:List.of(spec,stats,badge)){
                label.setMaxLines(label==stats?3:label==spec?2:1);
                label.setEllipsize(TextUtils.TruncateAt.END);
            }
            changes.setOrientation(LinearLayout.VERTICAL);
            for(View v:List.of(path,name,spec,stats,changes))root.addView(v,new LinearLayout.LayoutParams(-1,-2));
        }
    }
}
