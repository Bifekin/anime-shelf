package com.animeshelf.app;

import android.Manifest;
import android.app.Application;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.IntegrityRelations.Target;
import com.animeshelf.app.IntegrityRelations.Type;
import com.animeshelf.app.security.AppLockManager;

import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.*;

import static com.animeshelf.app.IntegrityRelationReview.id;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, shadows=TrashDeletionTest.PermissionEnvironment.class)
public class IntegrityRelationReviewTest {
    private final LibraryDatabaseTest f = new LibraryDatabaseTest();
    private final Control control = new Control() {
        final CancellationSignal signal = new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };
    private SQLiteDatabase sql;
    private IntegrityLibrary lib;
    private final List<Target> targets = new ArrayList<>();

    @Before public void setup() throws Exception {
        f.setup();
        sql = f.db.getWritableDatabase();
        lib = new IntegrityLibrary(f.context, control);
        TrashDeletionTest.PermissionEnvironment.allowed = false;
        shadowOf((Application) f.context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO);
    }

    @After public void close() {
        TrashDeletionTest.PermissionEnvironment.allowed = false;
        f.close();
    }

    private IntegrityRelationReview inspect() {
        lib.inspectTargets(Scope.all(), null, targets::add);
        return new IntegrityRelationReview(f.context, targets, lib.epoch());
    }

    private Scope selectedAlbum(boolean deep) {
        var choice=lib.choices(Kind.ALBUM,"目标",0).get(0);
        return new Scope(Kind.ALBUM,choice.key(),false,null,choice.label(),deep,false,choice.album());
    }

    @Test public void selectedInvalidRulesAreReadOnlyInAllModesAndRetryNeverDiscoversMedia() throws Exception {
        long id=f.media("only.png").id;
        f.db.setFavorite(id,true);
        sql.execSQL("INSERT INTO albums(id,name,is_smart,rule_json) VALUES(100,'目标',1,'bad'),(200,'其他',1,'bad')");
        for (String definition : List.of("bad","{\"tagId\":98765}",
                "{\"conditions\":[{\"field\":\"albumRef\",\"op\":\"eq\",\"value\":\"100\"}]}")) {
            for (int mode=0;mode<3;mode++) {
                sql.execSQL("UPDATE albums SET rule_json=? WHERE id=100",new Object[]{definition});
                var scope=selectedAlbum(mode==2);
                try (var scan=new IntegrityScan(f.context,control,scope,mode>0,null,p->{})) {
                    scan.run();
                    var p=scan.progress(Phase.DONE,"");
                    assertEquals(-1,p.total());
                    assertEquals(0,p.processed());
                    assertEquals(1,p.extras().relations());
                    assertEquals(0,scan.listings);
                    assertTrue(p.message().contains("条件已失效"));
                    var listed=scan.page(lib,control,"RELATION","",0).items().get(0);
                    var detail=scan.detail(listed,lib,control);
                    assertEquals("查看条件",detail.folder());
                    assertEquals(100,scan.destination(detail,lib,control).getLongExtra("id",0));
                    sql.execSQL("UPDATE albums SET rule_json='{\"favorite\":true}' WHERE id=100");
                    assertNull(scan.destination(detail,lib,control));
                    try (var retry=new IntegrityScan(f.context,control,scope,mode>0,scan,p2->{})) {
                        retry.run();
                        var p2=retry.progress(Phase.DONE,"");
                        assertEquals(0,p2.issues());
                        assertEquals(-1,p2.total());
                        assertEquals(0,retry.listings);
                        assertTrue(p2.message().contains("未检查媒体"));
                        assertTrue(p2.message().contains("重新选择"));
                    }
                }
            }
        }
    }

