package com.animeshelf.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Deterministic, append-only dataset. Installed only inside the isolated benchmark app. */
public final class SyntheticLibrary extends Instrumentation {
    static final String EXPECTED="com.animeshelf.app.benchmark";
    static final String KEY="fixture_v3";
    static final int CHUNK=1_000;
    private int requested;
    private int images;
    private String run;

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (args==null || !"synthetic-only".equals(args.getString("confirm"))) {
            finish(Activity.RESULT_CANCELED,output("Pass -e confirm synthetic-only"));
            return;
        }
        run=args.getString("mode","seed");
        requested=Integer.parseInt(args.getString("rows","10000"));
        images=Integer.parseInt(args.getString("images","10"));
        start();
    }

    @Override public void onStart() {
        Context context=getTargetContext();
        try {
            if (!EXPECTED.equals(context.getPackageName()) || !"benchmark".equals(BuildConfig.BUILD_TYPE))
                throw new IllegalStateException("Wrong target");
            if (!Set.of(1000,10000,50000,100000).contains(requested))
                throw new IllegalArgumentException("Use 1000, 10000, 50000 or 100000 rows");
            AppDatabase library=AppDatabase.get(context);
            SQLiteDatabase db=library.getWritableDatabase();
            File root=new File(context.getFilesDir(),"synthetic-v3");
            if (Files.isSymbolicLink(root.toPath())) throw new IOException("Dataset root changed");
            int existing=verifyOwner(db,root);
            if ("seed".equals(run)) {
                if (existing>requested) throw new IOException("Removing existing rows is not supported");
                if (existing<requested) seed(db,root,existing);
                // Let Android assign the app UID before optional offline model fixtures are pushed.
                if (context.getExternalFilesDir(null)==null) report("External model fixtures unavailable");
            } else if (!Set.of("query","alternatives","guards","vectors","mixed","entry","coverRead","inference","tagWrites","haruka","pixai").contains(run)) throw new IllegalArgumentException("Unknown mode");
            if (verifyOwner(db,root)!=requested) throw new IOException("Incomplete data");
            if (DatabaseUtils.queryNumEntries(db,"media_tags")!=30L*requested
                    || DatabaseUtils.queryNumEntries(db,"media_stacks")!=requested/10
                    || DatabaseUtils.queryNumEntries(db,"media","tag_count<>30")!=0)
                throw new IOException("Wrong relationship counts");
            try (var rows=db.rawQuery("PRAGMA foreign_key_check",null)) {
                if (rows.moveToFirst()) throw new IOException("Orphan relationship");
            }
            if ("alternatives".equals(run)) new QueryAlternatives(library,requested,this::report).run();
            else if ("guards".equals(run)) report(VectorChecks.run());
            else if ("vectors".equals(run)) VectorTrial.run(context,requested,this::report);
            else if ("coverRead".equals(run)) new QueryAlternatives(library,requested,this::report).compareCoverRead();
            else if ("tagWrites".equals(run)) new TagWriteTrial(library,requested,this::report).run();
            else if ("haruka".equals(run) || "pixai".equals(run)) TagTrial.run(context,root,
                    "haruka".equals(run)?AssistEngine.HARUKA:AssistEngine.PIXAI,images,this::report);
            else if ("inference".equals(run)) InferenceTrial.run(context,root,images,this::report);
            else if ("entry".equals(run)) report(MixedTrial.entry(this));
            else if ("mixed".equals(run)) new MixedTrial(this,library,root,requested,this::report).run();
            else query(library);
            finish(Activity.RESULT_OK,output("OK rows="+requested+" tags="+(requested*30)+" stacks="+(requested/10)));
        } catch (Exception | AssertionError error) {
            finish(Activity.RESULT_CANCELED,output("FAILED "+error));
        }
    }

    static int verifyOwner(SQLiteDatabase db,File root) throws IOException {
        long count=DatabaseUtils.queryNumEntries(db,"media");
        String marker=null;
        try (var rows=db.rawQuery("SELECT value FROM library_settings WHERE [key]=?",new String[]{KEY})) {
            if (rows.moveToFirst()) marker=rows.getString(0);
        }
        if (count==0 && marker==null) {
            for (String table:List.of("tags","albums","media_stacks","media_tags","folders"))
                if (DatabaseUtils.queryNumEntries(db,table)!=0) throw new IOException("Use a fresh benchmark package");
        } else {
            String prefix=root.getAbsolutePath()+"/";
            if (!Long.toString(count).equals(marker) || count%CHUNK!=0 ||
                    DatabaseUtils.queryNumEntries(db,"media","path IS NULL OR substr(path,1,?)<>? OR deleted<>0 OR hidden<>0",
                            new String[]{""+prefix.length(),prefix})!=0) throw new IOException("Not an untouched synthetic library");
        }
        return Math.toIntExact(count);
    }

    private void seed(SQLiteDatabase db,File root,int existing) throws Exception {
        byte[][] images=new byte[48][];
        for (int i=0;i<images.length;i++) images[i]=sample(i);
        long start=SystemClock.elapsedRealtime();
        if (root.getParentFile().getUsableSpace()<15_000L*(requested-existing)+128*1024*1024)
            throw new IOException("Insufficient free space");
        for (int base=existing;base<requested;base+=CHUNK) {
            int last=base+CHUNK;
            File[] pending=new File[CHUNK];
            for (int id=base+1;id<=last;id++) {
                File dir=new File(root,"set-"+((id-1)/100));
                if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create dataset");
                File image=new File(dir,"pic-"+id+".jpg");
                byte[] bytes=images[id%images.length];
                if (!image.exists()) Files.write(image.toPath(),bytes,StandardOpenOption.CREATE_NEW);
                else if (Files.isSymbolicLink(image.toPath()) || image.length()!=bytes.length
                        || !Arrays.equals(bytes,Files.readAllBytes(image.toPath())))
                    throw new IOException("Existing file differs");
                if (!image.setLastModified(time(id))) throw new IOException("Cannot set timestamp");
                pending[id-base-1]=image;
            }
            db.beginTransactionNonExclusive();
            try {
                db.execSQL("UPDATE library_settings SET value='1' WHERE [key]='sync_import'");
                if (base==0) {
                    db.execSQL("WITH RECURSIVE t(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM t WHERE i<4097)"
                            +" INSERT INTO tags(id,name) SELECT i,CASE i WHEN 1 THEN '二次元' WHEN 2 THEN '蓝发' "
                            +"WHEN 3 THEN '白发' WHEN 4 THEN '限定角色' ELSE '样本'||i END FROM t");
                    db.execSQL("INSERT INTO albums(id,name) VALUES(1,'样本')");
                }
                try (SQLiteStatement insert=db.compileStatement("INSERT INTO media(id,uri,path,folder_key,relative_path,"
                        +"name,date_added,date_modified,width,height,mime,size,rating,favorite,sort_name,extension,sidecar_key)"
                        +" VALUES(?,?,?,?,?,?,?,?,192,256,'image/jpeg',?,?,?,?,'jpg',?)")) {
                    for (int id=base+1;id<=last;id++) add(insert,id,pending[id-base-1]);
                }
                String scope="id>"+base+" AND id<="+last;
                db.execSQL("WITH RECURSIVE slots(k) AS (VALUES(1) UNION ALL SELECT k+1 FROM slots WHERE k<30)"
                        +" INSERT INTO media_tags(media_id,tag_id) SELECT id, CASE WHEN k=1 THEN 1 "
                        +"WHEN k=2 AND id%2=0 THEN 2 WHEN k=3 AND id%5=0 THEN 3 WHEN k=4 AND id%997=0 THEN 4 "
                        +"ELSE 5+(id*37+k*131)%4093 END FROM media CROSS JOIN slots WHERE "+scope);
                db.execSQL("INSERT INTO album_items(album_id,media_id) SELECT 1,id FROM media WHERE "+scope+" AND id%3<>0");
                db.execSQL("UPDATE library_settings SET value='0' WHERE [key]='sync_import'");
                db.execSQL("INSERT INTO media_stacks(id,cover_media_id,created_at,updated_at)"
                        +" SELECT (id+5)/10,id,0,0 FROM media WHERE "+scope+" AND id%10=5");
                db.execSQL("INSERT INTO media_stack_items(media_id,stack_id,sort_order)"
                        +" SELECT id,1+(id-1)/10,(id-1)%5 FROM media WHERE "+scope+" AND id%10 BETWEEN 1 AND 5");
                db.execSQL("INSERT OR REPLACE INTO library_settings([key],value) VALUES(?,?)",new Object[]{KEY,""+last});
                LibrarySchema.bumpLibraryRevision(db);
                LibrarySchema.bumpStackRevision(db);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
            if (last%5000==0 || last==requested) report("seeded="+last+" ms="+(SystemClock.elapsedRealtime()-start));
        }
    }

    private static long time(int id) { return 1_700_000_000_000L + 60_000L*id; }

    private static void add(SQLiteStatement s,int id,File file) {
        String name=file.getName();
        String folder=StoragePaths.relativeDirectory("primary",file.getParentFile());
        s.bindLong(1,id);
        s.bindString(2,Uri.fromFile(file).toString());
        s.bindString(3,file.getAbsolutePath());
        s.bindString(4,FolderUtils.normalize(folder));
        s.bindString(5,folder);
        s.bindString(6,name);
        s.bindLong(7,time(id));
        s.bindLong(8,time(id));
        s.bindLong(9,file.length());
        s.bindLong(10,id%6);
        s.bindLong(11,id%7==0?1:0);
        s.bindString(12,NaturalNames.key(name));
        s.bindString(13,LibrarySchema.key("primary",folder,name));
        s.executeInsert();
    }

    private static byte[] sample(int i) {
        Bitmap image=Bitmap.createBitmap(192,256,Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas=new Canvas(image);
            Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new LinearGradient(0,0,192,256,Color.HSVToColor(new float[]{i*7,.58f,.88f}),
                    Color.HSVToColor(new float[]{(i*7+66)%360,.72f,.40f}),Shader.TileMode.CLAMP));
            canvas.drawRect(0,0,192,256,paint);
            paint.setShader(null);
            paint.setColor(0xd0ffffff);
            canvas.drawCircle(42+i*17%112,72+i*29%112,20+i%16,paint);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            if (!image.compress(Bitmap.CompressFormat.JPEG,91,out)) throw new IllegalStateException();
            return out.toByteArray();
        } finally { image.recycle(); }
    }

    private void query(AppDatabase library) {
        BenchmarkQueries.run(library,requested,this::report);
    }

    private void report(String line) { sendStatus(0,output(line)); }
    private static Bundle output(String text) {
        Bundle value=new Bundle();
        value.putString("stream",text+"\n");
        return value;
    }
}
