package com.animeshelf.app;
import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

/** Grants read access to a selected indexed image; never accepts a caller-supplied path. */
public final class ShareProvider extends ContentProvider {
    public static Uri shareUri(Models.MediaItem m){
        Uri uri=Uri.parse(m.uri);
        return "file".equals(uri.getScheme())?Uri.parse("content://"+BuildConfig.APPLICATION_ID+".share/media/"+m.id):uri;
    }
    @Override public boolean onCreate(){return true;}
    Models.MediaItem item(Uri uri)throws FileNotFoundException{
        try{
            if(uri.getPathSegments().size()!=2||!"media".equals(uri.getPathSegments().get(0)))throw new Exception();
            long id=Long.parseLong(uri.getLastPathSegment());Models.MediaItem m=AppDatabase.get(getContext()).getMedia(id);
            if(id<=0||m==null||AppDatabase.get(getContext()).mediaState(id)!=0||m.path==null||!"file".equals(Uri.parse(m.uri).getScheme()))throw new Exception();
            return m;
        }catch(Exception error){throw new FileNotFoundException("图片不可读取");}
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode))throw new FileNotFoundException("分享仅允许读取");
        synchronized(SidecarManager.LOCK){
            return ParcelFileDescriptor.open(new File(item(uri).path),ParcelFileDescriptor.MODE_READ_ONLY);
        }
    }
    @Override public String getType(Uri uri){try{return item(uri).mime;}catch(FileNotFoundException error){return null;}}
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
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
