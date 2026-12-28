package com.animeshelf.app;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/** Evidence from the latest completed move into this private bucket, shared by restore and purge. */
final class TrashIdentity {
    private final Map<String,JSONObject> expected=new HashMap<>();
    private String image;

    void load(JSONObject record)throws Exception{
        expected.clear();
        image=record.optString("destImage",null);
        for(String key:new String[]{"destImage","destXmp"}){
            String hashKey=key.equals("destImage")?"imageHash":"xmpHash";
            boolean attributes=record.has(key+"Proof");
            if(!attributes&&!record.has(hashKey))continue;
            String path=record.getString(key);
            JSONObject proof=attributes?record.getJSONObject(key+"Proof"):new JSONObject();
            if(attributes)requireAttributes(proof);
            if(record.has(hashKey)){
                String hash=record.getString(hashKey);
                if(!BackupMedia.validDigest(hash)||proof.has("sha256")&&!hash.equals(proof.getString("sha256")))
                    throw changed();
                proof.put("sha256",hash);
            }
            if(expected.put(path,proof)!=null)throw changed();
        }
    }

    static void requireAttributes(JSONObject proof)throws Exception{
        if(proof.isNull("owner")||proof.getString("owner").isEmpty()||proof.isNull("modified")
                ||proof.getLong("size")<0||proof.has("sha256")&&!BackupMedia.validDigest(proof.getString("sha256")))
            throw changed();
    }

    private static IOException changed(){
        return new IOException("回收站文件或归属记录已变化，已保留文件，请核对");
    }

    JSONObject verify(FileOperations files,StorageAccess.Ref ref,boolean original)throws Exception{
        String token=ref.token();
        if(original&&image!=null&&!image.equals(token))throw changed();
        JSONObject saved=expected.remove(token);
        if(saved==null)return null;
        if(!saved.has("owner")){
            JSONObject current=files.proof(ref);
            FileOperations.compareProof(saved,current);
            return current;
        }
        try{
            files.checkFileState(ref,saved);
            return saved;
        }catch(IOException mismatch){
            // Only tolerate timestamp drift on the same file with a known matching digest.
            if(!saved.has("sha256"))throw changed();
            JSONObject state=files.fileState(ref);
            if(!saved.getString("owner").equals(state.optString("owner"))
                    ||saved.getLong("size")!=state.getLong("size"))throw changed();
            JSONObject now=files.proof(ref);
            FileOperations.compareProof(state,now);
            if(!saved.getString("sha256").equals(now.getString("sha256")))throw changed();
            return now;
        }
    }

    void requireComplete()throws IOException{
        if(!expected.isEmpty())throw changed();
    }
}
