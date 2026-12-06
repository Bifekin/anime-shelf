package com.animeshelf.app;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;

/** A nullable presence flag, never stored coordinates or a device-location request. */
final class GpsPresence {
    static boolean allowed(Context c){return c.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)==PackageManager.PERMISSION_GRANTED;}
    static Uri original(Context c,Uri uri)throws IOException {
        if(!allowed(c))throw new IOException("尚未允许读取原始位置元数据");
        if("file".equals(uri.getScheme()))return uri;
        if("media".equals(uri.getAuthority()))return MediaStore.setRequireOriginal(uri);
        Uri media=MediaStore.getMediaUri(c,uri);if(media!=null)return MediaStore.setRequireOriginal(media);
        throw new IOException("此来源无法确认原始位置元数据");
    }
    static Boolean photo(ExifInterface exif){
        double[] location=exif.getLatLong();
        if(location!=null&&Double.isFinite(location[0])&&Double.isFinite(location[1])&&Math.abs(location[0])<=90&&Math.abs(location[1])<=180)return true;
        if(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE)!=null||exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE)!=null)return null;
        return false;
    }
    static Boolean photo(InputStream input)throws IOException {
        return photo(new ExifInterface(input));
    }
    static Boolean video(String location){
        if(location==null||location.trim().isEmpty())return false;
        java.util.regex.Matcher match=java.util.regex.Pattern.compile("^([+-]\\d{2}(?:\\.\\d+)?)([+-]\\d{3}(?:\\.\\d+)?)(?:[+-]\\d+(?:\\.\\d+)?)?/?$").matcher(location.trim());
        if(!match.matches())return null;try{double latitude=Double.parseDouble(match.group(1)),longitude=Double.parseDouble(match.group(2));return Math.abs(latitude)<=90&&Math.abs(longitude)<=180?Boolean.TRUE:null;}catch(Exception e){return null;}
    }
    static Boolean scanOne(Context context,AppDatabase db,Models.MediaItem media){
        String[] identity={""+media.id,media.uri,""+media.dateModified,""+media.size};
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT gps_present FROM media WHERE id=? AND uri=? AND date_modified=? AND size=? AND deleted=0",identity)){if(!c.moveToFirst())return null;if(!c.isNull(0))return c.getInt(0)==1;}
        if(!allowed(context))return null;Boolean value;
        try{value=read(context,media);}catch(Exception e){return null;}
        if(value!=null){ContentValues update=new ContentValues();update.put("gps_present",value?1:0);if(db.getWritableDatabase().update("media",update,"id=? AND uri=? AND date_modified=? AND size=? AND deleted=0",identity)==0)return null;}
        return value;
    }
    static Boolean read(Context context,Models.MediaItem media)throws Exception{
        Uri uri=original(context,Uri.parse(media.uri));
        if(media.video){MediaMetadataRetriever reader=new MediaMetadataRetriever();try{reader.setDataSource(context,uri);return video(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION));}finally{reader.release();}}
        try(InputStream input="file".equals(uri.getScheme())?new FileInputStream(media.path==null||media.path.isEmpty()?uri.getPath():media.path):context.getContentResolver().openInputStream(uri)){if(input==null)return null;return photo(input);}
    }
}
