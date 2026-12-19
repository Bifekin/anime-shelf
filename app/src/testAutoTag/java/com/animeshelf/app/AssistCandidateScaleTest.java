package com.animeshelf.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/** CPU-only candidate extraction. No DB I/O, UI, model inference or file decoding. */
public class AssistCandidateScaleTest {
    private static Models.MediaItem image(long id){
        var item=new Models.MediaItem();
        item.id=id;
        return item;
    }

    @Test public void rawScoreSortIsStableForTiesAndNeverElevatesUnscoredSupplements(){
        var a=image(9999999991L);var b=image(15);var c=image(7);var d=image(1);
        var video=image(4);video.video=true;
        var index=new AssistSelectionIndex(List.of(a.id,b.id,c.id,d.id,video.id,a.id),
                List.of(d,b,a,c,video,a,image(11)));
        assertEquals(List.of(a,b,c,d),index.ordered());
        assertNull(index.get(11));
        var row=new AssistRank.Row(2,new AssistRank.Feature(0,"blue_hair",0),"蓝发");
        row.add(b.id,240);row.add(a.id,240);
        row.scores.add(c.id,265,230,row.feature);
        var items=index.candidates(row,Set.of(b.id,d.id,video.id,11L));
        assertEquals(List.of(a,b,c,d),items);
        index.sort(items,row,true);
        assertEquals(List.of(c,a,b,d),items);
        index.sort(items,row,false);
        assertEquals(List.of(a,b,c,d),items);
    }

    @Test public void sparseAndDenseRowsMatchTheReferenceAcrossPageBoundaries(){
        for(int size:new int[]{100,511,512,513,1000,10000,50000}){
            var images=new ArrayList<Models.MediaItem>(size);
            var selection=new ArrayList<Long>(size);
            for(int i=0;i<size;i++){
                var image=image(1L+i*10000019L);
                images.add(image);
                selection.add(image.id);
            }
            var reversed=new ArrayList<>(images);
            Collections.reverse(reversed);
            var index=new AssistSelectionIndex(selection,reversed);
            for(int hits:new int[]{0,1,10,127,128,129,300,511,512,513,1000,10000,size}){
                if(hits>size)continue;
                var row=new AssistRank.Row(1,new AssistRank.Feature(1,"sky",0),"天空");
                for(int i=0;i<hits;i++)row.add(selection.get(i),200+i%50);
                var expected=new ArrayList<>(images.subList(0,hits));
                if(hits<size)expected.add(images.get(size-1));
                assertEquals(expected,index.candidates(row,Set.of(selection.get(size-1))));
            }
        }
    }

    @Test public void compareOneHundredSparseLabelsAcrossFiftyThousandImages(){
        int n=50000;
        var images=new ArrayList<Models.MediaItem>(n);
        var selection=new ArrayList<Long>(n);
        for(int i=0;i<n;i++){
            var image=image(1L+i*10101011L);
            images.add(image);
            selection.add(image.id);
        }
        Collections.shuffle(selection,new Random(891));
        var rows=new ArrayList<AssistRank.Row>();
        for(int k=0;k<100;k++){
            var row=new AssistRank.Row(1,new AssistRank.Feature(k,"detail_"+k,0),"候选"+k);
            for(int i=0;i<300;i++)row.add(images.get(k+i*163).id,210+i%40);
            rows.add(row);
        }
        long[] before=new long[3],after=new long[3],build=new long[3];
        for(int turn=-1;turn<3;turn++){
            long started=System.nanoTime();
            var index=new AssistSelectionIndex(selection,images);
            long old=System.nanoTime();
            var reference=new ArrayList<List<Models.MediaItem>>();
            for(var row:rows){
                var visible=new ArrayList<Models.MediaItem>();
                for(var image:index.ordered())if(row.scores.containsKey(image.id))visible.add(image);
                reference.add(visible);
            }
            long current=System.nanoTime();
            var measured=new ArrayList<List<Models.MediaItem>>();
            for(var row:rows)measured.add(index.candidates(row,Set.of()));
            long end=System.nanoTime();
            assertEquals(reference,measured);
            if(turn>=0){
                build[turn]=(old-started)/1000;
                before[turn]=(current-old)/1000;
                after[turn]=(end-current)/1000;
            }
        }
        Arrays.sort(build);Arrays.sort(before);Arrays.sort(after);
        System.out.println("ASSIST_CANDIDATES selection=50000 rows=100 hits=300 build_us="+Arrays.toString(build)
                +" scan_us="+Arrays.toString(before)+" indexed_us="+Arrays.toString(after));
    }
}
