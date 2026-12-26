package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import com.animeshelf.app.TagQualityScan.Finding;
import com.animeshelf.app.TagQualityScan.Scope;
import com.animeshelf.app.TagQualityScan.Type;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.util.*;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class TagQualityScanTest {
    private final LibraryDatabaseTest f=new LibraryDatabaseTest();
    private final Scope all=new Scope(TagGroups.ALL,List.of());
    private final CancellationSignal stop=new CancellationSignal();
    private SQLiteDatabase sql;
    private TagGroups groups;

    @Before public void open() throws Exception {
        f.setup();
        sql=f.db.getWritableDatabase();
        groups=new TagGroups(f.db);
    }

    @After public void close() { f.close(); }

    private TagQualityScan run(Scope scope) {
        int before=f.scalar("SELECT total_changes()");
        var scan=new TagQualityScan(f.context);
        scan.run(scope,stop,ignored->{});
        assertTrue(scan.current());
        assertEquals(before,f.scalar("SELECT total_changes()"));
        return scan;
    }

    private List<Finding> rows(TagQualityScan scan,Type type) {
        return scan.findings().stream().filter(i->i.type()==type).toList();
    }

    @Test public void emptyCatalogUsesNoModelAndDoesNotCreateData() {
        assertEquals(0,TagQualityScan.count(f.context,all,stop));
        var scan=run(all);
        assertEquals(0,scan.total());
        assertTrue(scan.findings().isEmpty());
        assertEquals(0,scan.limited());
    }

    @Test public void authenticMembersAndPicksDoNotAuthorizeOtherOwners() {
        long one=f.db.createTag("Blue Hair"),two=f.db.createTag("blue_hair");
        long three=f.db.createTag("original");
        long a=groups.create("A"),b=groups.create("B");
        groups.addTagsToGroup(a,List.of(one));
        groups.addTagsToGroup(b,List.of(one,two));
        f.db.addTagAlias(three,"Ｂｌｕｅ＿Ｈａｉｒ");
        sql.execSQL("UPDATE tag_groups SET recent_count=20,frequent_count=20 WHERE id=?",new Object[]{a});
        sql.execSQL("INSERT INTO tag_usage(tag_id,last_used,use_count) VALUES(?,123,123)",new Object[]{two});
        for (Scope scope:List.of(new Scope(a,List.of()),new Scope(TagGroups.ALL,List.of(one,one)))) {
            assertEquals(1,TagQualityScan.count(f.context,scope,stop));
            var scan=run(scope);
            assertEquals(1,scan.checked());
            assertEquals(List.of("A","B"),scan.label(one).groups());
            assertNull(scan.label(two));
            assertNull(scan.label(three));
            for (Type type:List.of(Type.NEAR,Type.ALIAS)) {
                var match=rows(scan,type).get(0);
                assertEquals(List.of(one),match.ids());
                assertTrue(match.reason().contains("范围外"));
                assertFalse(match.toString().contains("original"));
            }
        }
        var ungrouped=run(new Scope(TagGroups.UNGROUPED,List.of()));
        assertEquals(1,ungrouped.total());
        assertTrue(ungrouped.inScope(three));
        assertFalse(ungrouped.inScope(two));
        assertEquals(List.of("Ｂｌｕｅ＿Ｈａｉｒ"),ungrouped.label(three).aliases());
    }

    @Test public void aliasDoesNotDuplicateStrongerFormalMatchInAnyScope() {
        long one=f.db.createTag("Blue Hair"),two=f.db.createTag("blue hair");
        long group=groups.create("发色");
        groups.add(group,one);
        var old=run(all);
        assertEquals(1,rows(old,Type.NEAR).size());
        f.db.addTagAlias(one,"blue_hair");
        var fresh=old.refresh(List.of(one),stop);
        assertEquals(rows(run(all),Type.NEAR),rows(fresh,Type.NEAR));
        assertEquals(1,rows(fresh,Type.NEAR).size());
        assertEquals(List.of(one,two),rows(fresh,Type.NEAR).get(0).ids());
        assertEquals(1,rows(fresh,Type.ALIAS).size());
        var report=new TagQualityReport(fresh,null,stop);
        assertEquals(2,report.candidates());
        report.skip(rows(fresh,Type.NEAR).get(0));
        assertTrue(report.remaining(Type.NEAR,stop).isEmpty());
        assertEquals(1,report.remaining(Type.ALIAS,stop).size());
        report.restore();
        assertEquals(1,report.remaining(Type.NEAR,stop).size());
        for (Scope scope:List.of(new Scope(group,List.of()),new Scope(TagGroups.ALL,List.of(one)))) {
            var partial=run(scope);
            for (Type type:List.of(Type.NEAR,Type.ALIAS)) {
                var matches=rows(partial,type);
                assertEquals(1,matches.size());
                assertEquals(List.of(one),matches.get(0).ids());
                assertTrue(matches.get(0).reason().contains("范围外"));
                assertNull(partial.label(two));
            }
            assertTrue(rows(partial,Type.NEAR).get(0).reason().contains("大小写"));
        }
        assertTrue(f.db.deleteTagAlias(one,"blue_hair"));
        var updated=fresh.refresh(List.of(one),stop);
        assertEquals(rows(old,Type.NEAR),rows(updated,Type.NEAR));
        assertTrue(rows(updated,Type.ALIAS).isEmpty());
    }

    @Test public void extraFormalOwnerAndDifferentAliasesAreNotSuppressedAfterFiltering() {
        long one=f.db.createTag("Blue Hair"),two=f.db.createTag("blue hair"),three=f.db.createTag("blue_hair");
        f.db.addTagAlias(one,"sky");
        f.db.addTagAlias(two,"SKY");
        f.db.addTagAlias(one,"cloud");
        f.db.addTagAlias(two,"Cloud");
        var full=run(all);
        assertEquals(List.of(List.of(one,two),List.of(one,two,three)),
                rows(full,Type.NEAR).stream().map(Finding::ids).toList());
        for (var scan:List.of(full,run(new Scope(TagGroups.ALL,List.of(one))))) {
            assertEquals(2,rows(scan,Type.NEAR).size());
            assertEquals(2,rows(scan,Type.ALIAS).size());
            assertEquals(2,rows(scan,Type.ALIAS).stream().map(Finding::reason).distinct().count());
            var report=new TagQualityReport(scan,null,stop);
            report.skip(rows(scan,Type.ALIAS).get(0));
            assertEquals(1,report.remaining(Type.ALIAS,stop).size());
        }
    }

    @Test public void aliasesNeverCreateTransitiveGroupsOrCompareAnIdAgainstItself() {
        long a=f.db.createTag("BLUE_HAIR"),b=f.db.createTag("artist:bbb"),c=f.db.createTag("sky");
        f.db.addTagAlias(a,"Blue Hair");
        f.db.addTagAlias(b,"blue_hair");
        f.db.addTagAlias(b,"SKY");
        var scan=run(all);
        assertTrue(rows(scan,Type.NEAR).isEmpty());
        Set<List<Long>> pairs=new HashSet<>();
        for (var hit:rows(scan,Type.ALIAS)) {
            assertEquals(2,hit.ids().size());
            pairs.add(hit.ids());
        }
        assertEquals(Set.of(List.of(a,b),List.of(b,c)),pairs);
    }

    @Test public void literalConflictAndSelfAliasHaveSeparateReasonsAndStableKeys() {
        long a=f.db.createTag("画师"),b=f.db.createTag("角色");
        sql.execSQL("INSERT INTO tag_aliases(alias,tag_id) VALUES('画师',?),('角色',?)",new Object[]{b,b});
        var scan=run(all);
        var conflicts=rows(scan,Type.ALIAS);
        assertEquals(2,conflicts.size());
        assertTrue(conflicts.stream().anyMatch(r->r.ids().equals(List.of(a,b)) && r.reason().contains("冲突")));
        assertTrue(conflicts.stream().anyMatch(r->r.ids().equals(List.of(b)) && r.reason().contains("自己")));
        assertEquals(conflicts,rows(run(all),Type.ALIAS));
    }

    @Test public void hiddenOfflineAndUnapprovedImagesDoNotLeakNamesOrAppearUnused() throws Exception {
        long first=f.db.createTag("secret_name"),second=f.db.createTag("other_private");
        long third=f.db.createTag("denied"),safe=f.db.createTag("visible");
        var hidden=f.media("hidden.png");
        var offline=f.media("offline.png");
        var denied=f.media("denied.png");
        var normal=f.media("visible.png");
        f.db.addTagToMedia(hidden.id,first,"MANUAL",1);
        f.db.addTagToMedia(hidden.id,safe,"MANUAL",1);
        f.db.addTagToMedia(normal.id,safe,"MANUAL",1);
        f.db.addTagToMedia(offline.id,second,"MANUAL",1);
        f.db.addTagToMedia(denied.id,third,"MANUAL",1);
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{hidden.id});
        sql.execSQL("UPDATE media SET offline=1 WHERE id=?",new Object[]{offline.id});
        sql.execSQL("UPDATE media SET uri='content://unsupported/file/123' WHERE id=?",new Object[]{denied.id});
        var scan=run(all);
        assertEquals(1,scan.limited());
        assertEquals(1,scan.checked());
        assertNull(scan.label(first));
        assertNull(scan.label(second));
        assertNull(scan.label(third));
        assertNotNull(scan.label(safe));
        for (var hit:scan.findings()) {
            assertEquals(List.of(safe),hit.ids());
            assertFalse(scan.description(hit).contains("暂无图片"));
        }
        sql.execSQL("UPDATE media SET hidden=1 WHERE id=?",new Object[]{normal.id});
        assertFalse(scan.current());
    }

    @Test public void refreshRemovesOnlyFixedProblemsAndRejectsAnotherConcurrentEdit() {
        long one=f.db.createTag("Blue  Hair"),two=f.db.createTag("blue_hair"),three=f.db.createTag("保留");
        long group=groups.create("角色");
        var scan=run(all);
        assertEquals(1,rows(scan,Type.FORMAT).size());
        assertEquals(1,rows(scan,Type.NEAR).size());
        assertTrue(f.db.renameTag(one,"Blue Hair",false));
        assertFalse(scan.current());
        var next=scan.refresh(List.of(one),stop);
        assertTrue(next.current());
        assertTrue(rows(next,Type.FORMAT).isEmpty());
        assertEquals(List.of(one,two),rows(next,Type.NEAR).get(0).ids());
        assertEquals("Blue  Hair",scan.label(one).name());
        assertEquals("Blue Hair",next.label(one).name());
        f.db.addTagAlias(three,"blue hair");
        var aliases=next.refresh(List.of(three),stop);
        assertFalse(rows(aliases,Type.ALIAS).isEmpty());
        assertTrue(f.db.deleteTagAlias(three,"blue hair"));
        var restored=aliases.refresh(List.of(three),stop);
        assertTrue(rows(restored,Type.ALIAS).isEmpty());
        var ungrouped=run(new Scope(TagGroups.UNGROUPED,List.of()));
        groups.addTagsToGroup(group,List.of(three));
        assertNull(ungrouped.refresh(List.of(three),stop).label(three));
        f.db.renameTag(one,"新名称",false);
        f.db.renameTag(two,"其他编辑",false);
        assertThrows(IllegalStateException.class,()->restored.refresh(List.of(one),stop));
    }

    @Test public void orphanReferencesAreAnonymousReadOnlyAndOnlyCheckedGlobally() {
        long id=f.db.createTag("valid");
        sql.setForeignKeyConstraintsEnabled(false);
        try {
            sql.execSQL("INSERT INTO tag_aliases VALUES('secret orphan',1234)");
            sql.execSQL("INSERT INTO tag_group_items VALUES(1234,1234)");
            sql.execSQL("INSERT INTO assist_mapping VALUES('secret model',1234)");
            sql.execSQL("INSERT INTO assist_personal(tag_id,enabled) VALUES(1234,1)");
        } finally { sql.setForeignKeyConstraintsEnabled(true); }
        var scan=run(all);
        var broken=rows(scan,Type.REFERENCE);
        assertEquals(4,broken.size());
        for (var hit:broken) {
            assertTrue(hit.ids().isEmpty());
            assertFalse(hit.toString().contains("secret"));
        }
        assertTrue(rows(run(new Scope(TagGroups.ALL,List.of(id))),Type.REFERENCE).isEmpty());
    }

    @Test @Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void selectedBitAlongsideFullAccessDoesNotRequirePerIdRefresh() {
        var app=Shadows.shadowOf((Application)f.context);
        app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        var scan=new TagQualityScan(f.context);
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        assertFalse(scan.partialGrant());
        app.denyPermissions(Manifest.permission.READ_MEDIA_VIDEO);
        assertTrue(scan.partialGrant());
        try {
            TrashDeletionTest.PermissionEnvironment.allowed=true;
            assertFalse(scan.partialGrant());
        } finally { TrashDeletionTest.PermissionEnvironment.allowed=false; }
        app.denyPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        assertFalse(scan.partialGrant());
    }

    @Test @Config(sdk=34,shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void selectedSubsetIsRecheckedOnRefreshAndValidationHonorsCallerCancellation() throws Exception {
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        var app=Shadows.shadowOf((Application)f.context);
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        var provider=new ContentProvider() {
            String selected="10";
            CancellationSignal cancel;
            @Override public boolean onCreate(){ return true; }
            @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort) {
                var result=new MatrixCursor(new String[]{"_id"});
                result.addRow(new Object[]{selected});
                if (cancel!=null) cancel.cancel();
                return result;
            }
            @Override public String getType(Uri uri){return null;}
            @Override public Uri insert(Uri uri,ContentValues values){throw new AssertionError();}
            @Override public int delete(Uri uri,String where,String[] args){throw new AssertionError();}
            @Override public int update(Uri uri,ContentValues values,String where,String[] args){throw new AssertionError();}
        };
        ShadowContentResolver.registerProviderInternal("media",provider);
        long id=f.db.createTag("sky");
        long image=f.media("sky.png").id;
        sql.execSQL("UPDATE media SET uri='content://media/external_primary/images/media/10' WHERE id=?",new Object[]{image});
        f.db.addTagToMedia(image,id,"MANUAL",1);
        var scan=run(all);
        assertTrue(scan.inScope(id));
        var cancel=new CancellationSignal();
        provider.cancel=cancel;
        assertThrows(OperationCanceledException.class,()->scan.current(cancel));
        provider.cancel=null;
        assertTrue(scan.current(stop));
        provider.selected="11";
        assertFalse(scan.current(stop));
        assertThrows(IllegalStateException.class,()->scan.refresh(List.of(id),stop));
    }

    @Test public void cancelAtCheckpointAndStalePublicationNeverExposePartialFindings() {
        f.db.createTag("Blue Hair");
        f.db.createTag("blue_hair");
        var scan=new TagQualityScan(f.context);
        assertThrows(OperationCanceledException.class,()->scan.run(all,stop,text->{},stop::cancel));
        assertTrue(scan.findings().isEmpty());
        assertFalse(scan.current());
        var changed=new TagQualityScan(f.context);
        assertThrows(IllegalStateException.class,()->changed.run(all,new CancellationSignal(),message->{
            if (message.contains("检查标签引用")) f.db.createTag("late edit");
        }));
        assertTrue(changed.findings().isEmpty());
        assertFalse(changed.current());
    }

    @Test public void membershipPagesWithoutReverseIndexCountOnlyRealAssignments() {
        sql.execSQL("DROP INDEX IF EXISTS idx_tag_group_tag");
        long left=groups.create("left"),right=groups.create("right");
        sql.beginTransaction();
        try (var tag=sql.compileStatement("INSERT INTO tags(name) VALUES(?)");
             var add=sql.compileStatement("INSERT INTO tag_group_items(group_id,tag_id) VALUES(?,?)")) {
            for (int i=0;i<600;i++) {
                tag.bindString(1,"name"+i);
                add.bindLong(2,tag.executeInsert());
                add.bindLong(1,left);
                add.executeInsert();
                if (i>=400) {
                    add.bindLong(1,right);
                    add.executeInsert();
                }
            }
            sql.setTransactionSuccessful();
        } finally {sql.endTransaction();}
        sql.execSQL("INSERT INTO tag_group_items(group_id,tag_id) VALUES(?,NULL)",new Object[]{left});
        long extra=f.db.createTag("free");
        var ungrouped=new Scope(TagGroups.UNGROUPED,List.of());
        assertEquals(1,TagQualityScan.count(f.context,ungrouped,stop));
        assertTrue(run(ungrouped).inScope(extra));
        var scan=run(new Scope(right,List.of()));
        assertEquals(200,scan.total());
        assertTrue(scan.findings().stream().flatMap(hit->hit.ids().stream())
                .allMatch(id->scan.label(id).groups().equals(List.of("left","right"))));
    }
}
