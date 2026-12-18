package com.animeshelf.app;

import com.animeshelf.app.imagesearch.SimilarImageClusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import static org.junit.Assert.assertEquals;

/** Seed a previously confirmed batch without bringing the retired draft editor into the app. */
final class ConfirmedBatchFixture {
    @FunctionalInterface interface Decision {
        void write(long leader, JSONObject plan) throws Exception;
    }

    static BatchRunner create(BatchStore store,String run,List<Long> picks,boolean merge,Decision decision)throws Exception{
        String batch=store.freeze(SimilarImageClusters.gridQuery(),picks,null,run,merge);
        var leaders=new ArrayList<Long>();
        try(var c=store.sql.rawQuery("SELECT leader FROM review_group WHERE batch=? ORDER BY leader",new String[]{batch})){
            while(c.moveToNext())leaders.add(c.getLong(0));
        }
        // Capture real file, XMP and metadata snapshots through the current path.
        store.sql.execSQL("UPDATE review_batch SET state='RUNNING',rule=? WHERE id=?",
                new Object[]{"{\"quick\":true}",batch});
        for(long leader:leaders){
            var group=store.group(batch,leader);
            var ids=store.members(group);
            Map<Long,String> digests=merge?SimilarReview.indexedDigests(store.sql,ids):Map.of();
            if(merge)assertEquals(ids.size(),digests.size());
            var current=BatchPlan.inspect(store,group,store.get(batch),digests);
            store.save(group,current,"READY","");

            // Only test fixtures can encode the historical manual-unit and selected-offer fields.
            var doc=current.doc.put("quick",false).put("offers",new JSONArray()).put("manual",new JSONObject());
            decision.write(leader,doc);
            var legacy=new BatchPlan(doc);
            store.sql.execSQL("UPDATE review_group SET [plan]=?,exact=?,offers=?,chosen=?,trash=?,stacks=?,moves=? "
                    +"WHERE batch=? AND leader=?",new Object[]{doc.toString(),legacy.exact,legacy.offers,legacy.chosen,
                    legacy.trash,legacy.stacks,legacy.moves,batch,leader});
        }
        store.sql.execSQL("UPDATE review_batch SET rule='{}' WHERE id=?",new Object[]{batch});
        return new BatchRunner(store,batch,text->{});
    }

    static void manual(JSONObject doc,long keep,long donor)throws Exception{
        doc.put("manualUnit",new JSONObject().put("ids",new JSONArray(List.of(keep,donor)))
                .put("keep",keep).put("reason","逐张与当前保留图对比后手选"));
    }

    static void offer(JSONObject doc,long keep,long donor,boolean selected)throws Exception{
        doc.getJSONArray("offers").put(new JSONObject().put("keep",keep).put("donor",donor)
                .put("reason","已核对的画质建议").put("selected",selected));
    }

    private ConfirmedBatchFixture() {}
}
