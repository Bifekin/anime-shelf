package com.animeshelf.app;

import static android.media.MediaMetadataRetriever.*;
import static org.junit.Assert.*;

import android.Manifest;
import android.app.Application;
import android.content.ContentValues;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowMediaMetadataRetriever;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class VideoDimensionsTest {
    private Context context;
    private AppDatabase db;
    private SQLiteDatabase sql;
    private MediaScanner scanner;
    private static class Progress implements MediaScanner.Callback {
        @Override public void onProgress(int done,int total) {}
        @Override public void onDone(int found) {}
        @Override public void onError(String message) { fail(message); }
    }

    @Before public void setup() throws Exception {
        context=RuntimeEnvironment.getApplication();
        // Native SQLite connections belong to one sandbox. Do not close handles from a
        // previous test after Robolectric has already reset its native runtime.
        ReflectionHelpers.setStaticField(AppDatabase.class,"INSTANCE",null);
        context.deleteDatabase("anime_shelf.db");
        Shadows.shadowOf((Application)context).denyPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
        db=AppDatabase.get(context);
        sql=db.getWritableDatabase();
        scanner=new MediaScanner(context,db);
    }

    @After public void releaseDatabase() {
        if(db!=null)db.close();
        ReflectionHelpers.setStaticField(AppDatabase.class,"INSTANCE",null);
    }

    private Models.MediaItem add(int id,int angle,boolean alreadySwapped,boolean legacy) {
        Models.MediaItem m=new Models.MediaItem();
        m.uri="content://rotation/clip-"+id;
        m.relativePath="Movies/";
        m.name="clip-"+id+".mp4";
        m.path="/sample/Movies/"+m.name;
        m.volume="primary";
        m.mime="video/mp4";
        m.video=true;
        m.size=10000;
        m.dateModified=1234000;
        m.duration=4000;
        m.width=alreadySwapped?1080:1920;
        m.height=alreadySwapped?1920:1080;
        m.id=db.upsertMedia(m);
        if(legacy)sql.execSQL("UPDATE media SET metadata_done=1 WHERE id=?",new Object[]{m.id});
        if(angle>=0)track(m,1920,1080,angle);
        return m;
    }

    private void track(Models.MediaItem m,int w,int h,int angle) {
        var src=DataSource.toDataSource(context,Uri.parse(m.uri));
        ShadowMediaMetadataRetriever.addMetadata(src,METADATA_KEY_VIDEO_WIDTH,""+w);
        ShadowMediaMetadataRetriever.addMetadata(src,METADATA_KEY_VIDEO_HEIGHT,""+h);
        ShadowMediaMetadataRetriever.addMetadata(src,METADATA_KEY_VIDEO_ROTATION,""+angle);
        ShadowMediaMetadataRetriever.addMetadata(src,METADATA_KEY_DURATION,"4000");
    }

    private void checkSize(Models.MediaItem item,int w,int h) {
        var m=db.getMedia(item.id);
        assertEquals(w,m.width);
        assertEquals(h,m.height);
        assertTrue(m.metadataRead);
    }

    @Test public void readsRawTrackEvenWithCompleteOrAlreadySwappedProviderDimensions() {
        for(int angle:new int[]{0,90,180,270}){
            for(int prior=0;prior<2;prior++){
                var m=add(angle+prior,angle,prior==1,false);
                scanner.readExif(m);
                boolean flip=angle==90||angle==270;
                checkSize(m,flip?1080:1920,flip?1920:1080);
                scanner.readExif(db.getMedia(m.id));
            }
        }
        var nativePortrait=add(800,0,false,false);
        track(nativePortrait,1080,1920,0);
        scanner.readExif(nativePortrait);
        checkSize(nativePortrait,1080,1920);
        assertEquals(9,scanner.mediaOpenCount.get());
    }

    @Test public void renameDoesNotUndoCorrectionAndNewRevisionIsReadFromScratch() {
        var m=add(3,90,false,false);
        scanner.readExif(m);
        m.width=1920;m.height=1080;
        m.name="renamed.mp4";
        assertEquals(m.id,db.upsertMedia(m));
        checkSize(m,1080,1920);
        m.dateModified++;
        assertEquals(m.id,db.upsertMedia(m));
        var changed=db.getMedia(m.id);
        assertFalse(changed.metadataRead);
        track(changed,1920,1080,180);
        scanner.readExif(changed);
        checkSize(m,1920,1080);
        assertEquals(2,scanner.mediaOpenCount.get());
    }

    @Test public void legacyBackfillResumesWithoutRescanningAndPreservesManualCover() throws Exception {
        List<Models.MediaItem> videos=new ArrayList<>();
        for(int i=0;i<69;i++)videos.add(add(i,270,i%2==0,true));
        long id=videos.get(0).id;
        sql.execSQL("UPDATE media SET cover_frame_ms=400,rating=4,favorite=1 WHERE id=?",new Object[]{id});
        assertTrue(VideoDimensions.pending(sql));
        assertThrows(InterruptedIOException.class,()->scanner.repairVideoDimensions(new Progress(){
            @Override public void onProgress(int done,int total) {scanner.cancelled=true;}
        }));
        assertEquals(64,scanner.mediaOpenCount.get());
        assertTrue(VideoDimensions.pending(sql));
        var next=new MediaScanner(context,db);
        next.repairVideoDimensions(new Progress());
        next.repairVideoDimensions(new Progress());
        assertEquals(5,next.mediaOpenCount.get());
        assertEquals(1,next.exifWriteTransactions);
        assertFalse(VideoDimensions.pending(sql));
        for(var m:videos)checkSize(m,1080,1920);
        var saved=db.getMedia(id);
        assertEquals(400,saved.coverFrameMs);
        assertEquals(4,saved.rating);
        assertTrue(saved.favorite);
        assertEquals(0,next.metadataSidecarReads);
    }

    @Test public void excludesInaccessibleMediaAndDoesNotInvalidateWhenAlreadyCorrect() throws Exception {
        int i=20;
        for(String column:new String[]{"deleted","hidden","excluded","offline"}){
            var m=add(i++,90,false,true);
            sql.execSQL("UPDATE media SET "+column+"=1 WHERE id=?",new Object[]{m.id});
        }
        assertFalse(VideoDimensions.pending(sql));
        var good=add(42,90,true,true);
        String before=BrowseIndexCache.revision(db);
        scanner.repairVideoDimensions(new Progress());
        assertEquals(before,BrowseIndexCache.revision(db));
        checkSize(good,1080,1920);
        assertEquals(1,scanner.mediaOpenCount.get());
        assertFalse(VideoDimensions.pending(sql));
    }

    @Test public void pendingUsesLegacyIndexAndSkipsUnfinishedHiddenTransfers() throws Exception {
        var m=add(51,90,false,true);
        try(var plan=sql.rawQuery("EXPLAIN QUERY PLAN SELECT id"+VideoDimensions.LEGACY_ROWS+" LIMIT 1",null)){
            assertTrue(plan.moveToFirst());
            assertTrue(plan.getString(3),plan.getString(3).contains("idx_video_legacy_dimensions"));
        }
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                +"hidden_path,hidden_sidecar_path,volume_key,hidden_at,image_key,state) VALUES(?,'','','','','','','primary',0,'',0)",new Object[]{m.id});
        assertFalse(VideoDimensions.pending(sql));
        scanner.repairVideoDimensions(new Progress());
        assertEquals(0,scanner.mediaOpenCount.get());
        sql.execSQL("DELETE FROM hidden_records WHERE media_id=?",new Object[]{m.id});
        assertTrue(VideoDimensions.pending(sql));
        scanner.repairVideoDimensions(new Progress());
        checkSize(m,1080,1920);
    }

    @Test public void unreadableTrackKeepsExistingSizeAndAllowsExplicitRetry() throws Exception {
        var m=add(50,-1,false,true);
        scanner.repairVideoDimensions(new Progress());
        assertFalse(VideoDimensions.pending(sql));
        var failed=db.getMedia(m.id);
        assertEquals(1920,failed.width);
        assertEquals(1080,failed.height);
        assertFalse(failed.metadataRead);
        track(m,1920,1080,90);
        scanner.readExif(failed);
        checkSize(m,1080,1920);
    }

    @Test public void concurrentReplacementOrPrivacyChangeRejectsStaleResult() {
        int i=50;
        for(String change:new String[]{"size=size+1","date_modified=date_modified+1",
                "uri=uri || '-new'","hidden=1","offline=1","excluded=1","deleted=1","is_video=0"}){
            var m=add(i++,90,false,true);
            sql.execSQL("UPDATE media SET "+change+" WHERE id=?",new Object[]{m.id});
            ContentValues v=new ContentValues();
            v.put("width",1080);v.put("height",1920);v.put("metadata_done",VideoDimensions.VERIFIED);
            VideoDimensions.apply(sql,m,v,true);
            assertEquals(1,DatabaseUtils.longForQuery(sql,"SELECT COUNT(*) FROM media WHERE id=?"
                    +" AND width=1920 AND height=1080 AND metadata_done=1 AND gps_present IS NULL",
                    new String[]{""+m.id}));
        }
    }
}