    @Test public void albumIdentityIsBoundAtSelectionAndEmptyIsNotInvalid() {
        sql.execSQL("INSERT INTO albums(id,name,is_smart,rule_json,created_at) VALUES(99,'目标',1,'{\"favorite\":true}',33)");
        var scope=selectedAlbum(false);
        try (var scan=new IntegrityScan(f.context,control,scope,false,null,p->{})) {
            scan.run();
            var p=scan.progress(Phase.DONE,"");
            assertEquals(0,p.issues());
            assertEquals(0,p.total());
            assertTrue(p.message().isEmpty());
        }
        sql.execSQL("UPDATE albums SET rule_json='invalid' WHERE id=99");
        assertThrows(IntegrityLibrary.AlbumChanged.class,()->lib.freeze(scope));
        var beforeRemoval=selectedAlbum(false);
        sql.execSQL("DELETE FROM albums WHERE id=99");
        assertThrows(IntegrityLibrary.AlbumChanged.class,()->lib.freeze(beforeRemoval));
        sql.execSQL("INSERT INTO albums(id,name,is_smart,rule_json,created_at) VALUES(99,'新对象',1,'invalid',34)");
        assertThrows(IntegrityLibrary.AlbumChanged.class,()->lib.freeze(beforeRemoval));
    }

    @Test public void reportPaginatesStructuralObjectsSeparatelyAndRetryIgnoresNewIssues() {
        sql.execSQL("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<101)"
                + " INSERT INTO albums(id,name,cover_media_id) SELECT x,'原相册'||x,x+1000 FROM n");
        try (var scan = new IntegrityScan(f.context, control, Scope.all(), false, null, ignored -> {})) {
            scan.run();
            Progress progress = scan.progress(Phase.DONE, "");
            assertEquals(0, progress.total());
            assertEquals(101, progress.extras().relations());
            Page first = scan.page(lib, control, "RELATION", "", 0);
            Page second = scan.page(lib, control, "RELATION", "", 1);
            assertEquals(100, first.items().size());
            assertTrue(first.more());
            assertEquals(1, second.items().size());
            assertFalse(second.more());
            assertTrue(scan.page(lib, control, "RELATION", "相册", 0).items().isEmpty());
            var last = second.items().get(0);
            var detail = scan.detail(last, lib, control);
            var intent = scan.destination(detail, lib, control);
            long owner = intent.getLongExtra("id",0);
            assertTrue(last.title().contains("「原相册"+owner+"」"));
            sql.execSQL("UPDATE albums SET cover_media_id=0 WHERE id="+owner);
            sql.execSQL("INSERT INTO albums(name,cover_media_id) VALUES('新增',9000)");
            sql.execSQL("UPDATE albums SET name='复用',created_at=created_at+1 WHERE id="
                    +"(SELECT min(id) FROM albums WHERE id<>"+owner+")");
            assertNull(scan.destination(detail, lib, control));
            try (var retry = new IntegrityScan(f.context, control, Scope.all(), false, scan, ignored -> {})) {
                retry.run();
                assertEquals(99, retry.progress(Phase.DONE, "").extras().relations());
                Page remaining = retry.page(lib, control, "RELATION", "", 0);
                assertFalse(remaining.more());
                for (Issue issue : remaining.items()) {
                    assertFalse(issue.title().contains("新增"));
                    assertFalse(issue.title().contains("复用"));
                }
            }
        }
    }

