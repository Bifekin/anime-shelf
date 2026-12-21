package com.animeshelf.app;

import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.*;
import androidx.recyclerview.widget.GridLayoutManager;
import java.util.*;

import static android.view.ViewGroup.LayoutParams.*;
import static com.animeshelf.app.AssistMappingActivity.weight;

/** Shared, read-only window over validated pages. No gallery query or editable selection. */
final class MappingSamples {
    interface Guard {
        Models.MediaItem current(int position,java.util.function.BooleanSupplier stopped) throws java.io.IOException;
    }

    private final BaseGalleryActivity a;
    private final SearchStyle ui;
    private final AlertDialog panel;
    private final AssistThumbnailGrid grid;
    private final AssistThumbnailAdapter tiles;
    private final TextView count,more;
    private final Guard guard;
    private final int total;
    private final String description;
    private final Runnable invalidate;
    private final boolean confidence;
    private final Map<Long,Integer> scores=new HashMap<>();
    private final Runnable onClose;
    private Photo photo;
    private boolean closed;

    MappingSamples(AssistMappingActivity a,MappingIndex.Word word,MappingHits data,Runnable loadMore,Runnable onClose){
        this(a,a.ui,caption(a,word),relation(a.session.snapshot.link(word.key())),"本批样图",data.count(word.key()),
                (position,stop)->{
                    var page=data.samples(word.key(),position,1,stop);
                    return page.isEmpty()?null:page.get(0).item();
                },loadMore,onClose,a.batch::invalidate);
    }

    private static CharSequence caption(AssistMappingActivity a,MappingIndex.Word word){
        var target=a.session.snapshot.link(word.key()).effective();
        return a.rows.caption(word,"",target==null?null:target.name(),false);
    }
    private static String relation(MappingStore.Link link){
        return link.effective()==null?"未关联":(link.explicit()==null?"自动匹配":"手动关联")+"「"+link.effective().name()+"」";
    }

