package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class StackCoverQuickPicker {
    private final Activity owner;
    private final LibraryQuery query;
    private final List<StackRepository.VersionGroup> groups;
    private final Map<Long,Long> pending=new LinkedHashMap<>();
    private final AlertDialog dialog;
    private final TextView heading;
    private final ScrollView scroll;
    private final GridLayout images;
    private final Button previous,saveButton;
    private final int dialogWidth,columns,gap;
    private int position,cellSide;
    private boolean advancing;

    static void show(Activity activity,List<Long> stacks,LibraryQuery query){
        TaskUi.loadRead(activity,"读取版本组",()->new StackRepository(AppDatabase.get(activity)).groups(stacks,query),
                groups->{
                    if(groups.isEmpty())Ui.toast(activity,"没有可快选的版本组");
                    else new StackCoverQuickPicker(activity,query,groups).show();
                });
    }

    private ShuffleGrant grant;
    static void show(Activity owner,List<Long> stacks,LibraryQuery query,ShuffleGrant grant){
        TaskUi.loadRead(owner,"读取版本组",()->{
            var groups=new StackRepository(AppDatabase.get(owner)).groups(stacks,query);
            if(groups.size()!=stacks.size())throw ShuffleSelection.Batch.changed();
            var approved=new java.util.HashSet<>(grant);
            for(var group:groups)for(var item:group.images())
                if(!approved.contains(item.id))throw ShuffleGrant.incomplete();
            grant.verify(owner);
            return groups;
        },groups->{
            var picker=new StackCoverQuickPicker(owner,query,groups);
            picker.grant=grant;
            picker.show();
        });
    }

    private StackCoverQuickPicker(Activity owner,LibraryQuery query,List<StackRepository.VersionGroup> groups){
        this.owner=owner;
        this.query=query;
        this.groups=groups;
        int screenWidth=owner.getResources().getConfiguration().screenWidthDp;
        dialogWidth=Ui.dp(owner,Math.min(screenWidth-24,640));
        columns=screenWidth>=600?3:2;
        gap=Ui.dp(owner,8);
        LinearLayout body=TagUi.column(owner);
        int padding=Ui.dp(owner,12);
        body.setPadding(padding,Ui.dp(owner,8),padding,Ui.dp(owner,8));
        dialog=new GalleryDialogBuilder(owner).setView(body).create();

        LinearLayout titleRow=new LinearLayout(owner);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=Ui.title(owner,"逐组快选主图",16);
        titleRow.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        titleRow.addView(ToolbarIcons.button(owner,"close","关闭快选",dialog::dismiss));
        body.addView(titleRow);

        heading=Ui.muted(owner,"");
        heading.setSingleLine(true);
        heading.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        heading.setPadding(0,0,0,Ui.dp(owner,6));
        body.addView(heading);

        scroll=new ScrollView(owner);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        images=new GridLayout(owner);
        images.setColumnCount(columns);
        scroll.addView(images,new FrameLayout.LayoutParams(-1,-2));
        cellSide=sideForWidth(dialogWidth-2*padding);
        scroll.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
            if(right-left!=oldRight-oldLeft)scroll.post(this::resizePreviews);
        });

        LinearLayout actions=new SearchWrap(owner,Gravity.END);
        body.addView(actions,new LinearLayout.LayoutParams(-1,-2));
        previous=Ui.dialogActionButton(owner,"上一组");
        previous.setOnClickListener(v->{
            if(!advancing&&position>0){position--;render();}
        });
        Button skip=Ui.dialogActionButton(owner,"跳过");
        skip.setOnClickListener(v->{
            if(advancing)return;
            pending.remove(groups.get(position).id());
            next();
        });
        saveButton=Ui.button(owner,"完成并保存");
        ActionStyle.primary(saveButton);
        saveButton.setOnClickListener(v->save());
        for(Button action:List.of(previous,skip,saveButton)){
            ActionStyle.compactSize(action,48,36);
            actions.addView(action,new LinearLayout.LayoutParams(-2,-2));
        }
    }

    private void show(){
        dialog.show();
        render();
    }

    private int sideForWidth(int width){
        return Math.max(1,(width-gap*(columns-1))/columns);
    }

    private void resizePreviews(){
        if(!dialog.isShowing()||scroll.getWidth()==0)return;
        int side=sideForWidth(scroll.getWidth()-scroll.getPaddingLeft()-scroll.getPaddingRight());
        if(side==cellSide)return;
        cellSide=side;
        for(int i=0;i<images.getChildCount();i++){
            if(!(images.getChildAt(i) instanceof LinearLayout tile))continue;
            View preview=tile.getChildAt(0);
            ViewGroup.LayoutParams size=preview.getLayoutParams();
            size.height=cellSide;
            preview.setLayoutParams(size);
        }
        fitWindow();
    }

    private void fitWindow(){
        Window window=dialog.getWindow();
        if(window==null)return;
        int heightCap=Ui.dp(owner,owner.getResources().getConfiguration().screenHeightDp*.9f);
        LinearLayout.LayoutParams area=(LinearLayout.LayoutParams)scroll.getLayoutParams();
        area.height=ViewGroup.LayoutParams.WRAP_CONTENT;
        area.weight=0;
        scroll.setLayoutParams(area);
        View decor=window.getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(dialogWidth,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightCap,View.MeasureSpec.AT_MOST));
        int height=Math.min(heightCap,decor.getMeasuredHeight());
        area.height=0;
        area.weight=1;
        scroll.setLayoutParams(area);
        window.setLayout(dialogWidth,height);
    }

    private void render(){
        StackRepository.VersionGroup group=groups.get(position);
        String path=group.images().get(0).relativePath;
        heading.setText("第 "+(position+1)+" / "+groups.size()+" 组 · "+(TextUtils.isEmpty(path)?"存储根目录":path));
        images.removeAllViews();
        long current=pending.getOrDefault(group.id(),group.cover());
        int index=0;
        for(Models.MediaItem image:group.images()){
            LinearLayout tile=TagUi.column(owner);
            FrameLayout preview=new FrameLayout(owner);
            Ui.bg(preview,owner.getColor(R.color.surface),4);
            preview.setClipToOutline(true);
            preview.addView(StackUi.thumbnail(owner,image,480),new FrameLayout.LayoutParams(-1,-1));
            tile.addView(preview,new LinearLayout.LayoutParams(-1,cellSide));
            if(image.id==current){
                TextView badge=ThumbnailDecorations.stackBadge(preview);
                ThumbnailDecorations.bindStackBadge(badge,cellSide,"★",true,false);
            }
            TextView filename=Ui.muted(owner,image.name);
            filename.setTextColor(owner.getColor(R.color.text));
            filename.setSingleLine(true);
            filename.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            filename.setPadding(0,Ui.dp(owner,3),0,0);
            tile.addView(filename,new LinearLayout.LayoutParams(-1,-2));

            TextView details=Ui.muted(owner,image.width+" × "+image.height+" · "+Ui.size(image.size)
                    +"\n"+Ui.date(image.dateModified));
            details.setTextSize(11);
            details.setMaxLines(2);
            details.setEllipsize(TextUtils.TruncateAt.END);
            tile.addView(details,new LinearLayout.LayoutParams(-1,-2));
            images.addView(tile,cell(index++));
            tile.setOnClickListener(v->{
                if(advancing)return;
                if(image.id==group.cover())pending.remove(group.id());
                else pending.put(group.id(),image.id);
                updateButtons();
                advancing=true;
                tile.setAlpha(.65f);
                tile.postDelayed(()->{
                    advancing=false;
                    if(dialog.isShowing())next();
                },100);
            });
        }
        // Reserve the third column on tablets even when a stack only has two versions.
        while(index<columns)images.addView(new Space(owner),cell(index++));
        scroll.scrollTo(0,0);
        updateButtons();
        fitWindow();
        ThumbnailLoader thumbnails=ThumbnailLoader.get(owner);
        for(int i=position+1;i<Math.min(groups.size(),position+3);i++)
            for(Models.MediaItem image:groups.get(i).images())thumbnails.prefetch(image,480);
    }

    private GridLayout.LayoutParams cell(int index){
        int column=index%columns;
        GridLayout.LayoutParams params=new GridLayout.LayoutParams(GridLayout.spec(index/columns),
                GridLayout.spec(column,GridLayout.FILL,1f));
        params.width=0;
        params.height=ViewGroup.LayoutParams.WRAP_CONTENT;
        params.setMarginStart(column==0?0:gap/2);
        params.setMarginEnd(column==columns-1?0:gap-gap/2);
        params.topMargin=0;
        params.bottomMargin=Ui.dp(owner,10);
        return params;
    }

    private void updateButtons(){
        boolean canGoBack=position>0;
        previous.setEnabled(canGoBack);
        previous.setAlpha(canGoBack?1f:.4f);
        saveButton.setText(pending.isEmpty()?"完成并保存":"完成并保存 ("+pending.size()+")");
    }

    private void next(){
        if(position+1==groups.size())save();
        else{position++;render();}
    }

    private void save(){
        if(!dialog.isShowing())return;
        dialog.dismiss();
        if(pending.isEmpty())return;
        Map<Long,Long> changes=Map.copyOf(pending);
        TaskUi.load(owner,"保存主图",()->{
            if(grant!=null)grant.verify(owner);
            new StackRepository(AppDatabase.get(owner)).covers(changes,query);
            StackRepository.changed(owner);
            return changes.size();
        },count->Ui.toast(owner,"已更新 "+count+" 组主图"));
    }
}