    @Test public void sameNameAndSameReasonUseFrozenOwnerNotNameOrFirstMatch() {
        sql.execSQL("INSERT INTO albums(id,name,is_smart,rule_json,cover_media_id) VALUES"
                + "(1,'蓝发',1,'bad-1',0),(2,'蓝发',1,'bad-2',0),(3,'精选',0,NULL,888)");
        var review = inspect();
        assertEquals(3, targets.size());
        var page = review.page(new long[]{id(0), id(1), id(2)}, lib, control);
        assertEquals(3, page.size());
        Set<String> titles = new HashSet<>();
        for (var item : page.values()) {
            Target t = targets.get((int)(item.id()-id(0)));
            assertTrue(titles.add(item.title()));
            assertTrue(item.title().contains(t.type() == Type.SMART ? "蓝发" : "精选"));
            assertFalse(item.toString().contains("bad-"));
            assertNull(item.decision());
            assertNull(review.destination(item,lib,control));
            Issue detail = review.detail(item.id(), lib, control);
            assertEquals(t.type()==Type.SMART ? "查看条件" : "查看相册", detail.folder());
            var intent = review.destination(detail, lib, control);
            assertNotNull(intent);
            assertEquals(t.id(),intent.getLongExtra("id",0));
            assertTrue(intent.getBooleanExtra(IntegrityReviewUi.FROM_REVIEW,false));
            assertEquals((t.type()==Type.SMART ? SmartAlbumActivity.class : GalleryActivity.class).getName(),
                    intent.getComponent().getClassName());
            assertFalse(intent.hasExtra("rule"));
            assertFalse(intent.hasExtra("editTree"));
        }
        assertEquals(3,f.scalar("SELECT COUNT(*) FROM albums"));
    }

    @Test public void changedOrDeletedTargetsNeverRedirectToSameReasonOrReusedId() {
        sql.execSQL("INSERT INTO albums(id,name,created_at,cover_media_id) VALUES"
                + "(1,'原相册',10,777),(2,'同一封面',10,777)");
        var review = inspect();
        long row = id(0);
        var compared = review.detail(row,lib,control);
        assertNotNull(review.destination(compared, lib, control));
        long owner = targets.get(0).id();
        sql.execSQL("UPDATE albums SET cover_media_id=778 WHERE id="+owner);
        assertNull(review.destination(compared,lib,control));
        sql.execSQL("DELETE FROM albums WHERE id="+owner);
        assertNull(review.detail(row,lib,control));
        sql.execSQL("INSERT INTO albums(id,name,created_at,cover_media_id) VALUES(?,?,11,777)",
                new Object[]{owner, owner==1 ? "原相册" : "同一封面"});
        assertNull(review.destination(compared,lib,control));
        assertFalse(review.page(new long[]{row},lib,control).get(row).title().contains("「"));
    }

    @Test public void replacedInvalidRuleCannotInheritOldNavigation() {
        sql.execSQL("INSERT INTO albums(id,name,is_smart,rule_json) VALUES(8,'试验',1,'bad-a')");
        var review = inspect();
        Issue item = review.detail(id(0),lib,control);
        assertNotNull(review.destination(item,lib,control));
        sql.execSQL("UPDATE albums SET rule_json='bad-b' WHERE id=8");
        assertNull(review.destination(item,lib,control));
        sql.execSQL("UPDATE albums SET rule_json='{\"favorite\":true}' WHERE id=8");
        assertNull(review.detail(id(0),lib,control));
    }

    @Test public void revokedGrantLockAndNewEpochEachInvalidateNavigationAndLabels() {
        sql.execSQL("INSERT INTO albums(name,cover_media_id) VALUES('不可泄漏',999)");
        var review = inspect();
        long row = id(0);
        var compared = review.detail(row,lib,control);
        assertNotNull(review.destination(compared,lib,control));
        var app = shadowOf((Application)f.context);
        app.denyPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO);
        app.grantPermissions(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        assertFalse(review.page(new long[]{row},lib,control).get(row).title().contains("不可泄漏"));
        assertTrue(review.detail(row,lib,control).folder().isEmpty());
        assertNull(review.destination(compared,lib,control));
        app.grantPermissions(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO);
        try {
            AppLockManager.enablePin(f.context,"3285");
            AppLockManager.lockNow();
            assertTrue(review.page(new long[]{row},lib,control).isEmpty());
            assertNull(review.detail(row,lib,control));
            assertNull(review.destination(compared,lib,control));
        } finally {
            AppLockManager.disable(f.context);
            AppLockManager.resetProcessStateForTest();
        }
        assertNotNull(review.destination(compared,lib,control));
        f.db.publishFileEpoch(lib.epoch()+1);
        assertTrue(review.page(new long[]{row},lib,control).isEmpty());
        assertNull(review.destination(compared,lib,control));
    }

