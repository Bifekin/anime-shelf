package com.animeshelf.app;

import java.util.Arrays;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

/** Reproducible synthetic score-only comparisons. No image labels or device performance inferred. */
public class PersonalRankScaleTest {
    private static final int VOCAB=1024;

    private static AssistRank.Profile profile(Random random,int base,int width){
        int[] features=new int[width];
        for(int i=0;i<width;i++){
            int id=i<3?i:3+((base+i)%(VOCAB-3));
            features[i]=(id<<8)|(61+random.nextInt(195));
        }
        Arrays.sort(features);
        return new AssistRank.Profile(features);
    }
    private record Data(PersonalSamples[] tags,AssistRank.Profile[] images,int positives) {}

    private static Data fixture(int count,int positives,boolean dense){
        Random random=new Random(323);
        PersonalSamples[] tags=new PersonalSamples[count];
        for(int i=0;i<count;i++){
            var samples=tags[i]=new PersonalSamples();
            for(int j=0;j<positives;j++)samples.positive.add(profile(random,dense?0:(i*31+j*2)%VOCAB,12));
            for(int j=0;j<12;j++)samples.negative.add(profile(random,random.nextInt(VOCAB),10));
        }
        var images=new AssistRank.Profile[1024];
        for(int i=0;i<images.length;i++)images[i]=i%4==0?tags[i%count].positive.get(i%positives)
                :profile(random,dense?0:random.nextInt(VOCAB),12);
        return new Data(tags,images,positives);
    }

    @Test public void exactSparseAndDensePathsMatchAtEveryThreshold(){
        for(boolean dense:new boolean[]{false,true})for(int positive:new int[]{2,12,24,32}){
            // Generate the same 32-example superset and held-fixed negatives/queries every time.
            var whole=fixture(32,32,dense);
            for(var tag:whole.tags)tag.positive.subList(positive,32).clear();
            var data=new Data(whole.tags,whole.images,positive);
            var index=PersonalSamples.Products.create(data.tags,VOCAB);
            float[] dot=new float[index.size];
            int[] hits=new int[3];
            int top4=0,top8=0;
            for(var image:data.images){
                index.fill(image,dot);
                int total=0;
                for(int t=0;t<data.tags.length;t++){
                    var pool=data.tags[t];
                    float fit=pool.fit(image);
                    for(int level=0;level<3;level++){
                        float threshold=level==0?.7f:level==1?.6f:.5f;
                        assertEquals(fit<threshold?-1:fit,pool.match(image,threshold,dot,t*positive),0);
                        if(fit>=threshold)hits[level]++;
                    }
                    if(fit>=.6f)total++;
                }
                top4+=Math.min(total,4);
                top8+=Math.min(total,8);
            }
            assertTrue(hits[0]<=hits[1]&&hits[1]<=hits[2]);
            assertTrue(top4<=top8&&top8<=hits[1]);
            System.out.println("PersonalRank synthetic dense="+dense+" positives="+positive+" hits="
                    +Arrays.toString(hits)+" retained4/8="+top4+"/"+top8);
        }
    }

    private static long run(Data data,int count,PersonalSamples.Products index){
        float[] dot=index==null?null:new float[index.size];
        long checksum=0;
        for(int i=0;i<count;i++){
            var image=data.images[i%data.images.length];
            if(index!=null)index.fill(image,dot);
            for(int t=0;t<data.tags.length;t++){
                var pool=data.tags[t];
                float fit=index==null?pool.fit(image):pool.match(image,.6f,dot,t*data.positives);
                if(fit>=.6f)checksum=31*checksum+Float.floatToIntBits(fit)+t;
            }
        }
        return checksum;
    }

    @Test public void fiftyThousandSelectionsAndOneHundredTargets(){
        var matrix="1".equals(System.getenv("ANIMESHELF_PROFILE_FULL"))
                ?new int[][]{{10000,10},{50000,50},{50000,100},{50000,200},{100000,100}}
                :new int[][]{{50000,100}};
        for(int[] size:matrix){
            var data=fixture(size[1],12,false);
            var index=PersonalSamples.Products.create(data.tags,VOCAB);
            assertEquals(run(data,1000,null),run(data,1000,index));
            long[] baseline=new long[3],optimized=new long[3];
            long hash=0;
            for(int round=0;round<3;round++){
                long start=System.nanoTime();
                hash=run(data,size[0],null);
                long split=System.nanoTime();
                assertEquals(hash,run(data,size[0],index));
                long end=System.nanoTime();
                baseline[round]=(split-start)/1_000_000;
                optimized[round]=(end-split)/1_000_000;
            }
            assertNotEquals(0L,hash);
            System.out.println("PersonalRank kernel images="+size[0]+" targets="+size[1]+" full_ms="
                    +Arrays.toString(baseline)+" indexed_ms="+Arrays.toString(optimized)+" hash="+hash);
        }
    }
}
