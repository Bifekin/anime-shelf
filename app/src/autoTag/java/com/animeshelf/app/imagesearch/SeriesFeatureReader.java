package com.animeshelf.app.imagesearch;

import android.database.Cursor;

import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.VectorSimd;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Join the six-block SQLite descriptor with the existing ASV3 stream in media-ID order. */
final class SeriesFeatureReader {
    private static final int DIM = ImageSearchIndex.DINO_DIMS;
    private static final int HEADER = SimilarImageMatcher.HEADER;
    private static final Pattern PIXIV = Pattern.compile("^(\\d{6,12})_p[0-9]{1,5}(?:_master[0-9]+|_square[0-9]+)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEQUENCE = Pattern.compile("^(.{3,100}?)[ _-]+(?:[pP]?[0-9]{1,4}|\\([0-9]{1,4}\\))$");

    static int hint(String filename,String path){
        if(filename==null || filename.length()>160)return 0;
        int dot=filename.lastIndexOf('.');
        String stem=dot>0?filename.substring(0,dot):filename;
        Matcher pixiv=PIXIV.matcher(stem);
        if(pixiv.matches())return ("pixiv/"+pixiv.group(1)).hashCode();
        if(path==null||path.isEmpty())return 0;
        Matcher series=SEQUENCE.matcher(stem);
        if(!series.matches())return 0;
        String prefix=series.group(1).toLowerCase(Locale.ROOT);
        switch(prefix){
            case "img": case "dsc": case "pxl": case "image": case "screenshot":
            case "photo": case "download": case "picture": return 0;
        }
        for(int i=0;i<prefix.length();i++)if(Character.isLetter(prefix.charAt(i)))
            return 31*path.hashCode()+prefix.hashCode();
        return 0;
    }

    // The six-block descriptor is not part of ASV3. Always read it from the same
    // indexed revision. Legacy rows with only a global vector can still participate.
    String columns(){
        return "e.media_id,e.digest,CASE WHEN length(e.dino)="+(6*DIM)
                +" THEN e.dino ELSE e.dino_global END,m.stack_id,m.name,m.relative_path"
                +(mapped==null?",substr(e.summary,1,"+HEADER+"),e.sscd":"");
    }

    private final ByteBuffer mapped;
    private final int count;
    private final long offset;
    private final long[] skipped;
    private final ImageSearchVectorCache.DeltaRecord[] deltas;
    private final byte[] header=new byte[HEADER], copy=new byte[ImageSearchIndex.SSCD_DIMS];
    private int slot,delta;

    SeriesFeatureReader(ImageSearchVectorCache.CacheSnapshot snapshot){
        mapped=snapshot==null||snapshot.mapped==null?null:snapshot.mapped.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        count=mapped==null?0:snapshot.mainCount;
        offset=mapped==null?0:mapped.getLong(16);
        skipped=mapped==null?null:snapshot.skipMainIds;
        deltas=mapped==null?null:snapshot.deltaUpserts.clone();
        if(deltas!=null)Arrays.sort(deltas,Comparator.comparingLong(r->r.id));
    }

    static final class StaleSnapshot extends IOException {}

    boolean add(Cursor row,SeriesMatcher matcher)throws IOException{
        long id=row.getLong(0);
        String digest=row.getString(1);
        byte[] dino=row.getBlob(2);
        if(dino==null||(dino.length!=DIM&&dino.length!=6*DIM))return false;
        byte[] fingerprint=header,sscd=copy;
        if(mapped==null){
            fingerprint=row.getBlob(6);
            sscd=row.getBlob(7);
        }else{
            long hi=ImageSearchVectorCache.digestHash1(digest),lo=ImageSearchVectorCache.digestHash2(digest);
            while(delta<deltas.length&&deltas[delta].id<id)delta++;
            if(delta<deltas.length&&deltas[delta].id==id){
                var record=deltas[delta++];
                if(record.digestHi!=hi||record.digestLo!=lo)throw new StaleSnapshot();
                fingerprint=record.summary;
                sscd=record.sscd;
            }else{
                if(skipped.length>0&&Arrays.binarySearch(skipped,id)>=0)throw new StaleSnapshot();
                int at;
                do{
                    if(slot>=count)throw new StaleSnapshot();
                    at=VectorSimd.checkedRecord(mapped,offset,slot++);
                }while(mapped.getLong(at)<id);
                if(mapped.getLong(at)!=id||mapped.getLong(at+8)!=hi||mapped.getLong(at+16)!=lo
                        ||mapped.getInt(at+24)<HEADER)throw new StaleSnapshot();
                mapped.position(at+36+DIM);
                mapped.get(copy);
                mapped.get(header);
            }
        }
        if(fingerprint==null||fingerprint.length<HEADER||sscd==null||sscd.length!=copy.length){
            if(mapped!=null)throw new StaleSnapshot();
            return false;
        }
        matcher.add(id,digest,fingerprint,dino,sscd,row.getLong(3),hint(row.getString(4),row.getString(5)));
        return true;
    }
}