    MappingSamples(BaseGalleryActivity a,SearchStyle ui,CharSequence caption,String source,String description,int total,
                   Guard guard,Runnable loadMore,Runnable onClose,Runnable invalidate){
        this.a=a;
        this.ui=ui;
        this.guard=guard;
        this.total=total;
        this.description=description;
        this.invalidate=invalidate;
        this.onClose=onClose;
        confidence=a.getSharedPreferences("assist",0).getBoolean("showConfidence",true);
        var body=TagUi.column(a);
        body.setPadding(ui.dp(12),ui.dp(6),ui.dp(12),ui.dp(12));
        var top=ui.row();
        var title=ui.text("",17,ui.ink,false);
        title.setText(caption);
        title.setAccessibilityHeading(true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTooltipText(title.getText());
        top.addView(title,weight());
        ui.icon(top,"close","关闭样图",ui.ink,this::close);
        body.addView(top);
        var relation=ui.text(source,13,ui.muted,false);
        relation.setSingleLine();
        relation.setEllipsize(TextUtils.TruncateAt.END);
        relation.setTooltipText(source);
        body.addView(relation);
        var summary=ui.row();
        summary.setPadding(0,ui.dp(4),0,ui.dp(4));
        count=ui.text("正在读取"+description+"…",13,ui.ink,false);
        summary.addView(count,weight());
        more=ui.text("查看更多",14,ui.accent,false);
        more.setFocusable(true);
        ActionStyle.choice(more,false);
        more.setVisibility(View.INVISIBLE);
        more.setOnClickListener(v->{
            if(closed||!more.isEnabled())return;
            more.setEnabled(false);
            more.setText("读取中…");
            loadMore.run();
        });
        summary.addView(more);
        body.addView(summary);
        var line=new BrowseProgress(a);
        body.addView(line,MATCH_PARENT,BrowseProgress.height(a));
        grid=new AssistThumbnailGrid(a);
        grid.track(line);
        int width=a.getResources().getConfiguration().screenWidthDp;
        ((GridLayoutManager)grid.getLayoutManager()).setSpanCount(Math.max(3,Math.min(5,(width-48)/105)));
        tiles=new AssistThumbnailAdapter(grid,List.of(),false,id->false,id->false,scores::get,
                (position,ignored)->preview(position));
        grid.addRecyclerListener(holder->{
            var picture=((AssistThumbnailAdapter.Tile)holder).picture;
            ThumbnailLoader.get(a).cancel(picture);
            picture.setImageDrawable(null);
        });
        grid.setAdapter(tiles);
        body.addView(grid,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
        panel=new GalleryDialogBuilder(a).setView(body).create();
        panel.setOnDismissListener(d->close());
        panel.show();
        AssistDialogs.fit(a,panel,grid,ui.dp(56),.9f);
    }

    void append(List<Models.MediaItem> items,Map<Long,Integer> pageScores,boolean hasMore){
        if(closed||!panel.isShowing())return;
        var anchor=grid.anchor();
        if(confidence)scores.putAll(pageScores);
        tiles.append(items);
        int loaded=tiles.getItemCount();
        count.setText(loaded==0&&!hasMore?"暂无可查看的样图":description+"  "+loaded+" / "+total+" 张");
        more.setEnabled(hasMore);
        more.setText("查看更多");
        more.setVisibility(hasMore?View.VISIBLE:View.INVISIBLE);
        int rows=(loaded+tiles.columns()-1)/tiles.columns();
        int height=rows*tiles.edge()+Math.max(0,rows-1)*tiles.gap();
        AssistDialogs.fit(a,panel,grid,Math.max(ui.dp(48),height),.9f);
        if(anchor!=null)grid.restore(anchor,anchor.position());
    }

    void preview(int position){
        if(!closed&&photo==null&&position>=0&&position<tiles.getItemCount())photo=new Photo(position);
    }

    void close(){
        if(closed)return;
        closed=true;
        if(photo!=null)photo.close();
        panel.dismiss();
        grid.track(null);
        grid.setAdapter(null);
        tiles.items().clear();
        scores.clear();
        onClose.run();
    }

    /** Leave the grid attached at its exact offset. Only the current image can be decoded. */
    private final class Photo {
        private final Dialog window=new Dialog(a,android.R.style.Theme_Material_NoActionBar);
        private final ZoomImageView image=new ZoomImageView(a);
        private final ViewerPreviews previews=new ViewerPreviews(a,this::render,this::decode);
        private final TextView label,number,status;
        private volatile int position;

        Photo(int start){
            int bar=GalleryTone.of(a).viewerBar(),ink=GalleryTone.barInk(bar);
            var column=TagUi.column(a);
            column.setFitsSystemWindows(true);
            column.setBackgroundColor(Color.BLACK);
            var top=ui.row();
            top.setBackgroundColor(bar);
            ui.icon(top,"back","返回样图",ink,this::close);
            label=ui.text("",14,ink,true);
            label.setSingleLine();
            label.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            top.addView(label,weight());
            number=ui.text("",13,ink,false);
            number.setPadding(ui.dp(8),0,ui.dp(14),0);
            top.addView(number);
            column.addView(top);
            var stage=new FrameLayout(a);
            stage.addView(image,MATCH_PARENT,MATCH_PARENT);
            status=ui.text("",14,Color.WHITE,false);
            stage.addView(status,new FrameLayout.LayoutParams(WRAP_CONTENT,WRAP_CONTENT,Gravity.CENTER));
            column.addView(stage,new LinearLayout.LayoutParams(MATCH_PARENT,0,1));
            window.setContentView(column);
            window.setOnDismissListener(d->close());
            window.setOnKeyListener((d,key,e)->{
                if(key!=KeyEvent.KEYCODE_DPAD_LEFT&&key!=KeyEvent.KEYCODE_DPAD_RIGHT)return false;
                if(e.getAction()==KeyEvent.ACTION_UP)show(position+(key==KeyEvent.KEYCODE_DPAD_LEFT?-1:1));
                return true;
            });
            image.setOnSwipeListener(new ZoomImageView.OnSwipeListener(){
                public void onSwipeLeft(){show(position+1);}
                public void onSwipeRight(){show(position-1);}
            });
            previews.failure=key->status.setText("无法读取样图");
            window.show();
            show(start);
        }

        private void show(int index){
            if(!window.isShowing()||index<0||index>=tiles.getItemCount())return;
            position=index;
            var item=tiles.items().get(index);
            label.setText("");
            number.setText("");
            image.setContentDescription(null);
            image.setImageDrawable(null);
            status.setText("正在打开…");
            previews.retain(List.of(item));
            render();
        }

        private Bitmap decode(Models.MediaItem item)throws Exception{
            int requested=position;
            boolean valid;
            try{
                // Revalidate the original hit, including its media version and access, before decode.
                var current=guard.current(requested,()->position!=requested||previews.closed);
                valid=AutoTagStore.same(item,current)&&Objects.equals(item.hash,current.hash);
            }catch(java.util.concurrent.CancellationException cancelled){
                return null;
            }catch(java.io.IOException|RuntimeException changed){
                valid=false;
            }
            if(previews.closed||position!=requested||Thread.currentThread().isInterrupted())return null;
            if(valid)return previews.decode(item,null);
            // A changed scope invalidates the grid. Decode failures affect only the current photo.
            a.runOnUiThread(()->{
                if(photo!=this||requested!=position||tiles.items().get(position).id!=item.id)return;
                Ui.toast(a,"样图范围已变化，请重新查看");
                MappingSamples.this.close();
                invalidate.run();
            });
            return null;
        }

        private void render(){
            if(closed||!window.isShowing())return;
            var item=tiles.items().get(position);
            Bitmap bitmap=previews.get(item);
            if(bitmap==null)return;
            label.setText(item.name);
            Integer raw=scores.get(item.id);
            number.setText(String.format(Locale.getDefault(),"%s%d / %d",
                    raw==null?"":AssistRank.percent(raw)+"   ",position+1,tiles.getItemCount()));
            image.setContentDescription(item.name);
            status.setText("");
            image.setImageBitmap(bitmap);
        }

        private void close(){
            if(photo!=this)return;
            photo=null;
            previews.close();
            image.setImageDrawable(null);
            window.dismiss();
        }
    }
}
