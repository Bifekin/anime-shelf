package com.animeshelf.app;

import android.net.Uri;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="zh-rCN-w411dp-h860dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
public class MetadataIntegrityTest {
    private final LibraryDatabaseTest f = new LibraryDatabaseTest();
    private StorageAccess a;

    @Before public void open() throws Exception {
        f.setup();
        a = new StorageAccess(f.context);
    }

    @After public void close(){
        try(var cursor=f.db.getReadableDatabase().rawQuery("PRAGMA foreign_key_check",null)){
            assertFalse(cursor.moveToFirst());
        } finally { f.close(); }
    }

    private byte[] record(String tag) throws Exception {
        return XmpCodec.write(null,List.of(tag),3,true);
    }

    @Test public void partialFieldsExplicitEmptyAndIntentionalClearAreDifferent() throws Exception {
        String header="<x:xmpmeta xmlns:x='adobe:ns:meta/'><rdf:RDF xmlns:rdf='"+XmpCodec.RDF+"'>"
                +"<rdf:Description xmlns:xmp='"+XmpCodec.XMP+"' xmlns:dc='"+XmpCodec.DC+"' ";
        String end="</rdf:Description></rdf:RDF></x:xmpmeta>";
        for(String mode:List.of("manual","accept","scan","batch","empty","other","bad","missing","cleared","preserved")){
            var item=f.media(mode+".png");
            f.db.addTagToMedia(item.id,"人工标签","MANUAL",1);
            f.db.setRating(item.id,5);f.db.setFavorite(item.id,true);
            var sm=new SidecarManager(f.context,f.db);
            if(List.of("scan","accept","batch").contains(mode))assertTrue(sm.exportById(item.id));
            if(mode.equals("accept"))f.db.setRating(item.id,4);
            String data=header+"xmp:Rating='2'>"+end;
            if(mode.equals("empty"))data=header+"><dc:subject><rdf:Bag/></dc:subject>"+end;
            if(mode.equals("other")||mode.equals("preserved"))data=header+"xmp:CreatorTool='third-party'>"+end;
            if(mode.equals("bad"))data="<broken>";
            byte[] raw=data.getBytes(StandardCharsets.UTF_8);
            if(mode.equals("cleared")||mode.equals("preserved")){
                raw=XmpCodec.write(mode.equals("cleared")?null:raw,List.of(),2,true);
                assertTrue(XmpCodec.read(raw).updatesTags());
                assertFalse(XmpCodec.read(raw).tagsPresent);
                assertFalse(new String(XmpCodec.write(raw,List.of("重新添加"),2,true),StandardCharsets.UTF_8).contains("tagsCleared="));
            }
            var target=new File(f.directory,mode+".xmp").toPath();
            if(!mode.equals("missing")) Files.write(target,raw);
            var reader=new SidecarManager(f.context,f.db,mode.equals("batch"));
            if(mode.equals("accept")){
                assertEquals(SidecarManager.ScanImport.CONFLICT,reader.importForScan(item));
                reader.acceptExternal(item.id,StorageAccess.hash(raw));
            }else if(mode.equals("scan")){
                assertEquals(SidecarManager.ScanImport.IMPORTED,reader.importForScan(item,true));
            }else if(mode.equals("batch")){
                var pool=Executors.newSingleThreadExecutor();
                var counts=new EnumMap<SidecarManager.ScanImport,Integer>(SidecarManager.ScanImport.class);
                try{reader.importScanBatch(List.of(item),true,pool,()->false,new HashMap<>(),counts);}
                finally{pool.shutdownNow();}
                assertEquals(Integer.valueOf(1),counts.get(SidecarManager.ScanImport.IMPORTED));
            }else if(mode.equals("bad")){
                assertThrows(Exception.class,()->reader.acceptCurrentExternal(item.id));
            }else reader.acceptCurrentExternal(item.id);
            boolean clear=List.of("cleared","preserved","missing","empty").contains(mode);
            assertEquals(mode,clear?0:1,f.db.getTagsForMedia(item.id).size());
            if(!clear)assertEquals(mode,1,f.scalar("SELECT COUNT(*) FROM media_tags WHERE source='MANUAL' AND media_id="+item.id));
            int rating=mode.equals("missing")?0:List.of("bad","other","empty").contains(mode)?5:2;
            assertEquals(mode,rating,f.db.getMedia(item.id).rating);
            assertEquals(mode,!mode.equals("missing"),f.db.getMedia(item.id).favorite);
            if(!mode.equals("missing"))assertArrayEquals(raw,Files.readAllBytes(target));
        }
    }

