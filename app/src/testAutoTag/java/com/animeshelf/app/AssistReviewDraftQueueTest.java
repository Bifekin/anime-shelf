package com.animeshelf.app;

import android.content.Context;
import android.content.ContextWrapper;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class AssistReviewDraftQueueTest {
    private final AssistReviewTest fixture=new AssistReviewTest();
    private final String session=UUID.randomUUID().toString();
    private final ArrayDeque<Runnable> tasks=new ArrayDeque<>();
    private final AssistReviewDraft.Queue queue=new AssistReviewDraft.Queue(tasks::add);
    private Map<String,AssistStore.Confirmation> ready;
    private long tag,other;
    private File file;

    @Before public void start()throws Exception{
        fixture.setup();
        var first=fixture.image("a");
        var second=fixture.image("b");
        fixture.select();
        tag=fixture.db.createTag("天空");
        other=fixture.db.createTag("云");
        file=new File(new File(fixture.context.getFilesDir(),"assist-review-drafts"),session);
        ready=Map.of("t"+tag,new AssistStore.Confirmation(tag,null,"天空",List.of(first,second),
                false,Map.of(first.id,"blue_sky",second.id,"sky")));
    }
    @After public void stop(){fixture.stop();}

    private void submit(Map<String,AssistStore.Confirmation> staged){
        queue.submit(fixture.context,session,fixture.selection,fixture.store.engine,staged);
    }

    private Map<String,AssistStore.Confirmation> read()throws Exception{
        return AssistReviewDraft.read(fixture.context,session,fixture.selection,fixture.store,fixture.images);
    }

    @Test public void mergingPendingUpdatesAndDiscardDuringAnActiveSaveNeverRevivesOldData()throws Exception{
        for(int i=0;i<100;i++)submit(ready);
        assertEquals(1,tasks.size());
        assertEquals("待保存",queue.status());
        tasks.remove().run();
        assertEquals("已保存",queue.status());
        assertEquals(2,read().get("t"+tag).images.size());

        Context interrupting=new ContextWrapper(fixture.context){
            boolean once=true;
            @Override public Context getApplicationContext(){return this;}
            @Override public File getFilesDir(){
                if(once){
                    once=false;
                    submit(ready);
                    submit(Map.of());
                }
                return super.getFilesDir();
            }
        };
        queue.submit(interrupting,session,fixture.selection,fixture.store.engine,ready);
        tasks.remove().run();
        assertEquals(1,tasks.size());
        assertEquals("待保存",queue.status());
        tasks.remove().run();
        assertTrue(tasks.isEmpty());
        assertTrue(read().isEmpty());
        assertEquals("",queue.status());
    }

    @Test public void sharedMediaKeepTheirSourcesAndRestorationRemovesOnlyAppliedOrChangedImages()throws Exception{
        var first=fixture.images.get(0);
        var second=fixture.images.get(1);
        var staged=new LinkedHashMap<>(ready);
        staged.put("t"+other,new AssistStore.Confirmation(other,null,"云",fixture.images,false,
                Map.of(first.id,"cloud",second.id,"cloud")));
        submit(staged);
        staged.clear();
        tasks.remove().run();
        var restored=read();
        assertEquals(2,restored.size());
        assertEquals("sky",restored.get("t"+tag).sources.get(second.id));
        assertEquals("cloud",restored.get("t"+other).sources.get(second.id));
        fixture.db.addTagToMedia(second.id,tag,"MANUAL",1);
        first.dateModified++;
        restored=read();
        assertEquals(1,restored.size());
        assertEquals(List.of(second),restored.get("t"+other).images);
        assertEquals(Map.of(second.id,"cloud"),restored.get("t"+other).sources);
        assertTrue(AssistReviewDraft.read(fixture.context,session,"other",fixture.store,fixture.images).isEmpty());
    }

    @Test public void failurePreservesLastGoodSnapshotAndCanRetry()throws Exception{
        submit(ready);
        tasks.remove().run();
        Context unavailable=new ContextWrapper(fixture.context){
            boolean once=true;
            @Override public Context getApplicationContext(){return this;}
            @Override public File getFilesDir(){
                if(once){once=false;return file;}
                return super.getFilesDir();
            }
        };
        var newer=new AssistStore.Confirmation(other,null,"云",fixture.images);
        queue.submit(unavailable,session,fixture.selection,fixture.store.engine,Map.of("t"+other,newer));
        tasks.remove().run();
        assertTrue(queue.failed());
        assertTrue(read().containsKey("t"+tag));
        queue.retry();
        tasks.remove().run();
        assertFalse(queue.failed());
        assertEquals(java.util.Set.of("t"+other),read().keySet());
    }

    @Test public void readsRc1AndRejectsTruncationAndInvalidReferences()throws Exception{
        writeLegacy(file,fixture.selection,fixture.store.engine,ready);
        assertEquals(fixture.images,read().get("t"+tag).images);
        submit(ready);
        tasks.remove().run();
        try(var out=new java.io.RandomAccessFile(file,"rw")){out.setLength(file.length()-5);}
        assertThrows(IOException.class,this::read);
        try(var out=new DataOutputStream(new GZIPOutputStream(new FileOutputStream(file)))){
            out.writeInt(3);out.writeUTF(fixture.selection);out.writeUTF(fixture.store.engine.id);
            out.writeInt(1);out.writeUTF("bad");out.writeLong(tag);out.writeBoolean(false);out.writeUTF("天空");
            out.writeBoolean(false);out.writeBoolean(false);out.writeInt(1);out.writeInt(0);
        }
        assertThrows(IOException.class,this::read);
    }

    // Exact rc.1 stream layout, for both the upgrade fixture and the size comparison.
    private static void writeLegacy(File file,String selection,AssistEngine engine,
                                    Map<String,AssistStore.Confirmation> decisions)throws IOException{
        file.getParentFile().mkdirs();
        try(var out=new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(new FileOutputStream(file))))){
            out.writeInt(2);out.writeUTF(selection);out.writeUTF(engine.id);out.writeInt(decisions.size());
            for(var entry:decisions.entrySet()){
                var value=entry.getValue();
                out.writeUTF(entry.getKey());out.writeLong(value.tag);out.writeBoolean(false);
                out.writeUTF(value.name);out.writeBoolean(value.updateMapping);out.writeInt(value.images.size());
                for(var image:value.images){
                    out.writeLong(image.id);out.writeUTF(image.uri);out.writeLong(image.size);
                    out.writeLong(image.dateModified);out.writeInt(image.width);out.writeInt(image.height);
                    out.writeBoolean(image.hash!=null);if(image.hash!=null)out.writeUTF(image.hash);
                }
            }
        }
    }

    @Test public void hundredThousandLinksCoalesceAtBothSharingRatios()throws Exception{
        for(int unique:new int[]{1000,50000}){
            var pool=new ArrayList<Models.MediaItem>();
            for(int id=1;id<=unique;id++){
                var item=new Models.MediaItem();
                item.id=id;item.uri="content://isolated/media/albums/pictures/illustration_"+id+".png";
                item.size=12000L+id;item.dateModified=id;item.width=1280;item.height=1920;
                pool.add(item);
            }
            var staged=new LinkedHashMap<String,AssistStore.Confirmation>();
            for(int n=0;n<100;n++){
                int offset=n*1000%unique;
                staged.put("t"+n,new AssistStore.Confirmation(n+1,null,"标签"+n,pool.subList(offset,offset+1000),false));
                submit(staged);
            }
            assertEquals(1,tasks.size());
            writeLegacy(file,fixture.selection,fixture.store.engine,staged);
            long old=file.length();
            tasks.remove().run();
            assertFalse(queue.failed());
            assertTrue(file.length()>0);
            System.out.println("ASSIST_DRAFT links=100000 unique="+unique+" queued=1 v2_bytes="+old+" v3_bytes="+file.length());
            try(var in=new java.io.DataInputStream(new java.util.zip.GZIPInputStream(new java.io.FileInputStream(file)))){
                assertEquals("The new draft must replace the old file",3,in.readInt());
            }
            if(unique==1000)assertTrue("High-overlap snapshot should shrink",file.length()<old);
        }
    }
}
