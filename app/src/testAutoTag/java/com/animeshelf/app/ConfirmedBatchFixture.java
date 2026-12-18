package com.animeshelf.app;

import com.animeshelf.app.imagesearch.SimilarImageClusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.assertEquals;

/** Stop after persisting the real quick decisions, just before dispatch. */
final class ConfirmedBatchFixture {
    static BatchRunner create(BatchStore store,String run,List<Long> picks,boolean merge)throws Exception{
        String batch=store.freeze(SimilarImageClusters.gridQuery(),picks,null,run);
        var leaders=new ArrayList<Long>();
        try(var c=store.sql.rawQuery("SELECT leader FROM review_group WHERE batch=? ORDER BY leader",new String[]{batch})){
            while(c.moveToNext())leaders.add(c.getLong(0));
        }
        for(long leader:leaders){
            var group=store.group(batch,leader);
            var ids=store.members(group);
            Map<Long,String> digests=merge?SimilarReview.indexedDigests(store.sql,ids):Map.of();
            if(merge)assertEquals(ids.size(),digests.size());
            var current=BatchPlan.inspect(store,group,store.get(batch),digests);
            store.save(group,current);
        }
        return new BatchRunner(store,batch,text->{});
    }

    private ConfirmedBatchFixture() {}
}
