package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContentValues;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.util.*;

final class MediaDetails {
    private static final int[] GROUP_COLORS = {
            0xFF5C6BC0, 0xFF26A69A, 0xFFAB47BC, 0xFFEC407A, 0xFF42A5F5, 0xFFFFA726
    };
    static final int TONE_NORMAL = 0;
    static final int TONE_MUTED = 1;
    static final int TONE_WARM = 2;

    static final class DetailRow {
        final String key;
        final String label;
        final String value;
        final int tone;

        DetailRow(String key, String label, String value, int tone) {
            this.key = key;
            this.label = label;
            this.value = value;
            this.tone = tone;
        }
    }

    final String name,basic,advanced;
    final long mediaId;
    final boolean video;
    final String mediaPath,xmpPath;
    final List<DetailRow> basicRows;
    final List<DetailRow> advancedRows;
    final String folderKey,folderLabel;
    final List<Models.Tag> tagObjects;
    final int[] palette;
    final AiMetadataParser.AiParams aiParams;
    final List<String> sourceUrls;

    private MediaDetails(long mediaId,boolean video,String name,String basic,String advanced,
                         String mediaPath,String xmpPath,
                         List<DetailRow> basicRows,List<DetailRow> advancedRows,
                         String folderKey,String folderLabel,
                         List<Models.Tag> tagObjects,int[] palette,
                         AiMetadataParser.AiParams aiParams,List<String> sourceUrls){
        this.mediaId=mediaId;this.name=name;this.basic=basic;this.advanced=advanced;
        this.video=video;
        this.mediaPath=mediaPath==null?"":mediaPath;
        this.xmpPath=xmpPath==null?"":xmpPath;
        this.basicRows=basicRows==null?Collections.emptyList():basicRows;
        this.advancedRows=advancedRows==null?Collections.emptyList():advancedRows;
        this.folderKey=folderKey==null?"":folderKey;
        this.folderLabel=folderLabel==null?"":folderLabel;
        this.tagObjects=tagObjects==null?Collections.emptyList():tagObjects;
        this.palette=palette==null?new int[0]:palette;
        this.aiParams=aiParams;
        this.sourceUrls=sourceUrls==null?Collections.emptyList():sourceUrls;
    }

    static long fileSize(Context context,Models.MediaItem item){
        if(item.path!=null&&!item.path.isEmpty()){
            File file=new File(item.path);
            if(file.isFile())return file.length();
        }
        try(AssetFileDescriptor descriptor=context.getContentResolver().openAssetFileDescriptor(Uri.parse(item.uri),"r")){
            return descriptor==null?0:Math.max(0,descriptor.getLength());
        }catch(Exception unavailable){return 0;}
    }

    static long repairSize(Context context,AppDatabase db,Models.MediaItem item){
        if(item.size>0)return item.size;
        long size=fileSize(context,item);
        if(size>0){
            ContentValues values=new ContentValues();values.put("size",size);
            db.getWritableDatabase().update("media",values,"id=? AND uri=? AND size<=0 AND deleted=0",
                    new String[]{""+item.id,item.uri});
        }
        return size;
    }

    static void show(Activity activity,long id){show(activity,id,LibraryQuery.parse(activity.getIntent().getStringExtra("query")));}

    static void show(Activity activity,long id,LibraryQuery scope){
        SearchEvidence request=SearchEvidence.get(activity.getIntent());
        TaskUi.load(activity,activity.getString(R.string.details_loading),()->{
            AppDatabase db=AppDatabase.get(activity);
            Models.MediaItem item=db.getMedia(id);
            if(item==null)throw new IOException(activity.getString(R.string.details_unreadable));
            if(item.stackId>0&&scope.foldStacks){
                boolean model=scope.rule.startsWith("live:")&&SearchSpec.parse(scope.rule.substring(5)).modelSearch();
                if(model&&request!=null)scope.feature=request.features;
                if(!model||scope.feature!=null)try{
                    item.stackVisibleCount=scope.stackCounts(db,List.of(item.stackId)).getOrDefault(item.stackId,1);
                }catch(IllegalStateException stale){if(!model)throw stale;}
            }
            return read(activity,db,item);
        },details->{
            if(!(activity instanceof ViewerActivity v)||v.showingSearchItem(id))details.show(activity);
        });
    }

    private static String formatRatingDisplay(Context context,int rating){
        if(rating<=0)return context.getString(R.string.details_rating_unrated);
        int clamped=Math.min(5,rating);
        StringBuilder stars=new StringBuilder(5);
        for(int i=0;i<5;i++)stars.append(i<clamped?'★':'☆');
        return stars.toString();
    }

