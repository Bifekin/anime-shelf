package com.animeshelf.app;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

/** Grants read access to local media indexed in the current library. */
public final class ShareProvider extends ContentProvider {
    public static Uri shareUri(Context context,Models.MediaItem media){
        if(media.hidden)throw new IllegalArgumentException("隐藏图片无法分享");
        Uri uri=Uri.parse(media.uri);
        if(!"file".equals(uri.getScheme()))return uri;
        return new Uri.Builder().scheme("content").authority(BuildConfig.APPLICATION_ID+".share")
                .appendPath("media").appendPath(Long.toString(FileJobs.epoch(context)))
                .appendPath(Long.toString(media.id)).build();
    }
    @Override public boolean onCreate(){return true;}
    Models.MediaItem item(Uri uri)throws FileNotFoundException{
        synchronized(SidecarManager.LOCK){
            try{
                java.util.List<String> segments=uri.getPathSegments();
                if(segments.size()==3&&"media".equals(segments.get(0))
                        &&Long.parseLong(segments.get(1))==FileJobs.epoch(getContext())){
                    long id=Long.parseLong(segments.get(2));
                    AppDatabase db=AppDatabase.get(getContext());
                    Models.MediaItem item=id>0?db.getMedia(id):null;
                    if(item!=null&&!item.hidden&&item.path!=null&&db.mediaState(id)==0
                            &&!com.animeshelf.app.hidden.HiddenStore.protects(db.getReadableDatabase(),id)){
                        Uri source=Uri.parse(item.uri);
                        File file=new File(item.path);
                        if("file".equals(source.getScheme())&&source.getPath()!=null&&file.isFile()
                                &&file.getCanonicalFile().equals(new File(source.getPath()).getCanonicalFile()))return item;
                    }
                }
            }catch(Exception ignored){}
            throw new FileNotFoundException("媒体不可读取，请从图库重新分享");
        }
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException("分享仅允许读取");
        if (online(uri)) return SearchHandoff.open(getContext(),uri,android.os.Binder.getCallingUid());
        synchronized(SidecarManager.LOCK){
            return ParcelFileDescriptor.open(new File(item(uri).path),ParcelFileDescriptor.MODE_READ_ONLY);
        }
    }
    private static boolean online(Uri uri) {
        return uri.getPath()!=null && uri.getPath().startsWith("/online/");
    }
    @Override public String getType(Uri uri){
        if (online(uri)) return SearchHandoff.type(uri);
        try{return item(uri).mime;}catch(FileNotFoundException error){return null;}
    }
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
        if (online(uri)) return SearchHandoff.describe(uri,android.os.Binder.getCallingUid(),projection);
        try{
            Models.MediaItem m=item(uri);String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
            MatrixCursor result=new MatrixCursor(columns,1);Object[] row=new Object[columns.length];
            for(int i=0;i<columns.length;i++){
                if(OpenableColumns.DISPLAY_NAME.equals(columns[i]))row[i]=m.name;
                else if(OpenableColumns.SIZE.equals(columns[i]))row[i]=new File(m.path).length();
            }result.addRow(row);return result;
        }catch(FileNotFoundException error){return null;}
    }
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException("只读分享");}
    @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new UnsupportedOperationException("只读分享");}
    @Override public int delete(Uri uri,String where,String[] args){throw new UnsupportedOperationException("只读分享");}
}
