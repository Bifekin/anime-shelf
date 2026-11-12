package com.animeshelf.app;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.drew.imaging.jpeg.JpegMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.*;
import com.drew.metadata.iptc.*;
import com.drew.metadata.photoshop.PhotoshopReader;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class EmbeddedMetadata {
    public static XmpCodec.Data readJpeg(InputStream input)throws Exception{
        Metadata metadata=JpegMetadataReader.readMetadata(input,Arrays.asList(new ExifReader(),new PhotoshopReader(),new IptcReader()));
        XmpCodec.Data data=new XmpCodec.Data();
        for(IptcDirectory directory:metadata.getDirectoriesOfType(IptcDirectory.class)){
            String[] keywords=directory.getStringArray(IptcDirectory.TAG_KEYWORDS);
            if(keywords!=null)for(String tag:keywords)if(tag!=null&&!tag.trim().isEmpty())data.tags.add(tag.trim());
        }
        for(ExifIFD0Directory directory:metadata.getDirectoriesOfType(ExifIFD0Directory.class)){
            byte[] keywords=directory.getByteArray(ExifDirectoryBase.TAG_WIN_KEYWORDS);
            if(keywords!=null)for(String tag:new String(keywords,StandardCharsets.UTF_16LE).replace("\u0000","").split(";"))
                if(!tag.trim().isEmpty())data.tags.add(tag.trim());
            Integer rating=directory.getInteger(ExifDirectoryBase.TAG_RATING);
            if(rating!=null&&rating>=0&&rating<=5)data.rating=rating;
        }
        data.tagsPresent=!data.tags.isEmpty();return data;
    }
    /** Only embedded-only, unedited records can follow embedded metadata automatically. */
    public static void apply(Context context,Models.MediaItem m,XmpCodec.Data data)throws Exception{
        if(data==null||(!data.tagsPresent&&data.rating==null&&data.favorite==null))return;
        AppDatabase db=AppDatabase.get(context);SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            try(Cursor q=sql.rawQuery("SELECT 1 FROM media WHERE id=? AND deleted=0",new String[]{""+m.id})){if(!q.moveToFirst())return;}
            try(Cursor q=sql.rawQuery("SELECT status,baseline_hash,saved_at FROM sidecar_jobs WHERE media_id=?",new String[]{""+m.id})){
                // An explicitly accepted XMP deletion has a save time but no file hash.
                if(q.moveToFirst()&&(!"SAVED".equals(q.getString(0))||!q.isNull(1)||q.getLong(2)>0))return;
            }
            try(Cursor q=sql.rawQuery("SELECT 1 FROM media_tags WHERE media_id=? AND source<>'EMBEDDED' LIMIT 1",new String[]{""+m.id})){if(q.moveToFirst())return;}
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            if(data.tagsPresent)sql.delete("media_tags","media_id=? AND source='EMBEDDED'",new String[]{""+m.id});
            LibraryOps ops=new LibraryOps(context);for(String tag:data.tags)db.addTagToMedia(m.id,ops.resolveTag(tag),"EMBEDDED",1);
            if(data.rating!=null)db.setRating(m.id,data.rating);if(data.favorite!=null)db.setFavorite(m.id,data.favorite);
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id,status) VALUES(?,'SAVED')",new Object[]{m.id});
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
}
