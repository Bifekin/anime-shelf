package com.animeshelf.app;
import android.app.*;
import java.util.*;

public final class BatchMenu {
    static void value(Activity a,List<Long> ids,Integer rating,Boolean favorite,Runnable done){TaskUi.run(a,rating==null?"设置收藏":"设置评分",p->{int count=BulkMetadataEdit.value(AppDatabase.get(a),ids,rating,favorite,p);MetadataQueue.changed(a);return "已更新 "+count+" 张到图库；保存元数据后写入 XMP。";},done);}
}
