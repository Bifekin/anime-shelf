package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import com.animeshelf.app.Integrity.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IntegrityRelationsTest {
    private final LibraryDatabaseTest f = new LibraryDatabaseTest();
    private final Control control = new Control() {
        final CancellationSignal signal = new CancellationSignal();
        public CancellationSignal signal() { return signal; }
        public void check() { signal.throwIfCanceled(); }
    };
    private SQLiteDatabase sql;

    @Before public void setup() throws Exception {
        f.setup();
        sql = f.db.getWritableDatabase();
    }
    @After public void close() { f.close(); }

    private IntegrityScan scan(IntegrityScan previous) {
        return new IntegrityScan(f.context,control,Scope.all(),false,previous,p -> {});
    }

    @Test public void mediaCountRetryDoesNotDiscoverNewBrokenSmartAlbums() throws Exception {
        long id = f.media("count.png").id;
        sql.execSQL("UPDATE media SET tag_count=1 WHERE id=?",new Object[]{id});
        try (var initial = scan(null)) {
            initial.run();
            assertEquals(1,initial.progress(Phase.DONE,"").issues());
            sql.execSQL("UPDATE media SET tag_count=0 WHERE id=?",new Object[]{id});
            sql.execSQL("INSERT INTO albums(name,is_smart,rule_json) VALUES('new',1,'invalid')");
            try (var retry = scan(initial)) {
                retry.run();
                assertEquals(0,retry.progress(Phase.DONE,"").issues());
            }
        }
    }

    @Test public void oldCoverRetryDoesNotDiscoverNewBrokenCoverOrNewRuleOnSameAlbum() {
        sql.execSQL("INSERT INTO albums(id,name,cover_media_id) VALUES(1,'first',423),(2,'second',0)");
        try (var initial = scan(null)) {
            initial.run();
            assertEquals(1,initial.progress(Phase.DONE,"").issues());
            sql.execSQL("UPDATE albums SET cover_media_id=0,is_smart=1,rule_json='invalid' WHERE id=1");
            sql.execSQL("UPDATE albums SET cover_media_id=423 WHERE id=2");
            try (var retry = scan(initial)) {
                retry.run();
                assertEquals(0,retry.progress(Phase.DONE,"").issues());
            }
        }
    }

    private java.util.Set<IntegrityRelations.Target> inspect(java.util.Set<IntegrityRelations.Target> prior) {
        var result=new java.util.LinkedHashSet<IntegrityRelations.Target>();
        new IntegrityLibrary(f.context,control).inspectTargets(Scope.all(),prior,result::add);
        return result;
    }

    @Test public void retryPreservesCompositeTargetsAcrossPagesAndDropsChangedLinks() {
        sql.execSQL("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<513)"
                + " INSERT INTO albums(id,name,cover_media_id) SELECT x,'a'||x,x+1000 FROM n");
        var prior=inspect(null);
        assertEquals(513,prior.size());
        assertEquals(prior,inspect(prior));
        assertTrue(inspect(java.util.Set.of()).isEmpty());
        sql.execSQL("UPDATE albums SET cover_media_id=9000 WHERE id=257");
        sql.execSQL("UPDATE albums SET cover_media_id=0 WHERE id=513");
        sql.execSQL("INSERT INTO albums(id,name,cover_media_id) VALUES(514,'added',1257)");
        var now=inspect(prior);
        assertEquals(511,now.size());
        assertTrue(prior.containsAll(now));
        assertTrue(now.stream().noneMatch(t->t.id()==257 || t.id()==513 || t.id()==514));
        assertEquals(513,inspect(null).size());
    }

    @Test public void retryOfAnInvalidRuleIgnoresNewRulesAndDoesNotReadOtherRelations() {
        sql.execSQL("INSERT INTO albums(id,name,is_smart,rule_json) VALUES(1,'old',1,'invalid')");
        var prior=inspect(null);
        assertEquals(1,prior.size());
        sql.execSQL("INSERT INTO albums(id,name,is_smart,rule_json) VALUES(2,'new',1,'invalid')");
        // If retry accidentally visits the receipt table, even a harmless whole-table query fails.
        sql.execSQL("ALTER TABLE sidecar_receipts RENAME TO unrelated_receipts");
        assertEquals(prior,inspect(prior));
        sql.execSQL("UPDATE albums SET rule_json='{\"favorite\":true}' WHERE id=1");
        assertTrue(inspect(prior).isEmpty());
    }

    @Test public void unresolvedTaskLinksAndReceiptsKeepTheirOwnIdentity() throws Exception {
        long id=f.media("receipt.png").id;
        sql.execSQL("INSERT INTO sidecar_receipts(media_id,revision,expected_hash,target) VALUES(?,5,'x','unused')",
                new Object[]{id});
        sql.execSQL("INSERT INTO metadata_save_runs(id,status,epoch,updated_at) VALUES(7,'PAUSED',0,1)");
        sql.execSQL("INSERT INTO metadata_save_items(run_id,media_id,volume,folder) VALUES(7,900,'primary','a')");
        var prior=inspect(null);
        assertEquals(2,prior.size());
        assertEquals(prior,inspect(prior));
        sql.execSQL("UPDATE sidecar_receipts SET revision=6");
        sql.execSQL("UPDATE metadata_save_items SET media_id=901");
        assertTrue(inspect(prior).isEmpty());
        assertEquals(2,inspect(null).size());
    }

    @Test public void excessiveStructureIssuesStopRatherThanImplyingSuccess() {
        sql.execSQL("WITH RECURSIVE n(x) AS (VALUES(1) UNION ALL SELECT x+1 FROM n WHERE x<8193)"
                + " INSERT INTO albums(id,name,cover_media_id) SELECT x,'a'||x,x+1000 FROM n");
        assertThrows(IntegrityFindings.Limit.class,()->inspect(null));
    }

    private Scope folder() { return new Scope(Kind.FOLDER,"primary|Test",false,null,"Test",true,true); }

    @Test public void orphanDiscoveryRejectsIncompleteOrProtectedFolderOwnership() throws Exception {
        var lib=new IntegrityLibrary(f.context,control);
        f.media("regular.png");
        long second=f.media("other.png").id;
        assertTrue(lib.canInspectFolder(folder()));
        assertFalse(lib.canInspectFolder(Scope.all()));
        assertFalse(lib.canInspectFolder(new Scope(Kind.FOLDER,"primary|",false,null,"root")));
        assertFalse(lib.canInspectFolder(new Scope(Kind.FOLDER,"primary|Test",true,null,"tree")));
        for (String flag : new String[]{"hidden","offline","deleted","excluded"}) {
            sql.execSQL("UPDATE media SET "+flag+"=1 WHERE id=?",new Object[]{second});
            assertFalse(flag,lib.canInspectFolder(folder()));
            sql.execSQL("UPDATE media SET "+flag+"=0 WHERE id=?",new Object[]{second});
        }
        sql.execSQL("INSERT INTO folder_rules(volume,path,mode) VALUES('primary','Test','exclude_direct')");
        assertFalse(lib.canInspectFolder(folder()));
        sql.execSQL("DELETE FROM folder_rules");
        assertTrue(lib.canInspectFolder(folder()));
        assertTrue(new java.io.File(f.directory,".nomedia").createNewFile());
        assertFalse(lib.canInspectFolder(folder()));
    }

    @Test public void orphanDiscoveryIncludesOldHiddenAndTrashLocationsAndBothEndsOfInFlightMoves() throws Exception {
        var lib=new IntegrityLibrary(f.context,control);
        f.media("regular.png");
        long other=f.media("moved.png").id;
        String token=f.directory.toURI().toASCIIString();
        String another=f.directory.getParentFile().toURI().toASCIIString();
        sql.execSQL("UPDATE media SET relative_path='Other/',folder_key='Other',path='' WHERE id=?",new Object[]{other});
        sql.execSQL("INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,hidden_path,"
                + "hidden_sidecar_path,volume_key,hidden_at,state,image_key) VALUES(?,'','',?,'','','','',1,1,'')",
                new Object[]{other,f.directory.getAbsolutePath()});
        assertFalse(lib.canInspectFolder(folder()));
        sql.execSQL("DELETE FROM hidden_records");
        assertTrue(lib.canInspectFolder(folder()));
        sql.execSQL("INSERT INTO file_journal(media_id,operation,status,source,destination)"
                + " VALUES(?,'MOVE','STAGING',?,?)",new Object[]{other,token,another});
        assertFalse(lib.canInspectFolder(folder()));
        sql.execSQL("UPDATE file_journal SET source=?,destination=?",new Object[]{another,token});
        assertFalse(lib.canInspectFolder(folder()));
        sql.execSQL("UPDATE file_journal SET status='COMPLETE'");
        assertTrue(lib.canInspectFolder(folder()));
        sql.execSQL("UPDATE media SET deleted=1 WHERE id=?",new Object[]{other});
        sql.execSQL("UPDATE file_journal SET operation='TRASH',source=?,destination=?",new Object[]{token,another});
        assertFalse(lib.canInspectFolder(folder()));
    }

    @Test @Config(shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void orphanDiscoveryRequiresTheExactPersistedTreeAndRejectsPartialMediaOnlyAccess() throws Exception {
        TrashDeletionTest.PermissionEnvironment.allowed=false;
        var app=org.robolectric.Shadows.shadowOf((android.app.Application)f.context);
        app.denyPermissions(android.Manifest.permission.READ_MEDIA_IMAGES,android.Manifest.permission.READ_MEDIA_VIDEO);
        app.grantPermissions(android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
        var lib=new IntegrityLibrary(f.context,control);
        long id=f.media("photo.png").id;
        sql.execSQL("UPDATE media SET uri='content://media/external_primary/images/media/100',path='' WHERE id=?",
                new Object[]{id});
        assertFalse(lib.canInspectFolder(folder()));
        var tree=android.provider.DocumentsContract.buildTreeDocumentUri(FolderRules.STORAGE_PROVIDER,"primary:Test");
        var parent=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Test");
        var photo=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Test/photo.png");
        sql.execSQL("UPDATE media SET uri=?,document_parent=? WHERE id=?",
                new Object[]{photo.toString(),parent.toString(),id});
        assertFalse(lib.canInspectFolder(folder()));
        var resolver=f.context.getContentResolver();
        int read=android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION;
        resolver.takePersistableUriPermission(tree,read);
        try {
            assertTrue(lib.canInspectFolder(folder()));
            var wrong=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,"primary:Test/Other");
            sql.execSQL("UPDATE media SET document_parent=? WHERE id=?",new Object[]{wrong.toString(),id});
            assertFalse(lib.canInspectFolder(folder()));
            sql.execSQL("UPDATE media SET document_parent=? WHERE id=?",new Object[]{parent.toString(),id});
        } finally {
            resolver.releasePersistableUriPermission(tree,read);
        }
        assertFalse(lib.canInspectFolder(folder()));
    }
}
