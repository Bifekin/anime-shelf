package com.animeshelf.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.view.View;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk={29,34}) @GraphicsMode(GraphicsMode.Mode.LEGACY)
public class GpsPresenceTest {
    Context c;AppDatabase db;
    @Before public void setup()throws Exception{new ActivitySmokeTest().setup();c=RuntimeEnvironment.getApplication();db=AppDatabase.get(c);Shadows.shadowOf((Application)c).denyPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);}
    File jpeg(String name,boolean gps)throws Exception{
        File file=new File(c.getCacheDir(),name);try(InputStream in=getClass().getResourceAsStream("/iptc.jpg")){Files.copy(in,file.toPath(),StandardCopyOption.REPLACE_EXISTING);}
        ExifInterface ex=new ExifInterface(file);for(String key:new String[]{ExifInterface.TAG_GPS_LATITUDE,ExifInterface.TAG_GPS_LATITUDE_REF,ExifInterface.TAG_GPS_LONGITUDE,ExifInterface.TAG_GPS_LONGITUDE_REF})ex.setAttribute(key,null);if(gps)ex.setLatLong(0,0);ex.saveAttributes();return file;
    }
    Models.MediaItem media(File file){Models.MediaItem m=new Models.MediaItem();m.uri=Uri.fromFile(file).toString();m.path=file.getAbsolutePath();m.name=file.getName();m.mime="image/jpeg";m.size=file.length();m.dateModified=file.lastModified();m.id=db.upsertMedia(m);return m;}
    Boolean flag(long id){try(Cursor q=db.getReadableDatabase().rawQuery("SELECT gps_present FROM media WHERE id=?",new String[]{""+id})){assertTrue(q.moveToFirst());return q.isNull(0)?null:q.getInt(0)==1;}}
    Set<Long> ids(String op,String value){SmartRule r=new SmartRule();r.conditions.add(new SmartRule.Condition("hasGps",op,value));r.validate();LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();return new HashSet<>(q.ids(db));}
    @Test public void originalPhotoAndVideoPresenceDistinguishAbsentAndMalformed()throws Exception{
        try(InputStream in=new FileInputStream(jpeg("present.jpg",true))){assertEquals(Boolean.TRUE,GpsPresence.photo(in));}
        File absent=jpeg("absent.jpg",false);try(InputStream in=new FileInputStream(absent)){assertEquals(Boolean.FALSE,GpsPresence.photo(in));}
        ExifInterface ex=new ExifInterface(absent);ex.setAttribute(ExifInterface.TAG_GPS_LATITUDE,"10/1,0/1,0/1");ex.saveAttributes();try(InputStream in=new FileInputStream(absent)){assertNull(GpsPresence.photo(in));}
        assertEquals(Boolean.TRUE,GpsPresence.video("+00.0000+000.0000/"));assertEquals(Boolean.TRUE,GpsPresence.video("-90.0+180.0+15.0/"));assertEquals(Boolean.FALSE,GpsPresence.video(null));assertNull(GpsPresence.video("+91.0+000.0/"));assertNull(GpsPresence.video("redacted"));
    }
    @Test public void deniedOrUnreadableSourcesStayUnknownAndKnownFlagsAreReadOnly()throws Exception{
        Models.MediaItem m=media(jpeg("read.jpg",true));assertNull(GpsPresence.scanOne(c,db,m));assertNull(flag(m.id));
        try{GpsPresence.original(c,Uri.parse("content://media/external/images/media/1"));fail();}catch(IOException expected){}
        Shadows.shadowOf((Application)c).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);assertTrue("Permission must be granted before raw metadata I/O",GpsPresence.allowed(c));
        assertEquals("1",GpsPresence.original(c,Uri.parse("content://media/external/images/media/1")).getQueryParameter("requireOriginal"));
        byte[] before=Files.readAllBytes(new File(m.path).toPath());long modified=new File(m.path).lastModified();db.addTagToMedia(m.id,"保持标签","MANUAL",1);long revision=db.getReadableDatabase().compileStatement("SELECT revision FROM sidecar_jobs WHERE media_id="+m.id).simpleQueryForLong();
        assertEquals(Boolean.TRUE,GpsPresence.read(c,m));assertEquals(m.uri,db.getMedia(m.id).uri);assertEquals(m.size,db.getMedia(m.id).size);assertEquals(m.dateModified,db.getMedia(m.id).dateModified);assertEquals(Boolean.TRUE,GpsPresence.scanOne(c,db,m));assertEquals(Boolean.TRUE,flag(m.id));assertEquals(revision,db.getReadableDatabase().compileStatement("SELECT revision FROM sidecar_jobs WHERE media_id="+m.id).simpleQueryForLong());assertEquals("保持标签",db.getTagsForMedia(m.id).get(0).name);assertArrayEquals(before,Files.readAllBytes(new File(m.path).toPath()));assertEquals(modified,new File(m.path).lastModified());
        Models.MediaItem missing=new Models.MediaItem();missing.uri="file:///nonexistent/gps.jpg";missing.name="missing.jpg";missing.id=db.upsertMedia(missing);assertNull(GpsPresence.scanOne(c,db,missing));assertNull(flag(missing.id));
    }
    @Test public void unknownNeverMatchesNoGpsIncludingNegationAndBooleanGroups()throws Exception{
        Models.MediaItem yes=media(jpeg("yes.jpg",true)),no=media(jpeg("no.jpg",false)),unknown=new Models.MediaItem();unknown.name="unknown.jpg";unknown.uri="content://unknown/1";unknown.id=db.upsertMedia(unknown);db.getWritableDatabase().execSQL("UPDATE media SET gps_present=1 WHERE id=?",new Object[]{yes.id});db.getWritableDatabase().execSQL("UPDATE media SET gps_present=0 WHERE id=?",new Object[]{no.id});
        assertEquals(Collections.singleton(yes.id),ids("eq","true"));assertEquals(Collections.singleton(no.id),ids("eq","0"));assertEquals(Collections.singleton(no.id),ids("neq","1"));assertEquals(Collections.singleton(unknown.id),ids("isEmpty",""));assertEquals(new HashSet<>(Arrays.asList(yes.id,no.id)),ids("isNotEmpty",""));SmartRule r=new SmartRule();r.not=true;r.conditions.add(new SmartRule.Condition("hasGps","eq","1"));LibraryQuery q=new LibraryQuery();q.mode="smart";q.rule=r.toJson();assertEquals(Collections.singletonList(no.id),q.ids(db));r.conditions.get(0).value="maybe";assertEquals("0=1",r.toSql().where);
    }
    @Test public void contentChangesInvalidatePresenceButRenameAndStaleReadsDoNotOverwrite()throws Exception{
        Models.MediaItem m=media(jpeg("original.jpg",false));db.getWritableDatabase().execSQL("UPDATE media SET gps_present=1 WHERE id=?",new Object[]{m.id});m.name="renamed.jpg";db.upsertMedia(m);assertEquals(Boolean.TRUE,flag(m.id));Models.MediaItem stale=db.getMedia(m.id);m.size++;db.upsertMedia(m);assertNull(flag(m.id));assertNull(GpsPresence.scanOne(c,db,stale));db.getWritableDatabase().execSQL("UPDATE media SET gps_present=0 WHERE id=?",new Object[]{m.id});m.dateModified++;db.upsertMedia(m);assertNull(flag(m.id));
    }
    @Test public void explicitPassReportsUnresolvedSourcesAndRespectsCancellation()throws Exception{
        Models.MediaItem m=media(jpeg("scan.jpg",false));Models.MediaItem missing=new Models.MediaItem();missing.name="unknown.jpg";missing.uri="file:///not-here.jpg";missing.id=db.upsertMedia(missing);int[] done={-1},progress={0};String[] error={null};MediaScanner.Callback cb=new MediaScanner.Callback(){public void onProgress(int n,int total){progress[0]=n;}public void onDone(int n){done[0]=n;}public void onError(String s){error[0]=s;}};
        new MediaScanner(c,db).scanGps(cb);assertNotNull(error[0]);assertEquals(-1,done[0]);assertNull(flag(m.id));Shadows.shadowOf((Application)c).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);assertTrue("Permission must be granted before raw metadata I/O",GpsPresence.allowed(c));error[0]=null;new MediaScanner(c,db).scanGps(cb);assertNull(error[0]);assertEquals(1,done[0]);assertEquals(2,progress[0]);assertEquals(Boolean.FALSE,flag(m.id));assertNull(flag(missing.id));MediaScanner cancelled=new MediaScanner(c,db);cancelled.cancelled=true;done[0]=-1;cancelled.scanGps(cb);assertEquals(-1,done[0]);assertTrue(error[0].contains("暂停"));
    }
    @Test public void oldBackupIsRejectedWithoutChangingTheCurrentLibrary()throws Exception{
        Models.MediaItem m=media(jpeg("old.jpg",false));db.addTagToMedia(m.id,"原标签","MANUAL",1);long album=db.createAlbum("原相册",null,false,null);db.addToAlbum(album,Collections.singletonList(m.id));SQLiteDatabase old=SQLiteDatabase.openOrCreateDatabase(new File(c.getCacheDir(),"old-gps-schema.db"),null);File archive=new File(c.getCacheDir(),"gps-old.zip");
        try{try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT name,sql FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata'",null)){while(rows.moveToNext()){String sql=rows.getString(1);if("media".equals(rows.getString(0)))sql=sql.replace(", gps_present INTEGER CHECK(gps_present IN(0,1) OR gps_present IS NULL)","").replace(",gps_present INTEGER CHECK(gps_present IN(0,1) OR gps_present IS NULL)","");old.execSQL(sql);}}
            try(Cursor columns=old.rawQuery("PRAGMA table_info(media)",null)){while(columns.moveToNext())assertNotEquals("gps_present",columns.getString(1));}for(String table:LibraryBackup.TABLES)try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT * FROM "+table,null)){while(rows.moveToNext()){ContentValues values=new ContentValues();android.database.DatabaseUtils.cursorRowToContentValues(rows,values);if("media".equals(table))values.remove("gps_present");old.insertOrThrow(table,null,values);}}old.setVersion(11);try(OutputStream out=new FileOutputStream(archive)){LibraryBackup.write(old,out,c);}db.onUpgrade(old,11,12);try(Cursor q=old.rawQuery("SELECT gps_present,date_modified FROM media WHERE id=?",new String[]{""+m.id})){assertTrue(q.moveToFirst());assertTrue(q.isNull(0));assertEquals(m.dateModified,q.getLong(1));}assertEquals(1,old.compileStatement("SELECT COUNT(*) FROM media_tags").simpleQueryForLong());
        }finally{old.close();}
        db.getWritableDatabase().execSQL("UPDATE media SET gps_present=1");
        assertThrows(IOException.class,()->LibraryBackup.inspect(c,Uri.fromFile(archive)));
        assertEquals(Boolean.TRUE,flag(m.id));assertEquals("原标签",db.getTagsForMedia(m.id).get(0).name);assertEquals(1,db.getAlbum(album).count);
    }
    @Test public void currentBackupRoundTripsGpsAndTags()throws Exception{
        Models.MediaItem m=media(jpeg("current.jpg",false));db.addTagToMedia(m.id,"当前标签","MANUAL",1);
        db.getWritableDatabase().execSQL("UPDATE media SET gps_present=1 WHERE id=?",new Object[]{m.id});
        File archive=new File(c.getCacheDir(),"gps-current.zip");
        try(OutputStream out=new FileOutputStream(archive)){LibraryBackup.write(db.getReadableDatabase(),out,c);}
        org.json.JSONObject staged=LibraryBackup.inspect(c,Uri.fromFile(archive));
        db.getWritableDatabase().execSQL("UPDATE media SET gps_present=0 WHERE id=?",new Object[]{m.id});
        LibraryBackup.restore(c,staged);assertEquals(Boolean.TRUE,flag(m.id));assertEquals("当前标签",db.getTagsForMedia(m.id).get(0).name);
    }
    @Test public void editorUsesTypedChoiceAndOptInPermissionRatherThanDeviceLocation()throws Exception{
        try(ActivityController<SmartAlbumActivity> host=Robolectric.buildActivity(SmartAlbumActivity.class).setup()){
            SmartAlbumActivity a=host.get();a.name.setCursorVisible(false);a.name.clearFocus();a.openCondition(a.editor,null,new SmartRule.Condition("hasGps","eq","0"));SmartAlbumActivity.ConditionForm form=a.activeForm;form.value.setCursorVisible(false);form.value.clearFocus();assertEquals(View.GONE,form.value.getVisibility());assertEquals(View.VISIBLE,form.readGps.getVisibility());assertTrue(form.choose.getText().toString().contains("不带 GPS"));form.readGps.performClick();AlertDialog permission=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();permission.getButton(-2).performClick();assertFalse(GpsPresence.allowed(a));assertNull(Shadows.shadowOf(a).getLastRequestedPermission());a.onRequestPermissionsResult(GpsMetadataUi.REQUEST,new String[]{Manifest.permission.ACCESS_MEDIA_LOCATION},new int[]{-1});assertEquals("0",form.value().value);a.activeDialog.getButton(-1).performClick();assertEquals("hasGps",a.draft().conditions.get(0).field);
        }
    }
}
