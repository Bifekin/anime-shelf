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
import java.util.zip.InflaterInputStream;

public final class EmbeddedMetadata {
    private static final int STREAM_BUFFER_SIZE=8192;
    private static final int MAX_XMP_BYTES=8*1024*1024;
    private static final String PNG_XMP_KEYWORD="XML:com.adobe.xmp";
    private static final byte[] PNG_SIGNATURE={(byte)0x89,'P','N','G',0x0D,0x0A,0x1A,0x0A};

    public static XmpCodec.Data read(InputStream input)throws Exception{
        if(input==null)return new XmpCodec.Data();
        BufferedInputStream in=buffered(input);
        in.mark(16);
        byte[] head=new byte[12];
        int n=readPrefix(in,head);
        in.reset();
        if(n>=2&&(head[0]&0xFF)==0xFF&&(head[1]&0xFF)==0xD8)return readJpeg(in);
        if(n>=8&&matchesPng(head))return readPng(in);
        if(n>=12&&matchesWebp(head))return readWebp(in);
        return new XmpCodec.Data();
    }

    public static XmpCodec.Data readJpeg(InputStream input)throws Exception{
        Metadata metadata=JpegMetadataReader.readMetadata(buffered(input),Arrays.asList(new ExifReader(),new PhotoshopReader(),new IptcReader()));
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

    public static XmpCodec.Data readPng(InputStream input)throws Exception{
        if(input==null)return new XmpCodec.Data();
        BufferedInputStream in=buffered(input);
        byte[] sig=new byte[8];
        if(!readFully(in,sig)||!matchesPng(sig))return new XmpCodec.Data();
        byte[] header=new byte[8];
        while(readFully(in,header)){
            long length=uint32BE(header,0);
            String type=new String(header,4,4,StandardCharsets.ISO_8859_1);
            if("IEND".equals(type))break;
            if(("iTXt".equals(type)||"tEXt".equals(type))&&length>PNG_XMP_KEYWORD.length()&&length<=MAX_XMP_BYTES){
                byte[] chunk=new byte[(int)length];
                if(!readFully(in,chunk))break;
                if(!skipFully(in,4))break;
                byte[] xmp=extractPngXmp(type,chunk);
                if(xmp!=null&&xmp.length>0)return XmpCodec.read(trimTrailingNulls(xmp));
            }else{
                if(!skipFully(in,length+4L))break;
            }
        }
        return new XmpCodec.Data();
    }

    public static XmpCodec.Data readWebp(InputStream input)throws Exception{
        if(input==null)return new XmpCodec.Data();
        BufferedInputStream in=buffered(input);
        byte[] riff=new byte[12];
        if(!readFully(in,riff)||!matchesWebp(riff))return new XmpCodec.Data();
        byte[] header=new byte[8];
        while(readFully(in,header)){
            String fourcc=new String(header,0,4,StandardCharsets.ISO_8859_1);
            long size=uint32LE(header,4);
            long padded=size+(size&1L);
            if("XMP ".equals(fourcc)&&size>0&&size<=MAX_XMP_BYTES){
                byte[] payload=new byte[(int)size];
                if(!readFully(in,payload))break;
                if((size&1L)!=0)skipFully(in,1L);
                byte[] trimmed=trimTrailingNulls(payload);
                if(trimmed.length>0)return XmpCodec.read(trimmed);
            }else{
                if(!skipFully(in,padded))break;
            }
        }
        return new XmpCodec.Data();
    }

    /** Only embedded-only, unedited records can follow embedded metadata automatically. */
    public static void apply(Context context,Models.MediaItem m,XmpCodec.Data data)throws Exception{
        if(m==null||!hasData(data))return;
        AppDatabase db=AppDatabase.get(context);SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            if(!canApply(sql,m.id))return;
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            applyInTransaction(db,sql,new LibraryOps(context),new HashMap<>(),m,data);
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            if(data.tagsPresent)TagSearchIndex.bumpRevision(sql);
            LibrarySchema.bumpLibraryRevision(sql);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    /** Applies embedded metadata for multiple items in one transaction, reusing tag lookups. */
    public static void applyBatch(Context context,Map<Models.MediaItem,XmpCodec.Data> batch)throws Exception{
        if(batch==null||batch.isEmpty())return;
        AppDatabase db=AppDatabase.get(context);SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            applyBatchInTransaction(context,db,sql,batch);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    /** Applies embedded metadata inside an already-open write transaction. */
    static void applyBatchInTransaction(Context context,AppDatabase db,SQLiteDatabase sql,Map<Models.MediaItem,XmpCodec.Data> batch){
        if(batch==null||batch.isEmpty())return;
        List<Map.Entry<Models.MediaItem,XmpCodec.Data>> valid=new ArrayList<>();
        for(Map.Entry<Models.MediaItem,XmpCodec.Data> entry:batch.entrySet()){
            if(entry.getKey()!=null&&hasData(entry.getValue()))valid.add(entry);
        }
        if(valid.isEmpty())return;
        LibraryOps ops=new LibraryOps(context);
        Map<String,Long> tagCache=new HashMap<>();
        boolean syncEnabled=false;
        boolean tagsChanged=false;
        for(Map.Entry<Models.MediaItem,XmpCodec.Data> entry:valid){
            Models.MediaItem m=entry.getKey();
            if(!canApply(sql,m.id))continue;
            if(!syncEnabled){
                sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
                syncEnabled=true;
            }
            applyInTransaction(db,sql,ops,tagCache,m,entry.getValue());
            if(entry.getValue().tagsPresent)tagsChanged=true;
        }
        if(syncEnabled){
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            if(tagsChanged)TagSearchIndex.bumpRevision(sql);
            LibrarySchema.bumpLibraryRevision(sql);
        }
    }

    private static boolean hasData(XmpCodec.Data data){
        return data!=null&&!data.hasUnreadableTags()&&(data.tagsPresent||data.rating!=null||data.favorite!=null);
    }

    private static boolean canApply(SQLiteDatabase sql,long mediaId){
        String[] idArg={""+mediaId};
        try(Cursor q=sql.rawQuery("SELECT 1 FROM media WHERE id=? AND deleted=0",idArg)){if(!q.moveToFirst())return false;}
        try(Cursor q=sql.rawQuery("SELECT status,baseline_hash,saved_at FROM sidecar_jobs WHERE media_id=?",idArg)){
            // An explicitly accepted XMP deletion has a save time but no file hash.
            if(q.moveToFirst()&&(!"SAVED".equals(q.getString(0))||!q.isNull(1)||q.getLong(2)>0))return false;
        }
        try(Cursor q=sql.rawQuery("SELECT 1 FROM media_tags WHERE media_id=? AND source<>'EMBEDDED' LIMIT 1",idArg)){if(q.moveToFirst())return false;}
        return true;
    }

    private static void applyInTransaction(AppDatabase db,SQLiteDatabase sql,LibraryOps ops,Map<String,Long> tagCache,Models.MediaItem m,XmpCodec.Data data){
        if(data.tagsPresent)sql.delete("media_tags","media_id=? AND source='EMBEDDED'",new String[]{""+m.id});
        for(String tag:data.tags){
            if(tag==null)continue;
            String normalized=tag.trim();
            if(normalized.isEmpty())continue;
            Long tagId=tagCache.get(normalized);
            if(tagId==null){
                tagId=ops.resolveTag(normalized);
                tagCache.put(normalized,tagId);
            }
            db.addTagToMedia(m.id,tagId,"EMBEDDED",1);
        }
        if(data.rating!=null)db.setRating(m.id,data.rating);
        if(data.favorite!=null)db.setFavorite(m.id,data.favorite);
        sql.execSQL("INSERT OR IGNORE INTO sidecar_jobs(media_id,status) VALUES(?,'SAVED')",new Object[]{m.id});
    }

    private static BufferedInputStream buffered(InputStream input){
        return input instanceof BufferedInputStream?(BufferedInputStream)input:new BufferedInputStream(input,STREAM_BUFFER_SIZE);
    }

    private static boolean matchesPng(byte[] bytes){
        for(int i=0;i<PNG_SIGNATURE.length;i++)if(bytes[i]!=PNG_SIGNATURE[i])return false;
        return true;
    }

    private static boolean matchesWebp(byte[] bytes){
        return bytes[0]=='R'&&bytes[1]=='I'&&bytes[2]=='F'&&bytes[3]=='F'
                &&bytes[8]=='W'&&bytes[9]=='E'&&bytes[10]=='B'&&bytes[11]=='P';
    }

    private static byte[] extractPngXmp(String type,byte[] chunk)throws IOException{
        int nul=indexOfZero(chunk,0);
        if(nul<=0)return null;
        String keyword=new String(chunk,0,nul,StandardCharsets.ISO_8859_1);
        if(!PNG_XMP_KEYWORD.equals(keyword))return null;
        if("tEXt".equals(type)){
            int start=nul+1;
            return start<chunk.length?Arrays.copyOfRange(chunk,start,chunk.length):null;
        }
        if(nul+3>chunk.length)return null;
        int compressionFlag=chunk[nul+1]&0xFF;
        int compressionMethod=chunk[nul+2]&0xFF;
        int langEnd=indexOfZero(chunk,nul+3);
        if(langEnd<0)return null;
        int transEnd=indexOfZero(chunk,langEnd+1);
        if(transEnd<0)return null;
        int textStart=transEnd+1;
        if(textStart>=chunk.length)return null;
        if(compressionFlag==0)return Arrays.copyOfRange(chunk,textStart,chunk.length);
        if(compressionFlag==1&&compressionMethod==0)return inflate(chunk,textStart,chunk.length-textStart);
        return null;
    }

    private static byte[] inflate(byte[] source,int offset,int length)throws IOException{
        try(InflaterInputStream inflater=new InflaterInputStream(new ByteArrayInputStream(source,offset,length));
            ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[4096];
            int total=0,n;
            while((n=inflater.read(buf))>=0){
                total+=n;
                if(total>MAX_XMP_BYTES)throw new IOException("嵌入 XMP 解压后超过大小限制");
                out.write(buf,0,n);
            }
            return out.toByteArray();
        }
    }

    private static int indexOfZero(byte[] data,int from){
        for(int i=from;i<data.length;i++)if(data[i]==0)return i;
        return -1;
    }

    private static byte[] trimTrailingNulls(byte[] bytes){
        int end=bytes.length;
        while(end>0&&bytes[end-1]==0)end--;
        return end==bytes.length?bytes:Arrays.copyOf(bytes,end);
    }

    private static int readPrefix(InputStream in,byte[] buf)throws IOException{
        int offset=0;
        while(offset<buf.length){
            int n=in.read(buf,offset,buf.length-offset);
            if(n<0)break;
            offset+=n;
        }
        return offset;
    }

    private static boolean readFully(InputStream in,byte[] buf)throws IOException{
        return readPrefix(in,buf)==buf.length;
    }

    private static boolean skipFully(InputStream in,long count)throws IOException{
        long remaining=count;
        byte[] scratch=null;
        while(remaining>0){
            long skipped=in.skip(remaining);
            if(skipped>0){remaining-=skipped;continue;}
            if(scratch==null)scratch=new byte[4096];
            int n=in.read(scratch,0,(int)Math.min(scratch.length,remaining));
            if(n<0)return false;
            remaining-=n;
        }
        return true;
    }

    private static long uint32BE(byte[] b,int off){
        return ((long)(b[off]&0xFF)<<24)|((long)(b[off+1]&0xFF)<<16)|((long)(b[off+2]&0xFF)<<8)|(long)(b[off+3]&0xFF);
    }

    private static long uint32LE(byte[] b,int off){
        return ((long)(b[off]&0xFF))|((long)(b[off+1]&0xFF)<<8)|((long)(b[off+2]&0xFF)<<16)|((long)(b[off+3]&0xFF)<<24);
    }
}
