package com.animeshelf.app;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Migration only: discard unaccepted output of the removed pixel/name guesser. */
public final class RetiredSuggestions {
    static boolean legacy(String reason){
        if(reason==null)return false;
        for(String prefix:new String[]{"媒体类型为视频","MIME 为 GIF","宽高比 ","平均饱和度 ","灰度像素 ","平均亮度 ","亮度标准差 ","白色像素 ","白底 +","边缘密度 ","透明像素 ","颜色数量","小尺寸 +","主色相 ","暖色像素","冷色像素","文件名/路径包含","文件名包含"})if(reason.startsWith(prefix))return true;
        return reason.matches("\\d+×\\d+ (横构图|竖构图|接近方形)")||reason.matches("\\d+(\\.\\d+)? (MP|KP)");
    }
    public static void removePending(SQLiteDatabase db){
        List<Long> ids=new ArrayList<>();try(Cursor q=db.rawQuery("SELECT id,reason FROM suggestions WHERE status='PENDING'",null)){while(q.moveToNext())if(legacy(q.getString(1)))ids.add(q.getLong(0));}
        for(long id:ids)db.delete("suggestions","id=?",new String[]{""+id});
    }
}
