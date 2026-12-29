package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.OperationCanceledException;
import com.animeshelf.app.ShuffleGridWindow.Anchor;
import com.animeshelf.app.ShuffleGridWindow.Expansion;
import com.animeshelf.app.ShuffleSession.Round;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.CRC32;

/**
 * The settings, card order and first cursor become visible in one private SQLite
 * transaction. A seek updates only the cursor; a changed version also updates its
 * own row. No bitmaps, grants, raw search terms or pending operations are stored.
 */
final class ShuffleRoundStore {
    private static final int FORMAT=1, CHUNK=64*1024;
    private static final ExecutorService IO=TaskUi.serial("ShuffleMemory");
    private static final String HEADER="SELECT id,settings,format,bytes,checksum,marker,config_crc FROM draws "
            +"WHERE k=? AND epoch=? ORDER BY id DESC LIMIT 2";

    record Position(Anchor anchor,Expansion expansion,Anchor parent) {
        static final Position TOP=new Position(Anchor.TOP,Expansion.NONE,Anchor.TOP);
        ShuffleSettings.Resume resume(Round round){
            return new ShuffleSettings.Resume(round,anchor,expansion,parent);
        }
        Position view(ShuffleOrder order,int at,long member,boolean fresh){
            var next=!fresh&&expansion.stack()==order.stack(at)?expansion:Expansion.NONE;
            long key=order.independent()&&!next.child()?order.representative(at):member;
            return new Position(new Anchor(key,at,0),next,next.child()?parent:Anchor.TOP);
        }
        Position rebase(ShuffleOrder order){
            if(order.size()==0)return TOP;
            int focus=Math.max(0,order.focus());
            int expanded=order.position(expansion.member());
            var next=expanded>=0&&order.stack(expanded)==expansion.stack()
                    &&order.memberCount(expanded)>1?expansion:Expansion.NONE;
            long member=order.position(anchor.member())>=0?anchor.member():order.gridId(focus);
            return new Position(new Anchor(member,focus,anchor.offset()),next,next.child()?parent:Anchor.TOP);
        }
        private static void put(ByteBuffer b,Anchor a){
            b.putLong(a.member()).putInt(a.position()).putInt(a.offset());
        }
        private static Anchor take(ByteBuffer b){
            long id=b.getLong();
            int at=b.getInt(),dy=b.getInt();
            if(id<0||at<0||at>ShuffleOrder.MAX_MEMBERS||Math.abs((long)dy)>1_000_000)throw bad();
            return new Anchor(id,at,dy);
        }
        byte[] encode(long generation){
            ByteBuffer b=ByteBuffer.allocate(53);
            put(b,anchor);
            put(b,parent);
            b.putLong(expansion.stack()).putLong(expansion.member()).put((byte)(expansion.child()?1:0));
            b.putInt(checksum(b.array(),49,Long.toString(generation)));
            return b.array();
        }
        static Position read(byte[] raw,long generation){
            if(raw==null||raw.length!=53)throw bad();
            ByteBuffer b=ByteBuffer.wrap(raw);
            var focus=take(b);
            var parent=take(b);
            long stack=b.getLong(),member=b.getLong();
            byte child=b.get();
            if(stack<0||member<0||child<0||child>1||b.getInt()!=checksum(raw,49,Long.toString(generation)))throw bad();
            return new Position(focus,new Expansion(stack,member,child!=0),parent);
        }
    }

    record Entry(String settings,ShuffleOrder order,Position position,boolean damaged){}
    final AppDatabase db;
    final String key;
    final long epoch;
    private final LibraryQuery origin;
    private final ShuffleSettings initial;
    private final File file;
    // Accessed by IO only. Row IDs guard against delayed seeks from an older session.
    private long head=-1,recovery=-1;
    private ShuffleOrder written;
    private int writtenDrops;
    private Position marker;
    private boolean warned;
    private Change pending;

    ShuffleRoundStore(AppDatabase db,ShuffleSource source,boolean home){
        this.db=db;
        origin=source.entryQuery();
        key=source.preferenceKey(home);
        initial=ShuffleSettings.defaults(source);
        epoch=db.fileEpoch();
        file=path(db.context());
    }

    static File path(Context app){
        return new File(app.getNoBackupFilesDir(),"shuffle-resume.db");
    }

