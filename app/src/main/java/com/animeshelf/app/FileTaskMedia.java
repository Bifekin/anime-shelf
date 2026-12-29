package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenSql;
import java.util.*;

/** History is a view of the current library, never a second source of permission to see an image. */
final class FileTaskMedia {
    static final String EPOCH="fileHistoryEpoch", VISIBILITY="fileHistoryVisibility";
    private static final String LIVE="m.deleted=0 AND m.hidden=0 AND m.offline=0 AND m.excluded=0"
            +HiddenSql.notPending("m");
    private static volatile long hiddenChanges;

    static void hiddenChanged(){hiddenChanges++;}
    record Stamp(long epoch,long visibility,long hidden) {
        boolean current(Context c){
            return Objects.equals(AppDatabase.get(c).cachedFileEpoch(),epoch)
                    &&visibility==HiddenPrefs.visibilityRevision()&&hidden==hiddenChanges;
        }
    }
    static Stamp stamp(Context c){
        return new Stamp(FileJobs.epoch(c),HiddenPrefs.visibilityRevision(),hiddenChanges);
    }
    static boolean visible(AppDatabase db,long id){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media m WHERE "+LIVE+" AND m.id=?",
                new String[]{Long.toString(id)})){return c.moveToFirst();}
    }
    static Map<Long,Models.MediaItem> visible(AppDatabase db,Collection<Long> ids){
        if(ids.isEmpty())return Map.of();
        List<Long> all=new ArrayList<>(new LinkedHashSet<>(ids));
        Map<Long,Models.MediaItem> result=new LinkedHashMap<>();
        for(int i=0;i<all.size();i+=240){
            var part=all.subList(i,Math.min(i+240,all.size()));
            for(var m:db.rawMedia("SELECT m.* FROM media m WHERE "+LIVE+" AND m.id IN("
                    +BulkMetadataEdit.marks(part.size())+") ORDER BY m.id",StackRepository.args(part),false))
                result.put(m.id,m);
        }
        return result;
    }

    /** These are disposable page objects, never the worker's raw items. */
    static void sanitize(Context c,List<FileJobs.Item> page){
        if(page.isEmpty())return;
        List<Long> ids=new ArrayList<>();
        for(var i:page)ids.add(i.media);
        var display=visible(AppDatabase.get(c),ids);
        for(var item:page){
            item.preview=display.get(item.media);
            item.sourceProof=null;
            if(item.preview==null){
                item.name="不可见或已移除的媒体";
                item.uri=item.sourcePath=item.dir=item.target=null;
                item.error="";
                item.redacted=true;
            }
        }
    }

    static Set<Long> hidden(AppDatabase db,List<Long> selection){
        Set<Long> hidden=new HashSet<>();
        for(int start=0;start<selection.size();start+=240){
            var part=selection.subList(start,Math.min(start+240,selection.size()));
            try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id FROM media WHERE hidden=1 AND id IN("
                    +BulkMetadataEdit.marks(part.size())+")",StackRepository.args(part))){
                while(c.moveToNext())hidden.add(c.getLong(0));
            }
        }
        return hidden;
    }

    private FileTaskMedia(){}
}
