package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContentValues;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.util.*;

final class MediaDetails {
    private final String name,basic,advanced;
    private final long mediaId;
    private MediaDetails(long mediaId,String name,String basic,String advanced){
        this.mediaId=mediaId;this.name=name;this.basic=basic;this.advanced=advanced;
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
    static void show(Activity activity,long id){
        TaskUi.load(activity,activity.getString(R.string.details_loading),()->{
            AppDatabase db=AppDatabase.get(activity);
            Models.MediaItem item=db.getMedia(id);
            if(item==null)throw new IOException(activity.getString(R.string.details_unreadable));
            return read(activity,db,item);
        },details->details.show(activity));
    }
    private static MediaDetails read(Context context,AppDatabase db,Models.MediaItem item){
        long size=repairSize(context,db,item);
        List<String> tags=new ArrayList<>();
        for(Models.Tag tag:db.getTagsForMedia(item.id))tags.add(tag.name);
        String path=item.path;
        String modified=item.dateModified>0
                ?("zh".equalsIgnoreCase(LocaleFormat.localeOf(context).getLanguage())
                ?Ui.operationTime(item.dateModified)
                :LocaleFormat.dateTime(context,item.dateModified))
                :context.getString(R.string.common_unknown);
        String basic=context.getString(R.string.details_dimensions,item.width,item.height)
                +"\n"+context.getString(R.string.details_size,LocaleFormat.fileSize(context,size))
                +"\n"+context.getString(R.string.details_type,item.mime)
                +"\n"+context.getString(R.string.details_modified,modified)
                +"\n"+context.getString(R.string.details_path,path==null||path.isEmpty()?"—":path)
                +"\n"+context.getString(R.string.details_xmp_path,sidecarPath(context,db,item))
                +"\n"+context.getString(R.string.details_tags,tags.isEmpty()?context.getString(R.string.common_none):String.join("、",tags))
                +"\n"+context.getString(R.string.details_rating_fav,item.rating,context.getString(item.favorite?R.string.common_yes:R.string.common_no));
        List<String> advanced=new ArrayList<>();
        String[] labels={"相机厂商","相机型号","镜头","ISO","光圈","曝光（秒）","焦距（毫米）"};
        Integer gpsPresent=null;
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT camera_make,camera_model,lens,iso,aperture,exposure,focal_length,date_taken,duration,gps_present FROM media WHERE id=?",new String[]{""+item.id})){
            if(c.moveToFirst()){
                for(int i=0;i<labels.length;i++)if(!c.isNull(i)&&!c.getString(i).isEmpty())advanced.add(labels[i]+"："+c.getString(i));
                if(c.getLong(7)>0)advanced.add(context.getString(R.string.details_date_taken,LocaleFormat.dateTime(context,c.getLong(7))));
                if(c.getLong(8)>0)advanced.add(context.getString(R.string.details_duration,String.valueOf(c.getLong(8)/1000.0)));
                if(!c.isNull(9))gpsPresent=c.getInt(9);
            }
        }
        if(!item.video&&(gpsPresent==null||gpsPresent!=0)){
            double[] coordinates=coordinates(context,item);
            if(coordinates!=null)advanced.add(String.format(Locale.ROOT,"拍摄位置\n纬度：%.6f\n经度：%.6f",coordinates[0],coordinates[1]));
        }
        return new MediaDetails(item.id,item.name,basic,advanced.isEmpty()?context.getString(R.string.details_no_advanced):String.join("\n",advanced));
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
    private void show(Activity activity){
        LinearLayout body=TagUi.column(activity);
        LinearLayout tabs=new LinearLayout(activity);
        String[] pages=BuildConfig.AUTO_TAG
                ?new String[]{activity.getString(R.string.details_tab_basic),activity.getString(R.string.details_tab_advanced),activity.getString(R.string.details_tab_recommendations)}
                :new String[]{activity.getString(R.string.details_tab_basic),activity.getString(R.string.details_tab_advanced)};
        TextView[] labels=new TextView[pages.length];
        View[] lines=new View[pages.length];
        int maxContentHeight=Ui.dp(activity,Math.min(360,
                Math.max(120,activity.getResources().getConfiguration().screenHeightDp-245)));
        ScrollView scroll=new ScrollView(activity){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int limit=MeasureSpec.getMode(heightSpec)==MeasureSpec.UNSPECIFIED
                        ?maxContentHeight:Math.min(MeasureSpec.getSize(heightSpec),maxContentHeight);
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };
        TextView content=new TextView(activity);
        content.setTextColor(activity.getColor(R.color.text));
        content.setTextSize(15);
        content.setLineSpacing(Ui.dp(activity,4),1);
        content.setPadding(Ui.dp(activity,24),Ui.dp(activity,14),Ui.dp(activity,24),Ui.dp(activity,12));
        content.setTextIsSelectable(true);
        LinearLayout pane=TagUi.column(activity);
        pane.addView(content);
        LinearLayout recommendations=TagUi.column(activity);
        recommendations.setPadding(Ui.dp(activity,18),Ui.dp(activity,10),Ui.dp(activity,18),Ui.dp(activity,12));
        pane.addView(recommendations);
        scroll.addView(pane);
        boolean[] requested={false};
        int[] currentPage={0};
        java.util.function.IntConsumer showPage=page->{
            currentPage[0]=page;
            select(activity,labels,lines,page);
            content.setVisibility(page==2?View.GONE:View.VISIBLE);
            recommendations.setVisibility(page==2?View.VISIBLE:View.GONE);
            scroll.scrollTo(0,0);
            if(page!=2){content.setText(page==0?basic:advanced);return;}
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
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(name).setView(body)
                .setNeutralButton("复制",null).setPositiveButton("关闭",null).create();
        DisplayOptions.plain(dialog);
        dialog.show();
        DisplayOptions.plain(dialog);
        Button copy=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if(copy!=null)copy.setOnClickListener(v->{
            ClipboardManager clipboard=activity.getSystemService(ClipboardManager.class);
            if(clipboard!=null){
                clipboard.setPrimaryClip(ClipData.newPlainText(name,currentPage[0]==1?advanced:basic));
                Ui.toast(activity,"已复制详情");
            }
        });
    }
    private static void select(Activity a,TextView[] labels,View[] lines,int index){
        for(int i=0;i<labels.length;i++){
            labels[i].setSelected(i==index);
            labels[i].setTextColor(a.getColor(i==index?R.color.text:R.color.muted));
            lines[i].setBackgroundColor(i==index?a.getColor(R.color.dialog_action):android.graphics.Color.TRANSPARENT);
        }
    }
}