    static MediaDetails read(Context context,AppDatabase db,Models.MediaItem item){
        long size=repairSize(context,db,item);
        List<Models.Tag> tagObjects=db.getTagsForMedia(item.id);
        List<String> tags=new ArrayList<>(tagObjects.size());
        for(Models.Tag tag:tagObjects)tags.add(tag.name);
        String path=item.path==null||item.path.isEmpty()?"—":item.path;
        String xmp=sidecarPath(context,db,item);
        String sizeText=Ui.size(size);
        String dimText=item.width+" × "+item.height;
        String mimeText=item.mime==null||item.mime.isEmpty()?context.getString(R.string.common_unknown):item.mime;
        String unknown=context.getString(R.string.common_unknown);
        String collected=item.dateCollected>0?Ui.operationTime(item.dateCollected):unknown;
        String modified=item.dateModified>0?Ui.operationTime(item.dateModified):unknown;
        String taken=item.dateTaken>0?Ui.operationTime(item.dateTaken):unknown;
        String basic=context.getString(R.string.details_dimensions,item.width,item.height)
                +"\n"+context.getString(R.string.details_size,sizeText)
                +"\n"+context.getString(R.string.details_type,mimeText)
                +"\n"+context.getString(R.string.details_collected,collected)
                +"\n"+context.getString(R.string.details_modified,modified)
                +"\n"+context.getString(R.string.details_date_taken,taken)
                +"\n"+context.getString(R.string.details_rating,item.rating)
                +"\n"+context.getString(R.string.details_favorite,context.getString(item.favorite?R.string.common_yes:R.string.common_no))
                +"\n"+context.getString(R.string.details_path,path)
                +"\n"+context.getString(R.string.details_xmp_path,xmp)
                +"\n"+context.getString(R.string.details_tags,tags.isEmpty()?context.getString(R.string.common_none):String.join("、",tags));

        List<DetailRow> basicRows=new ArrayList<>(9);
        basicRows.add(new DetailRow("dimensions",context.getString(R.string.details_label_dimensions),dimText,TONE_NORMAL));
        basicRows.add(new DetailRow("size",context.getString(R.string.details_label_size),sizeText,TONE_NORMAL));
        if(item.stackVisibleCount>1)basicRows.add(new DetailRow("stack","版本组","共 "+item.stackVisibleCount+" 张可见图片",TONE_NORMAL));
        basicRows.add(new DetailRow("type",context.getString(R.string.details_label_type),mimeText,TONE_NORMAL));
        basicRows.add(new DetailRow("collected",context.getString(R.string.details_label_collected),collected,
                item.dateCollected>0?TONE_NORMAL:TONE_MUTED));
        basicRows.add(new DetailRow("modified",context.getString(R.string.details_label_modified),modified,
                item.dateModified>0?TONE_NORMAL:TONE_MUTED));
        basicRows.add(new DetailRow("date_taken",context.getString(R.string.details_label_date_taken),taken,
                item.dateTaken>0?TONE_NORMAL:TONE_MUTED));
        basicRows.add(new DetailRow("rating",context.getString(R.string.details_label_rating),
                formatRatingDisplay(context,item.rating),item.rating>0?TONE_NORMAL:TONE_MUTED));
        basicRows.add(new DetailRow("favorite",context.getString(R.string.details_label_favorite),
                context.getString(item.favorite?R.string.details_favorite_yes:R.string.details_favorite_no),
                item.favorite?TONE_NORMAL:TONE_MUTED));

        List<String> advanced=new ArrayList<>();
        List<DetailRow> advancedRows=new ArrayList<>();
        String[] labels={"相机厂商","相机型号","镜头","ISO","光圈","曝光（秒）","焦距（毫米）"};
        Integer gpsPresent=null;
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT camera_make,camera_model,lens,iso,aperture,exposure,focal_length,duration,gps_present FROM media WHERE id=?",new String[]{""+item.id})){
            if(c.moveToFirst()){
                for(int i=0;i<labels.length;i++)if(!c.isNull(i)&&!c.getString(i).isEmpty()){
                    String v=c.getString(i);
                    advanced.add(labels[i]+"："+v);
                    advancedRows.add(new DetailRow("exif_"+i,labels[i],v,TONE_NORMAL));
                }
                if(c.getLong(7)>0){
                    String dur=String.valueOf(c.getLong(7)/1000.0);
                    advanced.add(context.getString(R.string.details_duration,dur));
                    advancedRows.add(new DetailRow("duration",context.getString(R.string.details_label_duration),dur+" s",TONE_NORMAL));
                }
                if(!c.isNull(8))gpsPresent=c.getInt(8);
            }
        }
        if(!item.video&&(gpsPresent==null||gpsPresent!=0)){
            double[] coordinates=coordinates(context,item);
            if(coordinates!=null){
                advanced.add(String.format(Locale.ROOT,"拍摄位置\n纬度：%.6f\n经度：%.6f",coordinates[0],coordinates[1]));
                advancedRows.add(new DetailRow("lat",context.getString(R.string.details_label_latitude),
                        String.format(Locale.ROOT,"%.6f",coordinates[0]),TONE_NORMAL));
                advancedRows.add(new DetailRow("lng",context.getString(R.string.details_label_longitude),
                        String.format(Locale.ROOT,"%.6f",coordinates[1]),TONE_NORMAL));
            }
        }
        int[] palette=extractPalette(context,item);
        AiMetadataParser.AiParams ai=extractAiParams(context,item);
        List<String> sources=AiMetadataParser.extractSourceUrls(item.name,item.path,ai!=null?ai.rawParameters:null);
        String volume=item.volume==null||item.volume.isEmpty()?"primary":item.volume;
        String normalizedFolder=FolderUtils.normalize(item.relativePath);
        String folderKey=volume+"|"+normalizedFolder;
        String folderLabel=!normalizedFolder.isEmpty()?normalizedFolder
                :("primary".equalsIgnoreCase(volume)?"内部存储":"存储卡 "+volume);
        return new MediaDetails(item.id,item.video,item.name,basic,
                advanced.isEmpty()?context.getString(R.string.details_no_advanced):String.join("\n",advanced),
                path,xmp,basicRows,advancedRows,
                folderKey,folderLabel,
                tagObjects,palette,ai,sources);
    }

    private static int[] extractPalette(Context context,Models.MediaItem item){
        if(item==null||item.offline||item.video)return new int[0];
        try{
            Bitmap cached=ThumbnailLoader.get(context).peek(item,320);
            if(cached!=null&&!cached.isRecycled())return DominantPalette.extract(cached,5);
        }catch(Exception ignored){}
        Bitmap sampled=decodeSmall(context,item);
        if(sampled==null)return new int[0];
        try{return DominantPalette.extract(sampled,5);}
        finally{sampled.recycle();}
    }

    private static Bitmap decodeSmall(Context context,Models.MediaItem item){
        try{
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=8;
            opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
            if(item.path!=null&&!item.path.isEmpty()){
                File f=new File(item.path);
                if(f.isFile())return BitmapFactory.decodeFile(f.getAbsolutePath(),opts);
            }
            if(item.uri!=null&&!item.uri.isEmpty()){
                try(InputStream in=context.getContentResolver().openInputStream(Uri.parse(item.uri))){
                    if(in!=null)return BitmapFactory.decodeStream(in,null,opts);
                }
            }
        }catch(Exception ignored){}
        return null;
    }

    static AiMetadataParser.AiParams extractAiParams(Context context,Models.MediaItem item){
        if(item==null||item.offline||item.video)return null;
        if(item.path!=null&&!item.path.isEmpty()){
            File local=new File(item.path);
            if(local.isFile()){
                AiMetadataParser.AiParams fromFile=AiMetadataParser.parseFile(local);
                if(fromFile!=null&&!fromFile.isEmpty())return fromFile;
            }
        }
        if(item.uri!=null&&!item.uri.isEmpty()){
            try(InputStream raw=context.getContentResolver().openInputStream(Uri.parse(item.uri));
                InputStream in=raw==null?null:new BufferedInputStream(raw)){
                if(in!=null){
                    AiMetadataParser.AiParams fromPng=AiMetadataParser.parsePngStream(in);
                    if(fromPng!=null&&!fromPng.isEmpty())return fromPng;
                }
            }catch(Exception ignored){}
        }
        return null;
    }

    static String sidecarPath(Context context,AppDatabase db,Models.MediaItem item){
        try{
            SidecarManager manager=new SidecarManager(context,db);
            StorageAccess.Ref ref=manager.findSidecar(item);
            if(ref==null)return "无";
            return ref.file!=null?ref.file.getAbsolutePath():ref.uri.toString();
        }catch(Exception unavailable){return "无法确定（"+SidecarManager.message(unavailable)+"）";}
    }

    private static double[] coordinates(Context context,Models.MediaItem item){
        File local=item.path==null?null:new File(item.path);
        if(local!=null&&local.isFile())try(InputStream input=new BufferedInputStream(new FileInputStream(local))){
            double[] values=new ExifInterface(input).getLatLong();
            if(values!=null)return values;
        }catch(IOException ignored){}
        try(InputStream raw=context.getContentResolver().openInputStream(GpsPresence.original(context,Uri.parse(item.uri)));
            InputStream input=raw==null?null:new BufferedInputStream(raw)){
            return input==null?null:new ExifInterface(input).getLatLong();
        }catch(Exception unavailable){return null;}
    }

    void show(Activity activity){
        LinearLayout body=TagUi.column(activity);
        LinearLayout tabs=new LinearLayout(activity);
        String[] pages=new String[]{activity.getString(R.string.details_tab_basic),activity.getString(R.string.details_tab_advanced),activity.getString(R.string.details_tab_recommendations)};
        TextView[] labels=new TextView[pages.length];
        View[] lines=new View[pages.length];
        int maxContentHeight=Ui.dp(activity,Math.min(460,
                Math.max(160,activity.getResources().getConfiguration().screenHeightDp-200)));
        ScrollView scroll=new ScrollView(activity){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int limit=MeasureSpec.getMode(heightSpec)==MeasureSpec.UNSPECIFIED
                        ?maxContentHeight:Math.min(MeasureSpec.getSize(heightSpec),maxContentHeight);
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };

        LinearLayout basicPane=buildBasicPane(activity);
        LinearLayout advancedPane=buildAdvancedPane(activity);
        LinearLayout recommendations=TagUi.column(activity);
        recommendations.setPadding(Ui.dp(activity,18),Ui.dp(activity,10),Ui.dp(activity,18),Ui.dp(activity,12));

        LinearLayout pane=TagUi.column(activity);
        pane.addView(basicPane);
        pane.addView(advancedPane);
        pane.addView(recommendations);
        scroll.addView(pane);
        boolean[] requested={false};
        int[] currentPage={0};
        java.util.function.IntConsumer showPage=page->{
            currentPage[0]=page;
            select(activity,labels,lines,page);
            basicPane.setVisibility(page==0?View.VISIBLE:View.GONE);
            advancedPane.setVisibility(page==1?View.VISIBLE:View.GONE);
            recommendations.setVisibility(page==2?View.VISIBLE:View.GONE);
            scroll.scrollTo(0,0);
            if(page!=2)return;
            if(requested[0])return;
            requested[0]=true;
            recommendations.addView(Ui.muted(activity,"正在读取推荐标签…"));
            TaskUi.worker.execute(()->{
                try{
                    ModelRecommendationDetails.Comparison result=ModelRecommendationDetails.read(activity,mediaId);
                    activity.runOnUiThread(()->{if(recommendations.isAttachedToWindow())ModelRecommendationDetails.show(activity,recommendations,result);});
                }catch(Exception error){
                    activity.runOnUiThread(()->{
                        if(!recommendations.isAttachedToWindow())return;
                        recommendations.removeAllViews();
                        recommendations.addView(Ui.muted(activity,"无法读取推荐标签："+SidecarManager.message(error)));
                    });
                }
            });
        };
        for(int i=0;i<pages.length;i++){
            LinearLayout tab=TagUi.column(activity);
            final int page=i;
            TextView label=labels[i]=new TextView(activity);
            label.setText(pages[i]);label.setGravity(Gravity.CENTER);label.setTextSize(15);
            View line=lines[i]=new View(activity);
            tab.addView(label,new LinearLayout.LayoutParams(-1,Ui.dp(activity,42)));
            tab.addView(line,new LinearLayout.LayoutParams(-1,Ui.dp(activity,2)));
            tab.setOnClickListener(v->showPage.accept(page));
            tabs.addView(tab,new LinearLayout.LayoutParams(0,-2,1));
        }
        body.addView(tabs);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,-2));
        showPage.accept(0);
        AlertDialog dialog=new GalleryDialogBuilder(activity).setTitle(name).setView(body)
                .setNeutralButton("复制",null).setPositiveButton(activity.getString(R.string.common_close),null).create();
        DisplayOptions.plain(dialog);
        dialog.show();
        if(activity instanceof ViewerActivity viewer){
            SearchEvidence evidence=SearchEvidence.get(activity.getIntent());
            if(evidence!=null)searchBlock(viewer,basicPane,evidence);
        }
        if(!video) {
            android.widget.LinearLayout card=basicPane.findViewWithTag("details_file_card");
            OriginUi.detail(activity,dialog,card,mediaId);
            if(card!=null)MergeArchive.attach(activity,card,mediaId);
        }
        DisplayOptions.plain(dialog);
        View titleView=findTitleView(dialog,name);
        if(titleView!=null){
            titleView.setLongClickable(true);
            titleView.setOnLongClickListener(v->{
                copyText(activity,"Filename",name);
                Ui.toast(activity,activity.getString(R.string.details_filename_copied));
                return true;
            });
        }
        Button copy=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if(copy!=null)copy.setOnClickListener(v->{
            copyText(activity,name,currentPage[0]==1?advanced:basic);
            Ui.toast(activity,"已复制详情");
        });
    }

    private void searchBlock(ViewerActivity viewer,LinearLayout pane,SearchEvidence evidence){
        var stop=new android.os.CancellationSignal();
        var anchor=new View(viewer);
        pane.addView(anchor,0,new LinearLayout.LayoutParams(0,0));
        anchor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){}
            public void onViewDetachedFromWindow(View v){stop.cancel();}
        });
        TaskUi.interactionWorker.execute(()->{
            String result;
            try{result=evidence.explain(mediaId,stop);}
            catch(RuntimeException expired){return;}
            viewer.runOnUiThread(()->{
                if(result==null||stop.isCanceled()||!anchor.isAttachedToWindow()||!viewer.showingSearchItem(mediaId)||!evidence.active())return;
                var spec=evidence.spec;var ui=new SearchStyle(viewer);
                var section=card(viewer);
                section.addView(cardHeading(viewer,"本次搜索命中"+(spec.term.isBlank()?"":" · "+spec.term.trim())));
                if(SearchEvidence.STACK_SIBLING.equals(result)){
                    section.addView(ui.text(result,14,ui.muted,false));
                }else if(!result.isEmpty()){
                    TextView reasons=ui.text(result,14,ui.ink,false);
                    String word=spec.term.trim();
                    if(!word.isEmpty()){
                        var styled=new android.text.SpannableString(result);
                        var hits=java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(word),
                                java.util.regex.Pattern.CASE_INSENSITIVE|java.util.regex.Pattern.UNICODE_CASE).matcher(result);
                        while(hits.find())styled.setSpan(new android.text.style.ForegroundColorSpan(ui.accent),
                                hits.start(),hits.end(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        reasons.setText(styled);
                    }
                    reasons.setMaxLines(2);section.addView(reasons);
                    reasons.post(()->{
                        var layout=reasons.getLayout();
                        boolean clipped=layout!=null&&layout.getLineCount()>0
                                &&layout.getLineEnd(layout.getLineCount()-1)<result.length();
                        if(clipped||reasons.getLineCount()>2||result.split("\\n").length>2){
                            var more=ui.action(section,"展开全部",()->reasons.setMaxLines(Integer.MAX_VALUE));
                            more.setOnClickListener(v->{reasons.setMaxLines(Integer.MAX_VALUE);more.setVisibility(View.GONE);});
                        }
                    });
                }
                var draft=new SearchDraft(spec);
                StringJoiner filters=new StringJoiner(" · ");
                for(String field:SearchDraft.items(spec))if(!field.equals(SearchDraft.FIELDS))filters.add(ui.label(draft,field));
                if(!spec.advanced.isEmpty())filters.add("组合条件");
                if(filters.length()>0)section.addView(ui.text("已限定　"+filters,13,ui.muted,false));
                if(!result.isEmpty()||filters.length()>0)pane.addView(section,0);
            });
        });
    }

    private LinearLayout buildBasicPane(Activity activity){
        LinearLayout container=TagUi.column(activity);
        container.setPadding(Ui.dp(activity,16),Ui.dp(activity,10),Ui.dp(activity,16),Ui.dp(activity,12));

        // 1. Structured File Info Card (muted smaller left labels + prominent medium-weight values)
        LinearLayout fileCard=card(activity);
        fileCard.setTag("details_file_card");
        fileCard.addView(cardHeading(activity,activity.getString(R.string.details_section_file)));
        appendKeyValueRows(activity,fileCard,basicRows);
        container.addView(fileCard);

        // 2. Stacked Location Card (File Path & XMP Path cleanly wrapped in inset monospace blocks)
        LinearLayout locCard=card(activity);
        locCard.setTag("details_location_card");
        locCard.addView(cardHeading(activity,activity.getString(R.string.details_section_location)));
        appendPathBlock(activity,locCard,"detail_path_file",
                activity.getString(R.string.details_label_path),mediaPath,false);
        appendPathBlock(activity,locCard,"detail_path_xmp",
                activity.getString(R.string.details_label_xmp_path),xmpPath,true);
        container.addView(locCard,cardParams(activity));

        // 3. Modular Cards (Palette, Folder/Tags chips, AI Params, Source Links)
        LinearLayout modular=buildModularCards(activity);
        modular.setPadding(0,0,0,0);
        if(modular.getChildCount()>0)container.addView(modular);
        return container;
    }

    private LinearLayout buildAdvancedPane(Activity activity){
        LinearLayout container=TagUi.column(activity);
        container.setPadding(Ui.dp(activity,16),Ui.dp(activity,10),Ui.dp(activity,16),Ui.dp(activity,12));
        if(advancedRows.isEmpty()){
            TextView empty=Ui.muted(activity,activity.getString(R.string.details_no_advanced));
            empty.setTextSize(13.5f);
            empty.setPadding(Ui.dp(activity,4),Ui.dp(activity,12),Ui.dp(activity,4),Ui.dp(activity,12));
            container.addView(empty);
            return container;
        }
        LinearLayout advCard=card(activity);
        advCard.setTag("details_advanced_card");
        appendKeyValueRows(activity,advCard,advancedRows);
        container.addView(advCard);
        return container;
    }

    private static void appendKeyValueRows(Activity activity,LinearLayout card,List<DetailRow> rows){
        Typeface valueFace=Typeface.create("sans-serif-medium",Typeface.NORMAL);
        int labelWidth=Ui.dp(activity,82);
        int rowPadV=Ui.dp(activity,7);
        int gapH=Ui.dp(activity,10);
        int lineColor=(activity.getColor(R.color.line)&0x00FFFFFF)|0x88000000;
        for(int i=0;i<rows.size();i++){
            DetailRow r=rows.get(i);
            if(i>0){
                View divider=new View(activity);
                divider.setBackgroundColor(lineColor);
                card.addView(divider,new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,Math.max(1,Ui.dp(activity,1)/2)));
            }
            LinearLayout row=new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0,rowPadV,0,rowPadV);
            row.setTag("detail_row_"+r.key);

            TextView label=new TextView(activity);
            label.setTag("detail_label");
            label.setText(r.label);
            label.setTextSize(12);
            label.setTextColor(activity.getColor(R.color.muted));
            label.setTypeface(Typeface.DEFAULT);
            LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(labelWidth,ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.rightMargin=gapH;
            row.addView(label,llp);

            TextView value=new TextView(activity);
            value.setTag("detail_value");
            value.setText(r.value);
            value.setTextSize(14);
            value.setTypeface(valueFace);
            int colorRes=r.tone==TONE_WARM?R.color.semantic_warning
                    :(r.tone==TONE_MUTED?R.color.muted:R.color.text);
            value.setTextColor(activity.getColor(colorRes));
            value.setTextIsSelectable(true);
            row.addView(value,new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f));

            LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
            if(i==0&&card.getChildCount()>0)rlp.topMargin=Ui.dp(activity,4);
            card.addView(row,rlp);
        }
    }

    private static void appendPathBlock(Activity activity,LinearLayout card,String tag,
                                        String labelText,String pathValue,boolean withTopMargin){
        TextView label=new TextView(activity);
        label.setTag("detail_label");
        label.setText(labelText);
        label.setTextSize(11.5f);
        label.setTextColor(activity.getColor(R.color.muted));
        LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin=Ui.dp(activity,withTopMargin?10:6);
        card.addView(label,llp);

        boolean empty=pathValue==null||pathValue.isEmpty()||"—".equals(pathValue)||"无".equals(pathValue);
        TextView value=new TextView(activity);
        value.setTag(tag);
        value.setText(pathValue==null||pathValue.isEmpty()?"—":pathValue);
        if(empty){
            value.setTextSize(13);
            value.setTextColor(activity.getColor(R.color.muted));
            LinearLayout.LayoutParams vlp=new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
            vlp.topMargin=Ui.dp(activity,2);
            card.addView(value,vlp);
            return;
        }
        value.setTextSize(12);
        value.setTypeface(Typeface.MONOSPACE);
        value.setTextColor(activity.getColor(R.color.text));
        value.setLineSpacing(Ui.dp(activity,2),1f);
        value.setTextIsSelectable(true);
        value.setPadding(Ui.dp(activity,9),Ui.dp(activity,6),Ui.dp(activity,9),Ui.dp(activity,6));
        GradientDrawable boxBg=new GradientDrawable();
        boxBg.setColor(activity.getColor(R.color.surface));
        boxBg.setStroke(Math.max(1,Ui.dp(activity,1)/2),activity.getColor(R.color.line));
        boxBg.setCornerRadius(Ui.dp(activity,6));
        value.setBackground(boxBg);
        value.setOnClickListener(v->{
            copyText(activity,labelText,pathValue);
            Ui.toast(activity,activity.getString(R.string.details_path_copied));
        });
        LinearLayout.LayoutParams vlp=new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin=Ui.dp(activity,4);
        card.addView(value,vlp);
    }

    LinearLayout buildModularCards(Activity activity){
        LinearLayout container=TagUi.column(activity);
        container.setPadding(Ui.dp(activity,16),Ui.dp(activity,4),Ui.dp(activity,16),Ui.dp(activity,12));

        // 1. Dominant Color Palette Swatch Card
        if(palette.length>0){
            LinearLayout card=card(activity);
            card.addView(cardHeading(activity,activity.getString(R.string.details_palette_title)));
            LinearLayout row=new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0,Ui.dp(activity,8),0,0);
            for(int color:palette){
                String hex=DominantPalette.toHex(color);
                LinearLayout swatchCol=TagUi.column(activity);
                swatchCol.setGravity(Gravity.CENTER_HORIZONTAL);
                View dot=new View(activity);
                GradientDrawable gd=new GradientDrawable();
                gd.setColor(color);
                gd.setCornerRadius(Ui.dp(activity,8));
                gd.setStroke(Ui.dp(activity,1),0x33FFFFFF);
                dot.setBackground(gd);
                swatchCol.addView(dot,new LinearLayout.LayoutParams(Ui.dp(activity,36),Ui.dp(activity,28)));
                TextView hexLabel=Ui.muted(activity,hex);
                hexLabel.setTextSize(10);
                hexLabel.setPadding(0,Ui.dp(activity,3),0,0);
                swatchCol.addView(hexLabel);
                swatchCol.setOnClickListener(v->{
                    copyText(activity,"Color",hex);
                    Ui.toast(activity,activity.getString(R.string.details_palette_copied,hex));
                });
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f);
                row.addView(swatchCol,lp);
            }
            card.addView(row);
            container.addView(card,cardParams(activity));
        }

        // 2. Clickable Folder & Group-Colored Tag Chips Card
        if(!folderKey.isEmpty()||!tagObjects.isEmpty()){
            LinearLayout card=card(activity);
            if(!folderKey.isEmpty()){
                card.addView(cardHeading(activity,activity.getString(R.string.details_chips_folder_label)));
                TextView folderChip=new TextView(activity);
                folderChip.setTag("folder_chip");
                String folderChipText="\uD83D\uDCC1 "+folderLabel;
                folderChip.setText(folderChipText);
                ActionStyle.secondary(folderChip);
                folderChip.setClickable(true);
                folderChip.setFocusable(true);
                folderChip.setOnClickListener(v->{
                    LibraryQuery q=new LibraryQuery();
                    q.mode="folder";q.folder=folderKey;
                    Intent it=new Intent(activity,GalleryActivity.class);
                    it.putExtra("mode","folder").putExtra("folderPath",folderKey)
                            .putExtra("title",folderLabel).putExtra("query",q.json());
                    activity.startActivity(it);
                });
                LinearLayout.LayoutParams flp=new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);
                flp.topMargin=Ui.dp(activity,6);
                card.addView(folderChip,flp);
            }
            if(!tagObjects.isEmpty()){
                TextView tagsHeading=cardHeading(activity,activity.getString(R.string.details_chips_tags_label));
                LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);
                if(!folderKey.isEmpty())hlp.topMargin=Ui.dp(activity,10);
                card.addView(tagsHeading,hlp);
                ViewerTagSheet.ChipFlowLayout flow=new ViewerTagSheet.ChipFlowLayout(
                        activity,Ui.dp(activity,6),Ui.dp(activity,6));
                for(Models.Tag tag:tagObjects){
                    int key=(tag.groupNames!=null&&!tag.groupNames.isEmpty())?tag.groupNames.hashCode():(int)tag.id;
                    int accent=tag.color!=0?tag.color:GROUP_COLORS[Math.abs(key)%GROUP_COLORS.length];
                    TextView pill=new TextView(activity);
                    pill.setTag(tag.id);
                    pill.setText("#"+tag.name);
                    pill.setTextSize(12);
                    pill.setTextColor(Color.luminance(accent)>0.35f?0xFF141824:Color.WHITE);
                    pill.setPadding(Ui.dp(activity,10),Ui.dp(activity,5),Ui.dp(activity,10),Ui.dp(activity,5));
                    GradientDrawable pillBg=new GradientDrawable();
                    pillBg.setColor(accent);
                    pillBg.setCornerRadius(Ui.dp(activity,14));
                    pill.setBackground(pillBg);
                    pill.setClickable(true);
                    pill.setFocusable(true);
                    pill.setOnClickListener(v->{
                        LibraryQuery q=new LibraryQuery();
                        q.mode="tag";q.id=tag.id;
                        Intent it=new Intent(activity,GalleryActivity.class);
                        it.putExtra("mode","tag").putExtra("id",tag.id)
                                .putExtra("title",tag.name).putExtra("query",q.json());
                        activity.startActivity(it);
                    });
                    flow.addView(pill,new ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
                tlp.topMargin=Ui.dp(activity,6);
                card.addView(flow,tlp);
            }
            container.addView(card,cardParams(activity));
        }

        // 3. Collapsible AI Generation Parameters Card
        if(aiParams!=null&&!aiParams.isEmpty()){
            LinearLayout card=card(activity);
            card.setTag("ai_params_card");
            TextView header=cardHeading(activity,
                    activity.getString(R.string.details_ai_params_title,
                            aiParams.generator.isEmpty()?"AI":aiParams.generator));
            TextView summary=Ui.muted(activity,aiParams.summaryLine());
            summary.setPadding(0,Ui.dp(activity,4),0,0);

            LinearLayout detailBox=TagUi.column(activity);
            detailBox.setPadding(0,Ui.dp(activity,8),0,0);
            detailBox.setVisibility(View.GONE);
            StringBuilder aiBody=new StringBuilder();
            if(!aiParams.model.isEmpty())aiBody.append("Model: ").append(aiParams.model).append('\n');
            if(!aiParams.sampler.isEmpty())aiBody.append("Sampler: ").append(aiParams.sampler).append('\n');
            if(!aiParams.steps.isEmpty())aiBody.append("Steps: ").append(aiParams.steps);
            if(!aiParams.cfgScale.isEmpty())aiBody.append(aiParams.steps.isEmpty()?"":" · ").append("CFG: ").append(aiParams.cfgScale);
            if(!aiParams.seed.isEmpty())aiBody.append(" · Seed: ").append(aiParams.seed);
            if(!aiParams.steps.isEmpty()||!aiParams.cfgScale.isEmpty()||!aiParams.seed.isEmpty())aiBody.append('\n');
            if(!aiParams.positivePrompt.isEmpty())aiBody.append("\nPrompt:\n").append(aiParams.positivePrompt);
            if(!aiParams.negativePrompt.isEmpty())aiBody.append("\n\nNegative:\n").append(aiParams.negativePrompt);

            TextView aiText=new TextView(activity);
            aiText.setText(aiBody.toString().trim());
            aiText.setTextColor(activity.getColor(R.color.text));
            aiText.setTextSize(12);
            aiText.setTextIsSelectable(true);
            detailBox.addView(aiText);

            LinearLayout actions=new LinearLayout(activity);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setPadding(0,Ui.dp(activity,8),0,0);
            if(!aiParams.positivePrompt.isEmpty()){
                Button copyPrompt=Ui.button(activity,activity.getString(R.string.details_ai_copy_prompt));
                copyPrompt.setTextColor(GalleryPalette.accent(activity));
                copyPrompt.setOnClickListener(v->{
                    copyText(activity,"Prompt",aiParams.positivePrompt);
                    Ui.toast(activity,activity.getString(R.string.details_ai_copied,"Prompt"));
                });
                actions.addView(copyPrompt,new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,Ui.dp(activity,36)));
            }
            if(!aiParams.seed.isEmpty()){
                Button copySeed=Ui.button(activity,activity.getString(R.string.details_ai_copy_seed));
                copySeed.setTextColor(GalleryPalette.accent(activity));
                copySeed.setOnClickListener(v->{
                    copyText(activity,"Seed",aiParams.seed);
                    Ui.toast(activity,activity.getString(R.string.details_ai_copied,"Seed "+aiParams.seed));
                });
                actions.addView(copySeed,new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,Ui.dp(activity,36)));
            }
            if(actions.getChildCount()>0)detailBox.addView(actions);

            View.OnClickListener toggle=v->detailBox.setVisibility(
                    detailBox.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);
            header.setOnClickListener(toggle);
            summary.setOnClickListener(toggle);

            card.addView(header);
            if(!aiParams.summaryLine().isEmpty())card.addView(summary);
            card.addView(detailBox);
            container.addView(card,cardParams(activity));
        }

        // 4. Source Link Card (Pixiv / X / Danbooru / etc.)
        if(!sourceUrls.isEmpty()){
            LinearLayout card=card(activity);
            card.addView(cardHeading(activity,activity.getString(R.string.details_source_title)));
            for(String url:sourceUrls){
                TextView link=new TextView(activity);
                link.setText(url);
                link.setTextColor(GalleryPalette.accent(activity));
                link.setTextSize(13);
                link.setPadding(0,Ui.dp(activity,6),0,Ui.dp(activity,2));
                link.setOnClickListener(v->{
                    try{
                        activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));
                    }catch(Exception noBrowser){
                        copyText(activity,"Source",url);
                        Ui.toast(activity,activity.getString(R.string.details_ai_copied,url));
                    }
                });
                card.addView(link);
            }
            container.addView(card,cardParams(activity));
        }
        return container;
    }

    private static LinearLayout card(Activity activity){
        LinearLayout box=TagUi.column(activity);
        int pad=Ui.dp(activity,12);
        box.setPadding(pad,pad,pad,pad);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(activity.getColor(R.color.surface2));
        bg.setCornerRadius(Ui.dp(activity,10));
        box.setBackground(bg);
        return box;
    }

    private static TextView cardHeading(Activity activity,String text){
        TextView tv=Ui.title(activity,text,13);
        tv.setTextColor(activity.getColor(R.color.text));
        return tv;
    }

    private static LinearLayout.LayoutParams cardParams(Activity activity){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin=Ui.dp(activity,8);
        return lp;
    }

    private static View findTitleView(AlertDialog dialog,String expectedTitle){
        View direct=dialog.findViewById(android.R.id.title);
        if(direct!=null)return direct;
        if(dialog.getWindow()==null)return null;
        return findMatchingTextView(dialog.getWindow().getDecorView(),expectedTitle);
    }

    private static View findMatchingTextView(View view,String expected){
        if(view instanceof TextView tv&&expected!=null&&expected.equals(tv.getText()==null?null:tv.getText().toString())){
            return tv;
        }
        if(view instanceof ViewGroup group){
            for(int i=0;i<group.getChildCount();i++){
                View found=findMatchingTextView(group.getChildAt(i),expected);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static void copyText(Context context,String label,String value){
        ClipboardManager clipboard=context.getSystemService(ClipboardManager.class);
        if(clipboard!=null)clipboard.setPrimaryClip(ClipData.newPlainText(label,value));
    }

    private static void select(Activity a,TextView[] labels,View[] lines,int index){
        for(int i=0;i<labels.length;i++){
            labels[i].setSelected(i==index);
            labels[i].setTextColor(a.getColor(i==index?R.color.text:R.color.muted));
            lines[i].setBackgroundColor(i==index?a.getColor(R.color.dialog_action):android.graphics.Color.TRANSPARENT);
        }
    }
}
