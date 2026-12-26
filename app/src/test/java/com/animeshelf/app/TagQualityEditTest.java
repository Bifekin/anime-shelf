package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.TagQualityEdit.Preview;
import com.animeshelf.app.TagQualityEdit.Request;
import com.animeshelf.app.security.AppLockManager;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static com.animeshelf.app.TagQualityEdit.Kind.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class TagQualityEditTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private SQLiteDatabase sql;
    private TagQualityEdit edit;
    private long tag;

    @Before public void before() throws Exception {
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        f.setup();
        sql=f.db.getWritableDatabase();
        edit=new TagQualityEdit(f.context);
        tag=f.db.createTag("blue_hair");
    }

    @After public void after() {
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        f.close();
    }

    private Preview preview(Request request) { return edit.preview(request,new CancellationSignal()); }
    private int apply(Preview preview) { return edit.commit(preview,new CancellationSignal()); }
    private Request rename(String name,boolean keep) {
        return new Request(RENAME,List.of(tag),name,keep,0);
    }
    private long attach(String name) throws Exception {
        long image=f.media(name).id;
        f.db.addTagToMedia(image,tag,"MANUAL",1);
        return image;
    }
    private int revision(long image) {
        return f.scalar("SELECT revision FROM sidecar_jobs WHERE media_id="+image);
    }

    @Test public void previewAndRenameLeaveOriginalsAndDiskAloneAndPreserveModels() throws Exception {
        long saved=attach("one.png"), dirty=attach("two.png");
        var manager=new SidecarManager(f.context,f.db);
        assertTrue(manager.exportById(saved));
        var source=new File(f.directory,"one.png").toPath();
        var side=new File(f.directory,"one.xmp").toPath();
        byte[] raw=Files.readAllBytes(side),image=Files.readAllBytes(source);
        int savedRev=revision(saved), dirtyRev=revision(dirty);
        sql.execSQL("INSERT INTO assist_mapping VALUES('sky',"+tag+"),('blue_hair',"+tag+")");
        sql.execSQL("INSERT INTO assist_personal(tag_id,enabled,level) VALUES("+tag+",1,2)");
        sql.execSQL("INSERT INTO assist_ignore_tags VALUES("+tag+")");
        sql.execSQL("INSERT INTO assist_rejected VALUES('blue_hair',"+saved+")");
        int previous=f.scalar("SELECT total_changes()");
        Preview plan=preview(rename("蓝发",true));
        assertEquals(1,plan.changes());
        assertTrue(plan.message().contains("关联 2"));
        assertTrue(plan.message().contains("手动映射 2"));
        assertTrue(plan.message().contains("重新创建旧标签"));
        assertEquals(previous,f.scalar("SELECT total_changes()"));
        assertEquals(1,apply(plan));
        assertThrows(IllegalStateException.class,()->apply(plan));
        assertEquals("蓝发",f.db.getTag(tag).name);
        assertEquals(List.of("blue_hair"),f.db.getTagAliases(tag));
        assertEquals(tag,new LibraryOps(f.context).resolveTag("blue_hair"));
        assertEquals("PENDING",f.state(saved));
        assertEquals("PENDING",f.state(dirty));
        assertEquals(savedRev+1,revision(saved));
        assertEquals(dirtyRev+1,revision(dirty));
        assertEquals(2,f.scalar("SELECT count(*) FROM media_tags WHERE tag_id="+tag+" AND source='MANUAL'"));
        assertEquals(2,f.scalar("SELECT count(*) FROM assist_mapping WHERE tag_id="+tag));
        assertEquals(2,f.scalar("SELECT level FROM assist_personal WHERE enabled=1 AND tag_id="+tag));
        assertEquals(1,f.scalar("SELECT count(*) FROM assist_ignore_tags WHERE tag_id="+tag));
        assertEquals(1,f.scalar("SELECT count(*) FROM assist_rejected WHERE media_id="+saved));
        assertArrayEquals(image,Files.readAllBytes(source));
        assertArrayEquals(raw,Files.readAllBytes(side));
        assertFalse(new File(f.directory,"two.xmp").exists());
        // External adoption remains literal, even when the old name was retained as an alias.
        assertTrue(manager.importSidecar(f.db.getMedia(saved),true));
        assertEquals("blue_hair",f.db.getTagsForMedia(saved).get(0).name);
        assertNotEquals(tag,f.db.getTagsForMedia(saved).get(0).id);
        assertTrue(f.db.getTagAliases(tag).isEmpty());
        assertEquals("蓝发",f.db.getTagsForMedia(dirty).get(0).name);
    }

    @Test public void ownAliasCanBePromotedAndOtherOwnersAreNeverSilentlyReassigned() {
        long other=f.db.createTag("青色");
        f.db.addTagAlias(tag,"蓝发");
        f.db.addTagAlias(other,"青发");
        assertThrows(IllegalArgumentException.class,()->preview(rename("青发",true)));
        assertThrows(IllegalArgumentException.class,()->preview(rename("青色",false)));
        assertThrows(IllegalArgumentException.class,()->preview(rename("　",true)));
        sql.execSQL("INSERT INTO tag_aliases VALUES('blue_hair',"+other+")");
        assertThrows(IllegalArgumentException.class,()->preview(rename("蓝发",true)));
        var promote=preview(rename("蓝发",false));
        assertTrue(promote.message().contains("转为正式名"));
        assertEquals(1,apply(promote));
        assertTrue(f.db.getTagAliases(tag).isEmpty());
        assertEquals("蓝发",f.db.getTag(tag).name);
        assertTrue(f.db.getTagAliases(other).containsAll(List.of("青发","blue_hair")));
    }

    @Test public void aliasChangesAreExactDoNotQueueAndInvalidateSearch() throws Exception {
        long image=attach("test.png");
        assertTrue(new SidecarManager(f.context,f.db).exportById(image));
        int unchanged=revision(image);
        var add=new Request(ADD_ALIAS,List.of(tag),"蓝发",false,0);
        var remove=new Request(REMOVE_ALIAS,List.of(tag),"蓝发",false,0);
        assertEquals(1,apply(preview(add)));
        assertEquals(Set.of(tag),TagSearchIndex.matchingTagIdSet(sql,"蓝发"));
        assertThrows(IllegalArgumentException.class,()->preview(add));
        var stale=preview(remove);
        assertTrue(f.db.deleteTagAlias(tag,"蓝发"));
        long other=f.db.createTag("青发");
        f.db.addTagAlias(other,"蓝发");
        assertThrows(IllegalStateException.class,()->apply(stale));
        assertThrows(IllegalStateException.class,()->preview(remove));
        sql.execSQL("INSERT INTO tag_aliases VALUES(' 蓝发 ',"+tag+")");
        assertEquals(1,apply(preview(new Request(REMOVE_ALIAS,List.of(tag)," 蓝发 ",false,0))));
        assertEquals(List.of("蓝发"),f.db.getTagAliases(other));
        assertEquals(Set.of(other),TagSearchIndex.matchingTagIdSet(sql,"蓝发"));
        assertEquals(unchanged,revision(image));
        assertEquals("SAVED",f.state(image));
    }

    @Test public void joiningSpecialFixedGroupKeepsOtherGroupsAndModelPreferences() throws Exception {
        long image=attach("fixed.png");
        int unchanged=revision(image);
        long other=f.db.createTag("black_hair");
        var groups=new TagGroups(f.db);
        long from=groups.create("发色"),to=groups.create("角色");
        groups.addTagsToGroup(from,List.of(tag,other));
        groups.add(to,other);
        sql.execSQL("UPDATE tag_groups SET recent_count=3,frequent_count=4 WHERE id="+to);
        sql.execSQL("INSERT INTO assist_personal(tag_id,enabled,level) VALUES("+tag+",1,1)");
        var request=new Request(JOIN,List.of(tag,other,tag),"",false,to,from);
        var plan=preview(request);
        assertEquals(1,plan.changes());
        assertTrue(plan.message().contains("个性化资格"));
        assertEquals(1,apply(plan));
        assertEquals(0,apply(preview(request)));
        assertEquals(Set.of(from,to),groups.forTag(tag));
        assertEquals(Set.of(from,to),groups.forTag(other));
        assertEquals(3,groups.get(to).recentCount);
        assertEquals(4,groups.get(to).frequentCount);
        assertEquals(unchanged,revision(image));
        var model=new AssistStore(f.db);
        assertTrue(AssistRank.characterTags(model).contains(tag));
        assertTrue(PersonalSettings.restricted(model,TagDraft.load(f.db,List.of()),List.of()).contains(tag));
        groups.changeMemberships(List.of(tag),List.of(to),false);
        assertFalse(PersonalSettings.restricted(model,TagDraft.load(f.db,List.of()),List.of()).contains(tag));
        assertTrue(PersonalSettings.load(model).get(tag).enabled());
    }

    @Test public void staleScopesAndChangedGroupMembershipRejectTheWholeBatch() {
        var groups=new TagGroups(f.db);
        long from=groups.create("插画"),to=groups.create("待核对"),other=f.db.createTag("背景");
        var free=new Request(RENAME,List.of(tag),"新名",true,0,TagGroups.UNGROUPED);
        var approved=preview(free);
        groups.add(from,tag);
        assertThrows(IllegalStateException.class,()->apply(approved));
        assertThrows(IllegalStateException.class,()->preview(free));
        var scoped=new Request(JOIN,List.of(other,tag),null,false,to,from);
        sql.execSQL("UPDATE tag_groups SET recent_count=5 WHERE id="+from);
        TagGroups.recordUse(f.db,other,100);
        assertThrows(IllegalStateException.class,()->preview(scoped));
        groups.add(from,other);
        var joined=preview(scoped);
        groups.changeMemberships(List.of(tag),List.of(from),false);
        assertThrows(IllegalStateException.class,()->apply(joined));
        assertFalse(groups.forTag(other).contains(to));
    }

    @Test public void sameCountDifferentImagesOrUpdatedJobRevisionInvalidateConfirmation() throws Exception {
        long a=attach("before.png"), b=f.media("after.png").id;
        var plan=preview(rename("新名",true));
        sql.execSQL("UPDATE media_tags SET media_id=? WHERE media_id=?",new Object[]{b,a});
        assertThrows(IllegalStateException.class,()->apply(plan));
        sql.execSQL("UPDATE media_tags SET media_id=? WHERE media_id=?",new Object[]{a,b});
        var again=preview(rename("新名",true));
        sql.execSQL("UPDATE sidecar_jobs SET revision=revision+1 WHERE media_id="+a);
        assertThrows(IllegalStateException.class,()->apply(again));
        assertEquals("blue_hair",f.db.getTag(tag).name);
    }

    @Test public void hiddenOfflineExcludedOrDeletedRelationsNeverLeakCountsOrNames() throws Exception {
        long id=attach("secret.png");
        attach("visible.png");
        for (String flag:List.of("hidden","deleted","excluded","offline")) {
            var plan=preview(rename("蓝发",true));
            sql.execSQL("UPDATE media SET "+flag+"=1 WHERE id="+id);
            assertThrows(IllegalStateException.class,()->apply(plan));
            var denied=assertThrows(IllegalStateException.class,()->preview(rename("蓝发",true)));
            assertFalse(denied.getMessage().contains("secret"));
            assertFalse(denied.getMessage().matches(".*[0-9].*"));
            assertEquals("blue_hair",f.db.getTag(tag).name);
            sql.execSQL("UPDATE media SET "+flag+"=0 WHERE id="+id);
        }
    }

    @Test public void aliasAndGroupPreviewCannotRedisplayTagsWithNoReadableOwners() throws Exception {
        long id=attach("private.png");
        long group=new TagGroups(f.db).create("色调");
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+id);
        for (Request r:List.of(new Request(ADD_ALIAS,List.of(tag),"蓝发",false,0),
                new Request(JOIN,List.of(tag),"",false,group))) {
            var failure=assertThrows(IllegalStateException.class,()->preview(r));
            assertFalse(failure.getMessage().contains("blue_hair"));
            assertFalse(failure.getMessage().contains("private"));
        }
    }

    @Test public void activeQueueJournalReceiptAndConflictStatesAreNeverReset() throws Exception {
        long image=attach("job.png");
        int revision=revision(image);
        for (String status:List.of("CONFLICT","FAILED","WAITING_FILE","UNRECOGNIZED")) {
            var plan=preview(rename("蓝发",true));
            sql.execSQL("UPDATE sidecar_jobs SET status=?,error='reason' WHERE media_id=?",new Object[]{status,image});
            assertThrows(IllegalStateException.class,()->apply(plan));
            assertThrows(IllegalStateException.class,()->preview(rename("蓝发",true)));
            assertEquals(status,f.state(image));
            assertEquals(1,f.scalar("SELECT COUNT(*) FROM sidecar_jobs WHERE error='reason'"));
            sql.execSQL("UPDATE sidecar_jobs SET status='PENDING'");
        }
        sql.execSQL("INSERT INTO sidecar_receipts VALUES("+image+",1,'hash','primary')");
        assertThrows(IllegalStateException.class,()->preview(rename("蓝发",true)));
        sql.execSQL("DELETE FROM sidecar_receipts");
        sql.execSQL("INSERT INTO file_journal(media_id,operation,status) VALUES("+image+",'MOVE','STAGING')");
        assertThrows(IllegalStateException.class,()->preview(rename("蓝发",true)));
        sql.execSQL("DELETE FROM file_journal");
        sql.execSQL("INSERT INTO metadata_save_runs(id,status,epoch,updated_at) VALUES(1,'PAUSED',0,0)");
        sql.execSQL("INSERT INTO metadata_save_items(run_id,media_id,volume,folder) VALUES(1,"+image+",'primary','Test')");
        assertThrows(IllegalStateException.class,()->preview(rename("蓝发",true)));
        assertEquals(revision,revision(image));
        assertEquals("blue_hair",f.db.getTag(tag).name);
    }

    @Test public void aQueuedFileTaskBeforeThePhysicalJournalIsAlsoProtected() throws Exception {
        long image=attach("move.png");
        var plan=preview(rename("蓝发",true));
        var queue=FileJobs.get(f.context).getWritableDatabase();
        queue.execSQL("INSERT INTO tasks(id,operation,status,epoch,created,updated) VALUES('quality','MOVE','PAUSED',?,1,1)",
                new Object[]{f.db.fileEpoch()});
        try {
            queue.execSQL("INSERT INTO items(id,task_id,position,media_id,status) VALUES('one','quality',0,?,'PENDING')",
                    new Object[]{image});
            assertThrows(IllegalStateException.class,()->apply(plan));
            assertEquals("blue_hair",f.db.getTag(tag).name);
        } finally { queue.delete("tasks","id='quality'",null); }
    }

    @Test public void revokedPermissionCancelledOwnerAndReplacedLibraryCannotCommit() throws Exception {
        attach("owner.png");
        var original=new CancellationSignal();
        var canceled=edit.preview(rename("蓝发",true),original);
        original.cancel();
        assertThrows(OperationCanceledException.class,()->apply(canceled));
        var execution=new CancellationSignal();
        var pending=preview(rename("蓝发",true));
        execution.cancel();
        assertThrows(OperationCanceledException.class,()->edit.commit(pending,execution));
        var permissions=shadowOf((Application)f.context);
        permissions.grantPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        var allowed=preview(rename("蓝发",true));
        permissions.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES);
        assertThrows(IllegalStateException.class,()->apply(allowed));
        var visible=preview(rename("蓝发",true));
        try {
            AppLockManager.enablePin(f.context,"7512");
            AppLockManager.lockNow();
            assertThrows(IllegalStateException.class,()->apply(visible));
        } finally {
            AppLockManager.disable(f.context);
            AppLockManager.resetProcessStateForTest();
        }
        var before=preview(rename("蓝发",true));
        f.db.publishFileEpoch(f.db.fileEpoch()+1);
        assertThrows(IllegalStateException.class,()->apply(before));
        assertEquals("blue_hair",f.db.getTag(tag).name);
    }

    @Test public void triggerFailureRollsBackAliasPromotionAndAllPreviousUpdates() throws Exception {
        long first=attach("first.png"),second=attach("second.png");
        f.db.addTagAlias(tag,"蓝发");
        var plan=preview(rename("蓝发",true));
        int previous=revision(first);
        sql.execSQL("CREATE TRIGGER stop_quality BEFORE UPDATE OF revision ON sidecar_jobs"
                +" WHEN NEW.media_id="+second+" BEGIN SELECT RAISE(ABORT,'blocked'); END");
        assertThrows(IllegalStateException.class,()->apply(plan));
        assertEquals(previous,revision(first));
        assertEquals("blue_hair",f.db.getTag(tag).name);
        assertEquals(List.of("蓝发"),f.db.getTagAliases(tag));
    }

    @Test public void renameHotTagStreamsEveryOwnerAndMarksExactlyOneRevision() {
        int total=50_000;
        long other=f.db.createTag("other");
        sql.beginTransactionNonExclusive();
        try {
            sql.execSQL("UPDATE library_settings SET value='1' WHERE key='sync_import'");
            AssistRecommendationCache.beginBulkTags(sql);
            sql.execSQL("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<"+total+")"
                    +" INSERT INTO media(id,uri,name,volume,relative_path) SELECT x,?||x||'.png',x||'.png','primary','Test/' FROM n",
                    new Object[]{f.directory.toURI().toASCIIString()});
            sql.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,"+tag+" FROM media");
            sql.execSQL("INSERT INTO media_tags(media_id,tag_id) SELECT id,"+other+" FROM media WHERE id%11=0");
            sql.execSQL("INSERT INTO sidecar_jobs(media_id,revision,status) SELECT id,10,'PENDING' FROM media WHERE id%2=0");
            AssistRecommendationCache.endBulkTags(sql);
            sql.execSQL("UPDATE library_settings SET value='0' WHERE key='sync_import'");
            sql.setTransactionSuccessful();
        } finally { sql.endTransaction(); }
        var stats=TagQualityReport.compare(f.context,List.of(tag,other),new CancellationSignal());
        assertEquals(total,stats.get(0).visible());
        assertEquals(total/11,stats.get(1).visible());
        assertEquals(total/11,stats.get(0).overlap());
        assertEquals(total/11,stats.get(1).overlap());
        long t=System.nanoTime();
        var plan=preview(rename("蓝发",false));
        long approved=System.nanoTime();
        assertTrue(plan.message().contains("50000"));
        assertTrue(plan.message().contains("25000"));
        assertEquals(1,apply(plan));
        long end=System.nanoTime();
        assertEquals(total,f.scalar("SELECT count(*) FROM sidecar_jobs WHERE status='PENDING'"
                +" AND revision=CASE WHEN media_id%2=0 THEN 11 ELSE 1 END"));
        assertTrue(f.db.getTagAliases(tag).isEmpty());
        System.out.println("QUALITY rename n="+total+" previewMs="+(approved-t)/1_000_000+" commitMs="+(end-approved)/1_000_000);
    }
}