    private static SQLiteDatabase open(File path){
        // Do not let the platform's default recovery delete an unreadable catalog.
        SQLiteDatabase sql=SQLiteDatabase.openOrCreateDatabase(path.getAbsolutePath(),null,
                corrupt->{throw new SQLiteDatabaseCorruptException("续看记录不可用");});
        try{
            sql.setForeignKeyConstraintsEnabled(true);
            if(sql.getVersion()==0){
                sql.setMaximumSize(128L*1024*1024);
                sql.beginTransaction();
                try{
                    sql.execSQL("CREATE TABLE draws(id INTEGER PRIMARY KEY AUTOINCREMENT,k TEXT NOT NULL,"
                            +"epoch INTEGER NOT NULL,kind TEXT,owner INTEGER,token TEXT,settings TEXT NOT NULL,"
                            +"format INTEGER,bytes INTEGER,checksum INTEGER,marker BLOB,config_crc INTEGER)");
                    sql.execSQL("CREATE TABLE changed(k TEXT PRIMARY KEY)");
                    sql.execSQL("CREATE INDEX draw_key ON draws(k,epoch,id)");
                    // Bounded chunks also work with small Android CursorWindows.
                    sql.execSQL("CREATE TABLE pieces(frame INTEGER REFERENCES draws(id) ON DELETE CASCADE,"
                            +"part INTEGER,data BLOB NOT NULL,PRIMARY KEY(frame,part))");
                    sql.execSQL("CREATE TABLE versions(frame INTEGER REFERENCES draws(id) ON DELETE CASCADE,"
                            +"slot INTEGER,member INTEGER,PRIMARY KEY(frame,slot))");
                    sql.setVersion(FORMAT);
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
            }
            if(sql.getVersion()!=FORMAT)throw bad();
            return sql;
        }catch(RuntimeException failure){sql.close();throw failure;}
    }

    static void libraryReplaced(AppDatabase db){
        var file=path(db.context());
        IO.execute(()->{
            if(!file.exists())return;
            try(var sql=open(file)){
                forgetOld(sql,db.fileEpoch());
            }catch(RuntimeException ignored){/* The read path always checks the new epoch. */}
        });
    }
    // Keep only an opaque reset marker. Matching integer IDs in the new
    // catalog must not silently turn a previously limited scope into "all".
    private static void forgetOld(SQLiteDatabase sql,long epoch){
        String[] args={Long.toString(epoch)};
        sql.beginTransaction();
        try{
            sql.execSQL("INSERT OR IGNORE INTO changed SELECT k FROM draws WHERE epoch<>?",args);
            sql.delete("draws","epoch<>?",args);
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }

    private void checkReset(SQLiteDatabase sql){
        String query="SELECT 1 FROM changed WHERE k=? UNION ALL SELECT 1 FROM draws WHERE k=? AND epoch<>? LIMIT 1";
        try(var check=sql.rawQuery(query,new String[]{key,key,Long.toString(epoch)})){
            if(check.moveToFirst())throw new IllegalArgumentException("原图库已更换，请重新选择范围");
        }
    }


    private static IllegalArgumentException bad(){return new IllegalArgumentException("续看记录已失效");}
    private static int checksum(byte[] bytes,int length,String context){
        CRC32 crc=new CRC32();
        crc.update(context.getBytes(StandardCharsets.UTF_8));
        crc.update(bytes,0,length);
        return (int)crc.getValue();
    }

    // A read on the grid worker waits for prior accepted writes, never for UI.
    static <T> T serial(Callable<T> read){
        try{return IO.submit(read).get();}
        catch(InterruptedException stopped){
            Thread.currentThread().interrupt();
            throw new OperationCanceledException();
        }catch(ExecutionException failure){
            if(failure.getCause() instanceof RuntimeException problem)throw problem;
            if(failure.getCause() instanceof Error error)throw error;
            throw new IllegalStateException(failure.getCause());
        }
    }

    private Cursor header(SQLiteDatabase sql){
        return sql.rawQuery(HEADER,new String[]{key,Long.toString(epoch)});
    }

    String settings(){
        return serial(()->{
            if(!file.exists())return null;
            try(var sql=open(file);var row=header(sql)){
                checkReset(sql);
                return row.moveToFirst()?row.getString(1):null;
            }
        });
    }

    Entry read(CancellationSignal signal){
        return serial(()->{
            signal.throwIfCanceled();
            if(!file.exists())return new Entry(null,null,Position.TOP,false);
            String raw=null;
            try(var sql=open(file);var rows=header(sql)){
                checkReset(sql);
                while(rows.moveToNext()){
                    long id=rows.getLong(0);
                    if(raw==null){
                        raw=rows.getString(1);
                        head=id;
                    }else if(!raw.equals(rows.getString(1)))break;
                    if(rows.getInt(6)!=configChecksum(raw))throw bad();
                    var cfg=ShuffleSettings.decode(raw,initial);
                    try{
                        if(rows.getLong(2)!=FORMAT||rows.getLong(3)>ShuffleOrder.MAX_BYTES||rows.getLong(3)<8)throw bad();
                        var bytes=readBytes(sql,id,rows.getInt(3),signal);
                        if(checksum(bytes,bytes.length,key+":"+epoch+":"+raw)!=rows.getInt(4))throw bad();
                        var order=ShuffleOrder.decode(bytes,cfg.options().independent(),signal::throwIfCanceled);
                        var dropped=new HashSet<Long>();
                        try(var versions=sql.rawQuery("SELECT slot,member FROM versions WHERE frame=?",
                                new String[]{Long.toString(id)},signal)){
                            while(versions.moveToNext()){
                                if(versions.getLong(0)<0||versions.getLong(0)>=order.size())throw bad();
                                int at=versions.getInt(0);
                                long member=versions.getLong(1);
                                // A negative member can only subtract that exact singleton.
                                if(member<0){
                                    if(order.memberCount(at)!=1||member!=-order.representative(at)||dropped.size()>=64)throw bad();
                                    dropped.add(-member);
                                }else order.restoreVersion(at,member);
                            }
                        }
                        var position=Position.read(rows.getBlob(5),id);
                        recovery=id;
                        if(!dropped.isEmpty()){
                            int focus=order.position(position.anchor.member());
                            order=order.without(dropped,Math.max(0,focus),signal::throwIfCanceled);
                            order.indexPositions(signal::throwIfCanceled);
                            position=position.rebase(order);
                        }
                        if(id==head){
                            written=dropped.isEmpty()?order:null;
                            writtenDrops=0;
                            marker=position;
                        }
                        return new Entry(raw,order,position,false);
                    }catch(IllegalArgumentException invalid){
                        // Allow exactly one same-scope fallback. Never recover another selection.
                    }
                }
            }
            return new Entry(raw,null,Position.TOP,raw!=null);
        });
    }

    private static byte[] readBytes(SQLiteDatabase sql,long id,int length,CancellationSignal signal){
        if(length<8||length>ShuffleOrder.MAX_BYTES)throw bad();
        int offset=0;
        byte[] data=new byte[length];
        try(var pieces=sql.rawQuery("SELECT part,data FROM pieces WHERE frame=? ORDER BY part",
                new String[]{Long.toString(id)},signal)){
            while(pieces.moveToNext()){
                signal.throwIfCanceled();
                byte[] part=pieces.getBlob(1);
                if(offset>=length||pieces.getInt(0)!=offset/CHUNK||part.length!=Math.min(length-offset,CHUNK))throw bad();
                System.arraycopy(part,0,data,offset,part.length);
                offset+=part.length;
            }
        }
        if(offset!=length)throw bad();
        return data;
    }

    private static final class Change {
        Round round;
        Position position;
        final Map<Integer,Long> versions=new HashMap<>();
        Change(Round round){this.round=round;}
    }

    synchronized void offer(Round round,Position position,int at,long member){
        boolean schedule=pending==null;
        var order=round.order();
        if(schedule||pending.round.order().base()!=order.base())pending=new Change(round);
        pending.round=round;
        pending.position=position;
        if(at>=0){
            int slot=order==order.base()?at:order.base().position(order.representative(at));
            pending.versions.put(slot,member);
        }
        if(schedule)IO.execute(this::flush);
    }

    private void flush(){
        Change change;
        synchronized(this){change=pending;pending=null;}
        if(!Objects.equals(db.cachedFileEpoch(),epoch))return;
        var compact=change.round.order();
        var order=compact.base();
        boolean replace=written!=order;
        for(int i=replace?0:writtenDrops;i<compact.droppedCount();i++){
            int at=compact.droppedSlot(i);
            change.versions.put(at,-order.representative(at));
        }
        if(!replace&&change.versions.isEmpty()&&change.position.equals(marker))return;
        if(replace&&order.size()==0&&written==null&&head<0)return;
        try{
            byte[] bytes=replace?order.encode():null;
            try(var sql=open(file)){
                if(replace){
                    sql.setMaximumSize(128L*1024*1024);
                    prune(sql);
                }
                long next=head;
                sql.beginTransaction();
                try{
                    try(var row=header(sql)){
                        long live=row.moveToFirst()?row.getLong(0):-1;
                        if(head>=0&&live!=head)return;
                    }
                    if(replace){
                        next=writeOrder(sql,change.round,bytes);
                        versions(sql,next,order,order.initialVersions());
                    }
                    versions(sql,next,order,change.versions);
                    sql.execSQL("UPDATE draws SET marker=? WHERE id=?",new Object[]{change.position.encode(next),next});
                    if(!Objects.equals(db.cachedFileEpoch(),epoch))return;
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
                head=recovery=next;
                written=order;
                writtenDrops=compact.droppedCount();
                marker=change.position;
                warned=false;
            }
        }catch(RuntimeException failure){
            if(!warned){
                warned=true;
                var app=db.context();
                new Handler(Looper.getMainLooper()).post(()->Ui.toast(app,"本次顺序未保存，请检查存储空间"));
            }
        }
    }

    private int configChecksum(String raw){
        byte[] data=raw.getBytes(StandardCharsets.UTF_8);
        return checksum(data,data.length,key+":"+epoch);
    }

    private long writeOrder(SQLiteDatabase sql,Round round,byte[] bytes){
        var data=ShuffleSettings.of(round).encoded();
        sql.delete("changed","k=?",new String[]{key});
        // Only frozen searches carry a token. Never persist a live query string.
        String token="globalSearch".equals(origin.mode)&&!origin.rule.startsWith("live:")?origin.rule:null;
        // At most one same-configuration recovery copy, not a viewing history.
        sql.delete("draws","k=? AND (epoch<>? OR settings<>? OR id<>?)",
                new String[]{key,Long.toString(epoch),data,Long.toString(recovery)});
        long id;
        try(var insert=sql.compileStatement("INSERT INTO draws(k,epoch,kind,owner,token,settings,format,bytes,checksum,config_crc)"
                +" VALUES(?,?,?,?,?,?,?,?,?,?)")){
            insert.bindString(1,key);
            insert.bindLong(2,epoch);
            insert.bindString(3,origin.mode);
            insert.bindLong(4,origin.id);
            if(token!=null)insert.bindString(5,token);
            insert.bindString(6,data);
            insert.bindLong(7,FORMAT);
            insert.bindLong(8,bytes.length);
            insert.bindLong(9,checksum(bytes,bytes.length,key+":"+epoch+":"+data));
            insert.bindLong(10,configChecksum(data));
            id=insert.executeInsert();
        }
        try(var part=sql.compileStatement("INSERT INTO pieces(frame,part,data) VALUES(?,?,?)")){
            for(int offset=0;offset<bytes.length;offset+=CHUNK){
                part.bindLong(1,id);
                part.bindLong(2,offset/CHUNK);
                part.bindBlob(3,Arrays.copyOfRange(bytes,offset,Math.min(bytes.length,offset+CHUNK)));
                part.executeInsert();
            }
        }
        return id;
    }

    private static void versions(SQLiteDatabase sql,long id,ShuffleOrder order,Map<Integer,Long> changed){
        if(changed.isEmpty())return;
        try(var insert=sql.compileStatement("INSERT OR REPLACE INTO versions(frame,slot,member) VALUES(?,?,?)")){
            for(var item:changed.entrySet()){
                int at=item.getKey();
                long member=item.getValue();
                if(member==order.representative(at)){
                    sql.delete("versions","frame=? AND slot=?",new String[]{Long.toString(id),Integer.toString(at)});
                }else{
                    insert.bindLong(1,id);
                    insert.bindLong(2,at);
                    insert.bindLong(3,member);
                    insert.executeInsert();
                }
            }
        }
    }

    // Sweep a bounded subset of old entry metadata on new rounds only. The
    // primary and favorite rounds cannot expire with time or ordinary switching.
    private static long offset;
    private void prune(SQLiteDatabase sql){
        forgetOld(sql,epoch);
        List<Long> obsolete=new ArrayList<>();
        try(var rows=sql.rawQuery("SELECT id,kind,owner,token FROM draws WHERE id>? AND "
                +"(token IS NOT NULL OR owner>0) ORDER BY id LIMIT 8",new String[]{Long.toString(offset)})){
            while(rows.moveToNext()){
                offset=rows.getLong(0);
                String table=switch(rows.getString(1)){
                    case "album","smart" -> "albums";
                    case "tag" -> "tags";
                    case "tagGroup" -> "tag_groups";
                    case "stack" -> "media_stacks";
                    case "globalSearch" -> "global_search_media";
                    default -> null;
                };
                if(table==null)continue;
                boolean token="global_search_media".equals(table);
                if(token&&rows.isNull(3))continue;
                String query="SELECT 1 FROM "+table+" WHERE "+(token?"token":"id")+"=? LIMIT 1";
                try(var check=db.getReadableDatabase().rawQuery(query,new String[]{rows.getString(token?3:2)})){
                    if(!check.moveToFirst())obsolete.add(offset);
                }
            }
            if(rows.getCount()<8)offset=0;
        }
        for(long id:obsolete)sql.delete("draws","id=?",new String[]{Long.toString(id)});
    }
}
