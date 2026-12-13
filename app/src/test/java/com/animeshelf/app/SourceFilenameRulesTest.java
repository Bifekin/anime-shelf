package com.animeshelf.app;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={29,34})
public class SourceFilenameRulesTest {
    @Test public void everyBundledRuleChecksTheCompleteName()throws Exception{
        var c=RuntimeEnvironment.getApplication();
        var pack=SourceFilenameRules.get(c);
        assertSame(pack,SourceFilenameRules.get(c));
        Set<String> platforms=new HashSet<>();
        JSONObject root;
        try(InputStream stream=c.getResources().openRawResource(R.raw.source_filename_rules)){
            root=new JSONObject(new String(stream.readAllBytes(),StandardCharsets.UTF_8));
        }
        JSONArray rules=root.getJSONArray("rules");
        assertEquals(14,rules.length());
        for(int i=0;i<rules.length();i++){
            JSONObject rule=rules.getJSONObject(i);
            String file=rule.getString("positive");
            var match=pack.match(file);
            assertNotNull(file,match);
            assertEquals(rule.getString("id"),match.id());
            assertEquals(rule.getInt("revision"),match.revision());
            assertEquals(rule.getString("platform"),match.key());
            platforms.add(match.key());
            assertEquals(match,pack.match(file.toUpperCase(Locale.ROOT)));
            assertEquals(match,pack.match("dir/"+file.replace(".jpg"," (2).PNG")));
            assertNull(pack.match(rule.getString("negative")));
            assertNull(pack.match(file+".xmp"));
            assertNull(pack.match(file.replace(".jpg",".zip")));
            assertFalse(match.automatic(false));
            assertEquals(match.id().equals("PX01"),match.automatic(true));
        }
        assertEquals(11,platforms.size());
        assertThrows(IllegalArgumentException.class,()->new SourceFilenameRules(root.put("formatVersion",9)));
    }

    @Test @Config(sdk=34)
    public void largeFilenameBatchesCheckOnlyTheCurrentFile(){
        var pack=SourceFilenameRules.get(RuntimeEnvironment.getApplication());
        for(int size:new int[]{50000,100000}){
            long[] ms=new long[3];
            for(int run=0;run<3;run++){
                int matches=0;
                long start=System.nanoTime();
                for(int i=0;i<size;i++){
                    String name=switch(i%5){
                        case 0->"pixiv_"+(100000+i)+"_p1.jpg";
                        case 1->"twitter_1823456789012345678_"+(i%100)+".png";
                        case 2->"file_"+i+".jpg";
                        case 3->"IMG_2026_"+i+".webp";
                        default->i+"_1.jpg";
                    };
                    if(pack.match(name)!=null)matches++;
                }
                assertEquals(size*2/5,matches);
                ms[run]=System.nanoTime()-start;
            }
            java.util.Arrays.sort(ms);
            System.out.println("PLAN46 filenames="+size+" matcher_ms="+ms[1]/1e6);
        }
    }

    @Test public void examplesAndAmbiguousInputs(){
        var pack=SourceFilenameRules.get(RuntimeEnvironment.getApplication());
        String suffix="0123456789abcdef0123456789abcdef";
        String[] cases={
                "PX01 pixiv-123456789-p12","PX01 [Pixiv] 123456789_p0","PX02 123456789_p12",
                "PX03 123456789_p0_square1200","PX03 123456789_p0_custom1200",
                "TW01 [Twitter] 1823456789012345678_2","DB01 danbooru_1234567_"+suffix,
                "GB01 gelbooru_1234567_"+suffix,"YD01 yandere_123456_"+suffix,
                "KN01 Konachan.com - 123456 - night sky","KN01 konachan_123456_"+suffix,
                "FB01 fanbox_1234567_01","WB01 weibo_5123456789012345_01","BL01 bilibili_123456789_1"};
        for(String example:cases)assertEquals(example,example.substring(0,4),pack.match(example.substring(5)+".jpg").id());
        for(String name:List.of("123456789","IMG_20261213_102030","123456789_1","1823456789012345678_01",
                suffix,"FqwEj23aZx","my_pixiv_collection","weibo_wallpaper","x_01","notpixiv_123456789_p0",
                "yandeXre 123456 night sky","123456789_p0_backup","123456789_p0 (0)","123456789_p0 (1) (1)",
                "x_123456789012345_1234","twitter_000000000000000_1","pixiv_0_p1","danbooru_12_"+suffix+"a",
                "gelbooru_123456789012345678901","pixiv_123456789_p0.png","Konachan.net.evil - 123456 - title"))
            assertNull(name,pack.match(name+".jpg"));
    }

    @Test public void persistedRuleIdentityNeverOverridesLocks()throws Exception{
        StackRepositoryTest fixture=new StackRepositoryTest();
        fixture.prepare();
        OriginStore store=new OriginStore(fixture.db);
        long id=fixture.image("pixiv_123456789_p0.jpg","Inbox/",100,32,32,50).id;
        store.recognize(List.of(id),Map.of());
        var hint=store.get(id).current();
        assertEquals(OriginRules.HINT,hint.state());
        assertEquals("file/PX01/1:pixiv",hint.evidence());
        store.save(store.config(),new JSONObject().put("prefixAuto",true));
        assertEquals(hint,store.get(id).current());
        store.recognize(List.of(id),Map.of(id,Set.of("x")));
        assertEquals(OriginRules.CONFLICT,store.get(id).current().state());
        store.manual(store.config(),store.rows(List.of(id)),OriginRules.UNKNOWN);
        assertEquals(0,store.recognize(List.of(id),Map.of()));
        assertTrue(store.get(id).locked());
        assertFalse(store.get(id).known());
        var task=new OriginHistory(store,store.config(),"",true,true);
        task.run(false,null,()->false,n->{});
        task.run(true,null,()->true,n->{});
        store.sql.execSQL("UPDATE library_settings SET value=replace(value,'\"pack\":1','\"pack\":99') WHERE [key]='origin_progress'");
        assertNull(OriginHistory.resume(store,store.config()));
    }
}
