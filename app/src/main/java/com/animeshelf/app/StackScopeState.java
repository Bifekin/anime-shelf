package com.animeshelf.app;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenPrefs;

/** A result belongs to one scope and one visibility policy, independent of presentation filters. */
public final class StackScopeState {
    private StackScopeState(){}
    private static final String KEY=ImageScope.STACK_KEY;
    private static final String REV="stack_input_rev";
    private static final String GENERATION="stack_scope_rev";
    public record Inputs(String raw,long revision,long generation,boolean hidden,long visibility) {
        public LibraryQuery query(){return raw.isEmpty()?new LibraryQuery():ImageScope.decode(raw,true);}
    }

    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS similar_scope_state(id INTEGER PRIMARY KEY,run TEXT,definition TEXT,"
                +"hidden INTEGER,revision INTEGER,unsafe INTEGER DEFAULT 0)");
        // Do not authorize v3 results which predate scope and visibility evidence.
        db.execSQL("INSERT OR IGNORE INTO similar_scope_state(id,run,definition,hidden,revision,unsafe)"
                +" SELECT 1,active_run,'',0,-1,1 FROM similar_image_state WHERE id=1");
        db.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES('"+REV+"','0'),('"+GENERATION+"','0')");
        String input="UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key='"+REV+"';";
        String unsafe="UPDATE similar_scope_state SET unsafe=1 WHERE id=1 AND unsafe=0;";
        db.execSQL("CREATE TRIGGER IF NOT EXISTS scope_media_hint AFTER UPDATE OF name,relative_path,folder_key,volume ON media"
                +" WHEN (OLD.name IS NOT NEW.name OR OLD.relative_path IS NOT NEW.relative_path OR OLD.folder_key IS NOT NEW.folder_key"
                +" OR OLD.volume IS NOT NEW.volume) AND EXISTS(SELECT 1 FROM image_search_features WHERE media_id=NEW.id)"
                +" BEGIN "+input+" END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS scope_media_hidden AFTER UPDATE OF hidden ON media WHEN OLD.hidden<>NEW.hidden"
                +" BEGIN "+input+unsafe+" END");
        for(String op:new String[]{"INSERT","DELETE","UPDATE"}){
            String key=op.equals("DELETE")?"OLD.key":"NEW.key";
            db.execSQL("CREATE TRIGGER IF NOT EXISTS scope_pref_"+op+" AFTER "+op+" ON library_settings WHEN "+key+"='"+KEY+"'"
                    +" BEGIN UPDATE library_settings SET value=CAST(value AS INTEGER)+1 WHERE key='"+GENERATION+"'; END");
            String pending=op.equals("UPDATE")?"OLD.state<>NEW.state":(op.equals("DELETE")?"OLD":"NEW")+".state<>1";
            db.execSQL("CREATE TRIGGER IF NOT EXISTS scope_pending_"+op+" AFTER "+op+" ON hidden_records WHEN "+pending
                    +" BEGIN "+input+unsafe+" END");
        }
    }

    public static Inputs capture(SQLiteDatabase db){
        try(var c=db.rawQuery("SELECT COALESCE((SELECT COALESCE(value,'invalid') FROM library_settings WHERE key='"+KEY+"'),''),"
                +"(SELECT value FROM library_settings WHERE key='"+REV+"'),"
                +"(SELECT value FROM library_settings WHERE key='"+GENERATION+"')",null)){
            c.moveToFirst();
            return new Inputs(c.getString(0),c.getLong(1),c.getLong(2),HiddenPrefs.showHiddenInApp(),HiddenPrefs.visibilityRevision());
        }
    }

    public static void publish(SQLiteDatabase db,String run,Inputs inputs){
        db.execSQL("INSERT OR REPLACE INTO similar_scope_state(id,run,definition,hidden,revision) VALUES(1,?,?,?,?)",
                new Object[]{run,inputs.raw(),inputs.hidden()?1:0,inputs.revision()});
        moved=null;
    }

    public static boolean reusable(SQLiteDatabase db,Inputs inputs){
        return DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM similar_scope_state WHERE id=1 AND run="
                +ImageSearchIndex.SIMILAR_RUN+" AND unsafe=0 AND definition=? AND hidden=? AND revision=?",
                new String[]{inputs.raw(),inputs.hidden()?"1":"0",Long.toString(inputs.revision())})==1;
    }

    private record Check(SQLiteDatabase db,String run,long revision,boolean matches){}
    private static volatile Check moved;
    static boolean current(SQLiteDatabase db){
        String run,raw;
        long revision;
        try(var c=db.rawQuery("SELECT s.run,s.definition,s.hidden,s.revision,s.unsafe,"
                +"COALESCE((SELECT COALESCE(value,'invalid') FROM library_settings WHERE key='"+KEY+"'),''),"
                +"(SELECT value FROM library_settings WHERE key='"+REV+"') FROM similar_scope_state s"
                +" WHERE s.id=1 AND s.run="+ImageSearchIndex.SIMILAR_RUN,null)){
            if(!c.moveToFirst())return true; // no published run
            raw=c.getString(1);
            if(c.getInt(4)!=0||(c.getInt(2)!=0)!=HiddenPrefs.showHiddenInApp()||!raw.equals(c.getString(5)))return false;
            revision=c.getLong(6);
            if(raw.isEmpty()||revision==c.getLong(3))return true;
            run=c.getString(0);
        }
        // A rename only changes matching hints. A move outside the selected roots invalidates the list.
        Check saved=moved;
        if(saved!=null&&saved.db==db&&saved.run.equals(run)&&saved.revision==revision)return saved.matches;
        LibraryQuery q=ImageScope.decode(raw,true);
        if(q.stackScope.isEmpty())return true;
        var args=new java.util.ArrayList<String>();
        String where=DirectoryScope.condition(db,q.stackScope,ImageScope.definition(q.stackScope),args);
        boolean matches=DatabaseUtils.longForQuery(db,"SELECT NOT EXISTS(SELECT 1 FROM similar_image_members p"
                +" JOIN media m ON m.id=p.media_id WHERE p.run="+ImageSearchIndex.SIMILAR_RUN+" AND NOT ("+where+"))",
                args.toArray(new String[0]))==1;
        if(!db.inTransaction())moved=new Check(db,run,revision,matches);
        return matches;
    }
}
