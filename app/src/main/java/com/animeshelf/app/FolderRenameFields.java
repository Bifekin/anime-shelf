package com.animeshelf.app;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.File;
import java.util.*;
import org.json.*;

/** Only directory references move. Names, notes, text queries and arbitrary JSON-looking strings are opaque. */
final class FolderRenameFields {
    private final String volume,oldFolder,newFolder,oldPath,newPath;

    FolderRenameFields(String from,String to,String oldPath,String newPath){
        int divider=from.indexOf('|');
        this.volume=from.substring(0,divider);
        oldFolder=from.substring(divider+1);
        newFolder=to.substring(to.indexOf('|')+1);
        this.oldPath=oldPath;
        this.newPath=newPath;
    }

    private String folder(String value,String owner){
        int bar=value.indexOf('|');
        if(bar>=0){
            if(!volume.equalsIgnoreCase(value.substring(0,bar)))return value;
            return value.substring(0,bar+1)+FolderOps.prefix(value.substring(bar+1),oldFolder,newFolder);
        }
        return volume.equalsIgnoreCase(owner)?FolderOps.prefix(value,oldFolder,newFolder):value;
    }

    private String path(String value){
        if(value.startsWith("file:")){
            String before=Uri.parse(value).getPath(),after=FolderOps.prefix(before,oldPath,newPath);
            if(Objects.equals(before,after))return value;
            String uri=new File(after).toURI().toASCIIString();
            return value.endsWith("/")&&!uri.endsWith("/")?uri+"/":uri;
        }
        if(value.startsWith("content:")&&value.contains("/document/")){
            try{
                Uri uri=Uri.parse(value);
                if(!"com.android.externalstorage.documents".equals(uri.getAuthority()))return value;
                String key=DocumentsContract.getDocumentId(uri).replaceFirst(":","|");
                String moved=folder(key,null);
                if(!key.equals(moved))return new File(SmartValues.folderLabel(moved)).toURI().toASCIIString();
            }catch(IllegalArgumentException ignored){}
            return value;
        }
        return FolderOps.prefix(value,oldPath,newPath);
    }

    private static boolean put(JSONObject object,String field,String after)throws JSONException{
        if(Objects.equals(object.opt(field),after))return false;
        object.put(field,after);
        return true;
    }

    private boolean journal(JSONObject data)throws JSONException{
        boolean changed=false;
        for(String field:List.of("oldUri","oldPath","oldParent","newPath","sourceImage","sourceDirectory",
                "sourceXmp","destImage","destXmp","tempImage","tempXmp","sharedDestXmp","sharedDirectory",
                "directory","destImageInput","destXmpInput","tempImageInput","tempXmpInput")){
            if(data.opt(field) instanceof String original)changed|=put(data,field,path(original));
        }
        if(data.opt("oldRelative") instanceof String rel)
            changed|=put(data,"oldRelative",folder(rel,data.optString("oldVolume")));
        if(data.opt("copyFolder") instanceof String key)changed|=put(data,"copyFolder",folder(key,null));
        return changed;
    }

    private boolean folders(JSONObject scope,String field)throws JSONException{
        JSONArray values=scope.optJSONArray(field);
        if(values==null)return false;
        boolean changed=false;
        for(int i=0;i<values.length();i++)if(values.opt(i) instanceof String value){
            String mapped=folder(value,null);
            if(!mapped.equals(value)){values.put(i,mapped);changed=true;}
        }
        return changed;
    }

    private boolean rule(JSONObject group,int depth)throws JSONException{
        if(depth>10)throw new JSONException("条件嵌套过深");
        boolean changed=false;
        JSONArray conditions=group.optJSONArray("conditions");
        if(conditions!=null)for(int i=0;i<conditions.length();i++){
            JSONObject c=conditions.optJSONObject(i);
            if(c==null)continue;
            String field=c.optString("field");
            if(!SmartValues.isFolder(field)&&!"queryScope".equals(field))continue;
            Object original=c.opt("value");
            JSONObject scope=original instanceof JSONObject object?object:new JSONObject(c.getString("value"));
            boolean moved=SmartValues.isFolder(field)
                    ?folders(scope,"paths") | folders(scope,"patterns"):query(scope,depth+1);
            if(moved){
                if(original instanceof String)c.put("value",scope.toString());
                changed=true;
            }
        }
        JSONArray children=group.optJSONArray("groups");
        if(children!=null)for(int i=0;i<children.length();i++)changed|=rule(children.getJSONObject(i),depth+1);
        return changed;
    }