    @Test public void missingStackCoverOnlyNavigatesWithAccessibleMembersAndNeverRepairs() throws Exception {
        long cover = f.media("other.png").id;
        long first = f.media("one.png").id;
        long last = f.media("two.png").id;
        sql.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at) VALUES(88,?,1,1)",
                new Object[]{cover});
        sql.execSQL("INSERT INTO media_stack_items(media_id,stack_id) VALUES(?,88),(?,88)",
                new Object[]{first,last});
        var review = inspect();
        assertEquals(1,targets.size());
        assertEquals(Type.STACK_COVER, targets.get(0).type());
        var compared = review.detail(id(0),lib,control);
        assertEquals("查看堆叠", compared.folder());
        var intent = review.destination(compared,lib,control);
        assertEquals("stack",intent.getStringExtra("mode"));
        assertEquals(88,intent.getLongExtra("id",0));
        sql.execSQL("UPDATE media SET hidden=1 WHERE id="+last);
        var restricted = review.detail(id(0),lib,control);
        assertTrue(restricted.folder().isEmpty());
        assertFalse(restricted.toString().contains("two.png"));
        assertNull(review.destination(compared,lib,control));
        assertEquals(cover,f.scalar("SELECT cover_media_id FROM media_stacks WHERE id=88"));
        assertEquals(2,f.scalar("SELECT count(*) FROM media_stack_items WHERE stack_id=88"));
    }

    @Test public void taskReferenceIsNotAnAlbumEvenWithCoincidentPrimaryKey() {
        sql.execSQL("INSERT INTO albums(id,name,cover_media_id) VALUES(7,'无关对象',2001)");
        sql.execSQL("INSERT INTO metadata_save_runs(id,status,epoch,updated_at) VALUES(7,'PAUSED',0,1)");
        sql.execSQL("INSERT INTO metadata_save_items(run_id,media_id,volume,folder) VALUES(7,900,'primary','private')");
        var review = inspect();
        assertEquals(2,targets.size());
        var rows = review.page(new long[]{id(0),id(1)},lib,control);
        long taskId = id(targets.get(0).type()==Type.TASK ? 0 : 1);
        assertFalse(rows.get(taskId).title().contains("无关对象"));
        var task = review.detail(taskId,lib,control);
        assertFalse(task.toString().contains("private"));
        assertTrue(task.folder().isEmpty());
        assertNull(review.destination(task,lib,control));
    }

    @Test public void pageLookupsAreBoundedAndCancellationDoesNotReturnPartialNames() {
        sql.execSQL("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<513)"
                + " INSERT INTO albums(id,name,cover_media_id) SELECT x,'相册'||x,x+1000 FROM n");
        var review = inspect();
        long[] keys = new long[targets.size()];
        for (int i=0; i<keys.length; i++) keys[i] = id(i);
        var rows = review.page(keys,lib,control);
        assertEquals(513, rows.size());
        for (int i : new int[]{0,255,256,512})
            assertTrue(rows.get(id(i)).title().contains("「相册"+targets.get(i).id()+"」"));
        assertTrue(IntegrityRelationReview.isRelation(id(8191)));
        assertFalse(IntegrityRelationReview.isRelation(Long.MIN_VALUE));
        assertFalse(IntegrityRelationReview.isRelation(Long.MIN_VALUE+8193));
        assertFalse(IntegrityRelationReview.isRelation(-1));
        assertNull(review.detail(id(513),lib,control));
        assertThrows(IntegrityFindings.Limit.class,()->id(8192));
        control.signal().cancel();
        assertThrows(OperationCanceledException.class,()->review.page(keys,lib,control));
    }
}