    @Test public void changedEitherSideAfterMergeDoesNotRemoveLegacy() throws Exception {
        for (boolean changePrimary : List.of(false, true)) {
            String base="pair-"+changePrimary;
            var row=f.media(base+".png");
            var primary=new File(f.directory,base+".xmp").toPath();
            var legacy=new File(f.directory,base+".png.xmp").toPath();
            byte[] first=record("first"), second=record("second"), last=record("third");
            Files.write(primary,first);
            Files.write(legacy,second);
            var obs=new SidecarManager(f.context,f.db);
            obs.afterWrite=()->{
                try { Files.write(changePrimary?primary:legacy,last); }
                catch(IOException e){throw new AssertionError(e);}
            };
            String compared=SidecarManager.dualComparisonHash(StorageAccess.hash(first),StorageAccess.hash(second));
            assertThrows(SidecarManager.Conflict.class,()->obs.mergeConflict(row.id,compared,true));
            assertArrayEquals(changePrimary?second:last,Files.readAllBytes(legacy));
            if(changePrimary)assertArrayEquals(last,Files.readAllBytes(primary));
        }
    }

    @Test public void corruptBackupCannotReplaceEvenAnIdentifiedPartialWrite() throws Exception {
        var file=new File(f.directory,"broken.xmp");
        byte[] old=record("old"),planned=record("next"),partial=Arrays.copyOf(planned,42);
        Files.write(file.toPath(),old);
        var meta=new File(a.journalDir(),"write.json");
        SidecarWriteJournal.prepare(meta,new StorageAccess.Ref(null,file),old,planned);
        Files.write(file.toPath(),partial);
        Files.write(new File(a.journalDir(),"write.bak").toPath(),record("incorrect"));
        assertEquals(1,a.recover());
        assertArrayEquals(partial,Files.readAllBytes(file.toPath()));
        assertTrue(meta.isFile());
    }

    @Test public void recoveryRequiresProofAndNeverOverwritesUnknownBytes() throws Exception {
        byte[] prior=record("prior"), planned=record("next"), external=record("third");
        for(boolean replace:new boolean[]{false,true}){
            for(String state:List.of("done","untouched","truncated","completeOther","unknown","corruptEvidence","large")){
                var target=new File(f.directory,"pair-"+state+"-"+replace+".xmp");
                byte[] old=replace?prior:null;
                byte[] next=state.equals("large")?record("a".repeat(75000)):planned;
                Files.write(target.toPath(),replace?old:new byte[0]);
                File meta=new File(a.journalDir(),"probe.json");
                SidecarWriteJournal.prepare(meta,new StorageAccess.Ref(null,target),old,next);
                byte[] actual=switch(state){
                    case "done"->next;
                    case "untouched"->replace?old:new byte[0];
                    case "completeOther"->external;
                    case "unknown"->"not one of the planned writes".getBytes(StandardCharsets.UTF_8);
                    default->Arrays.copyOf(next,43);
                };
                Files.write(target.toPath(),actual);
                if(state.equals("corruptEvidence"))Files.write(meta.toPath(),new byte[]{1});
                boolean preserve=List.of("completeOther","unknown","corruptEvidence").contains(state);
                assertEquals(state,preserve?1:0,a.recover());
                if(preserve){
                    assertArrayEquals(actual,Files.readAllBytes(target.toPath()));
                    assertTrue(meta.exists());
                    assertEquals(1,a.recover());
                    if(replace)assertArrayEquals(old,Files.readAllBytes(new File(a.journalDir(),"probe.bak").toPath()));
                    Files.delete(meta.toPath()); // discard only this test's injected evidence
                    assertEquals(0,a.recover());
                }else{
                    if(state.equals("done"))assertArrayEquals(next,Files.readAllBytes(target.toPath()));
                    else if(replace)assertArrayEquals(old,Files.readAllBytes(target.toPath()));
                    else assertFalse(target.exists());
                    assertEquals(0,a.recover());
                    assertFalse(meta.exists());
                }
            }
        }
    }

    @Test public void backupRefusesOversizeBeforeOpeningOutput() throws Exception {
        long max=2L*1024*1024*1024;
        LibraryBackup.requireReadableSize(max-1);
        LibraryBackup.requireReadableSize(max);
        var target=new File(f.directory,"current.zip");
        byte[] old={4,8,2,1};Files.write(target.toPath(),old);
        File large=new File(f.directory,"oversized.db"){@Override public long length(){return max+1;}};
        assertThrows(IOException.class,()->LibraryBackup.openBackupOutput(f.context,Uri.fromFile(target),large));
        assertArrayEquals(old,Files.readAllBytes(target.toPath()));
    }