    private boolean query(JSONObject q,int depth)throws JSONException{
        if(depth>10)throw new JSONException("查询嵌套过深");
        boolean changed=false;
        if("folder".equals(q.optString("mode"))&&q.opt("folder") instanceof String key)
            changed=put(q,"folder",folder(key,q.optString("volume")));
        if("smart".equals(q.optString("mode"))&&!q.optString("rule").isEmpty()){
            JSONObject nested=new JSONObject(q.getString("rule"));
            if(rule(nested,depth+1))changed|=put(q,"rule",nested.toString());
        }
        if(!q.optString("stackScope").isEmpty()){
            JSONObject stack=new JSONObject(q.getString("stackScope"));
            if(folders(stack,"folders"))changed|=put(q,"stackScope",stack.toString());
        }
        return changed;
    }

    void update(SQLiteDatabase db,String table,String column){
        try(var c=db.rawQuery("SELECT rowid,"+column+" FROM "+table+" WHERE "+column+" IS NOT NULL",null)){
            while(c.moveToNext()){
                String raw=c.getString(1);
                try{
                    var data=new JSONObject(raw);
                    boolean changed=switch(table){
                        case "file_journal" -> journal(data);
                        case "bookmarks","custom_media_order" -> query(data,0);
                        case "albums" -> rule(data,0);
                        default -> throw new IllegalArgumentException();
                    };
                    if(!changed)continue;
                    ContentValues values=new ContentValues();
                    values.put(column,data.toString());
                    db.update(table,values,"rowid=?",new String[]{c.getString(0)});
                }catch(JSONException malformed){ /* Keep unsupported records byte-for-byte. */ }
            }
        }
    }

    void migrateRecognition(SQLiteDatabase db){
        long after=0;
        while(true){
            Map<Long,String> changes=new LinkedHashMap<>();
            try(var c=db.rawQuery("SELECT id,scope FROM model_tasks WHERE kind=? AND state<>'DONE'"
                    +" AND id>? ORDER BY id LIMIT 64",new String[]{ModelTasks.RECOGNITION,Long.toString(after)})){
                if(!c.moveToFirst())return;
                do{
                    after=c.getLong(0);
                    String before=c.getString(1);
                    try{
                        String mapped=recognition(before);
                        if(!before.equals(mapped))changes.put(after,mapped);
                    }catch(JSONException|IllegalArgumentException badScope){
                        changes.put(after,"invalid");
                    }
                }while(c.moveToNext());
            }
            for(var row:changes.entrySet()){
                db.execSQL("UPDATE model_tasks SET scope=?,token=?,preparing=-1,"
                        +"state=CASE WHEN state IN('RUNNING','PAUSING') THEN 'INTERRUPTED' ELSE state END,"
                        +"message=? WHERE id=? AND kind=? AND state<>'DONE'",new Object[]{
                        row.getValue(),UUID.randomUUID().toString(),"invalid".equals(row.getValue())
                        ?"原任务范围无效，请重新选择":"文件夹已改名，可按新位置继续",row.getKey(),ModelTasks.RECOGNITION});
            }
        }
    }

    private String recognition(String request)throws JSONException{
        if(!AssistEngine.supportsRequest(request))return request;
        String payload=AssistEngine.payload(request);
        if(payload.startsWith("selection:"))return request;
        JSONObject spec=new JSONObject(payload);
        JSONObject source=new JSONObject(spec.getString("query"));
        if(!query(source,0))return request;
        spec.put("query",source.toString());
        return request.substring(0,request.length()-payload.length())+spec;
    }
}