    @Test public void compareThenEdit()throws Exception{
        byte[] bytes=Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
        try(var host=Robolectric.buildActivity(android.app.Activity.class).setup().visible()){
            for(String choice:List.of("library","external","merge","dual","local_edit")){
                var row=f.media(choice+".jpg");
                Files.write(Path.of(row.path),bytes);
                f.db.addTagToMedia(row.id,"图库标签","MANUAL",1);f.db.setRating(row.id,4);
                File file=new File(f.directory,choice+".xmp");
                File extra=new File(f.directory,choice+".jpg.xmp");
                byte[] initial=XmpCodec.write(null,List.of("首次外部"),2,false);
                Files.write(file.toPath(),initial);
                assertEquals(SidecarManager.ScanImport.CONFLICT,new SidecarManager(f.context,f.db).importForScan(row));
                MetadataConflict.show(host.get(),row.id,row.name,()->{});
                SettingsLayoutTest.settle();
                var dialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(dialog.isShowing());
                var root=dialog.getWindow().getDecorView();
                var mode=choice.equals("dual")?"library":choice.equals("local_edit")?"external":choice;
                android.view.View button=root.findViewWithTag("btn_"+mode);
                assertNotNull(button);assertTrue(button.isEnabled());
                byte[] edited=XmpCodec.write(initial,List.of("另一应用刚写入的标签"),5,true);
                if(choice.equals("local_edit"))f.db.addTagToMedia(row.id,"新草稿","MANUAL",1);
                else if(choice.equals("dual"))Files.write(extra.toPath(),edited);
                else Files.write(file.toPath(),edited);
                assertTrue(button.performClick());SettingsLayoutTest.settle();
                boolean keptExternal=Files.exists(file.toPath())&&Arrays.equals(edited,Files.readAllBytes(file.toPath()));
                boolean keptLocal=f.db.getTagsForMedia(row.id).stream().anyMatch(t->t.name.equals("新草稿"));
                assertTrue(choice,dialog.isShowing());
                assertEquals(choice,4,f.db.getMedia(row.id).rating);
                if(choice.equals("local_edit"))assertTrue(keptLocal);
                else if(choice.equals("dual"))assertArrayEquals(edited,Files.readAllBytes(extra.toPath()));
                else assertTrue(choice,keptExternal);
                if(dialog.isShowing())dialog.dismiss();
                SettingsLayoutTest.settle();
            }
        }
    }

    @Test public void deniedAndFullDuringSafSave()throws Exception{
        var r=Shadows.shadowOf(f.context.getContentResolver());
        var dir=new StorageAccess.Ref(Uri.parse("content://audit.test/tree/dir/document/dir"),null);
        byte[] prior=record("prior"),updated=record("updated");
        for(String which:List.of("revoked","enospc_once","enospc_persistent")){
            var ref=new StorageAccess.Ref(Uri.parse("content://audit.test/tree/dir/document/dir%2F"+which+".xmp"),null);
            AtomicReference<byte[]> disk=new AtomicReference<>(prior);
            AtomicInteger opens=new AtomicInteger();
            AtomicBoolean failed=new AtomicBoolean(true);
            r.registerInputStreamSupplier(ref.uri,()->{
                if(failed.get()&&which.equals("revoked"))throw new SecurityException("synthetic permission revoked");
                return new ByteArrayInputStream(disk.get());
            });
            java.util.function.Supplier<OutputStream> streamFactory=()->{
                int current=opens.incrementAndGet();
                return new OutputStream(){
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    @Override public void write(int b)throws IOException{
                        if(failed.get()&&(which.equals("enospc_persistent")||current==1)&&out.size()>=43){
                            disk.set(out.toByteArray());throw new IOException("ENOSPC synthetic provider");
                        }out.write(b);
                    }
                    @Override public void close(){disk.set(out.toByteArray());}
                };
            };
            r.getClass().getMethod("registerOutputStreamSupplier",Uri.class,java.util.function.Supplier.class).invoke(r,ref.uri,streamFactory);
            assertThrows(Exception.class,()->a.saveChecked(dir,which+".xmp",ref,updated,prior));
            int journals=a.snapshotPendingJournals().size();boolean intact=Arrays.equals(prior,disk.get());
            failed.set(false);
            int left=a.recover();
            if(which.equals("enospc_persistent"))assertEquals(1,journals);
            else if(which.equals("enospc_once"))assertTrue(intact);
            assertEquals(0,left);assertArrayEquals(prior,disk.get());
        }
    }
}
