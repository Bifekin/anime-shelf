package com.animeshelf.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import com.animeshelf.app.security.VaultCrypto;
import org.json.*;

/** The external authenticated commit is authoritative. No local index is required to reopen it. */
public final class VaultRepository implements AutoCloseable {
    static final String HEADER = "vault.header";
    static final int INDEX_LIMIT = 32 * 1024 * 1024, XMP_LIMIT = 16 * 1024 * 1024;
    private static final String UUID_PATTERN = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final Object WRITE_LOCK = new Object();
    final VaultFiles files;
    public final String id;
    private final byte[] master;
    private JSONObject index;
    private String committed;
    private volatile boolean fallback, closed;
    final VaultThumbnails thumbnails = new VaultThumbnails(this);

    boolean isClosed() { return closed; }

    interface Input { InputStream open() throws Exception; }

    static final class Source {
        final String name, directory, xmpName, status;
        final Input primary, xmp;
        long modified, xmpModified;
        String committedAsset, originalDirectory;
        VaultSources.Original original;
        File localOriginal;
        String galleryUri;
        Source(String name, String directory, Input primary, String xmpName, Input xmp, String status) {
            this.name = name; this.directory = directory; this.primary = primary;
            this.xmpName = xmpName; this.xmp = xmp; this.status = status;
        }
    }

    static String newCode() { return VaultCrypto.encode(VaultCrypto.random(32)); }

    private VaultRepository(VaultFiles files, String id, byte[] master) {
        this.files = files; this.id = id; this.master = master;
    }

    static VaultRepository create(VaultFiles files, char[] password, String code) throws Exception {
        synchronized (WRITE_LOCK) {
            if (!files.names().isEmpty()) throw new IOException("请选择一个专用空目录，已有文件不会覆盖");
            if (password.length < 12 || password.length > 256) throw new IOException("恢复密码需为 12–256 个字符");
            String id = UUID.randomUUID().toString();
            byte[] master = VaultCrypto.random(32), salt = VaultCrypto.random(16);
            byte[] passwordKey = VaultCrypto.passwordKey(password, salt), codeKey = recoveryKey(id, code);
            VaultRepository vault = new VaultRepository(files, id, master);
            try {
                JSONObject header = new JSONObject().put("version", 1).put("vaultId", id)
                        .put("kdf", "argon2id-19").put("memoryKiB", VaultCrypto.ARGON_MEMORY)
                        .put("iterations", VaultCrypto.ARGON_ITERATIONS).put("parallelism", VaultCrypto.ARGON_LANES)
                        .put("salt", VaultCrypto.encode(salt))
                        .put("passwordSlot", VaultCrypto.encode(VaultCrypto.seal(passwordKey, id + "/v1/password", master)))
                        .put("recoverySlot", VaultCrypto.encode(VaultCrypto.seal(codeKey, id + "/v1/recovery", master)));
                for (byte[] recovered : new byte[][]{unwrap(header, passwordKey, false), unwrap(header, codeKey, true)}) {
                    boolean equal = MessageDigest.isEqual(recovered, master);
                    Arrays.fill(recovered, (byte) 0);
                    if (!equal) throw new IOException("恢复凭证校验失败");
                }
                vault.commit(new JSONArray(), 1);
                writeChecked(files, HEADER, bytes(header));
                return vault;
            } catch (Exception failure) { vault.close(); throw failure; }
            finally { Arrays.fill(passwordKey, (byte) 0); Arrays.fill(codeKey, (byte) 0); }
        }
    }

    static VaultRepository open(VaultFiles files, char[] secret, boolean recovery) throws Exception {
        JSONObject header = json(read(files, HEADER, 8192));
        if (header.getInt("version") != 1 || !"argon2id-19".equals(header.getString("kdf"))
                || header.getInt("memoryKiB") != VaultCrypto.ARGON_MEMORY
                || header.getInt("iterations") != VaultCrypto.ARGON_ITERATIONS
                || header.getInt("parallelism") != VaultCrypto.ARGON_LANES)
            throw new IOException("不支持此保险箱格式或密钥参数");
        String id = uuid(header.getString("vaultId"));
        if (secret.length == 0 || secret.length > 256) throw new IOException("请输入有效的恢复凭证");
        byte[] key = recovery ? recoveryKey(id, new String(secret).trim())
                : VaultCrypto.passwordKey(secret, VaultCrypto.decode(header.getString("salt"), 16));
        byte[] master;
        try { master = unwrap(header, key, recovery); }
        catch (Exception invalid) { throw new IOException("恢复凭证不正确，或密钥封装已损坏", invalid); }
        finally { Arrays.fill(key, (byte) 0); }
        VaultRepository vault = new VaultRepository(files, id, master);
        try { vault.load(); return vault; }
        catch (Exception failure) { vault.close(); throw failure; }
    }

    private static byte[] unwrap(JSONObject header, byte[] key, boolean recovery) throws Exception {
        String slot = recovery ? "recovery" : "password";
        return VaultCrypto.open(key, header.getString("vaultId") + "/v1/" + slot,
                VaultCrypto.decode(header.getString(slot + "Slot"), 60));
    }

    private static byte[] recoveryKey(String id, String code) throws Exception {
        byte[] raw = VaultCrypto.decode(code, 32);
        try { return VaultCrypto.subkey(raw, id + "/v1/recovery-key"); }
        finally { Arrays.fill(raw, (byte) 0); }
    }

    private void load() throws Exception {
        requireOpen();
        List<String> candidates = new ArrayList<>();
        for (String name : files.names()) if (name.matches("c-[0-9]{19}-" + UUID_PATTERN + "\\.bin")) candidates.add(name);
        candidates.sort(Comparator.reverseOrder());
        fallback = false;
        for (String marker : candidates) {
            String token = marker.substring(2, marker.length() - 4);
            try {
                index = readCommit(token);
                committed = token;
                return;
            } catch (Exception invalid) { fallback = true; }
        }
        throw new IOException("未找到认证有效的已提交索引，原目录未改动");
    }

    private JSONObject readCommit(String token) throws Exception {
        byte[] proof = openRecord("commit", token, read(files, commitName(token), 256));
        byte[] sealed = read(files, manifestName(token), INDEX_LIMIT);
        if (!MessageDigest.isEqual(proof, hash(sealed))) throw new IOException("索引与提交记录不匹配");
        JSONObject result = json(openRecord("manifest", token, sealed));
        if (result.getInt("version") != 1 || !id.equals(result.getString("vaultId"))
                || result.getLong("generation") != Long.parseLong(token.substring(0, 19)))
            throw new IOException("保险箱索引不匹配");
        JSONArray assets = result.getJSONArray("assets");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!ids.add(uuid(asset.getString("id")))) throw new IOException("索引包含重复资产");
            validateName(asset.getString("name"));
            validateDirectory(asset.getString("directory"));
            JSONObject primary=asset.getJSONObject("primary");
            validateComponent(primary);
            if(primary.getLong("length")==0&&!"ORPHAN".equals(asset.getString("status")))
                throw new IOException("主图为空");
            if (!asset.isNull("xmp")) validateComponent(asset.getJSONObject("xmp"));
        }
        return result;
    }

    private static void validateComponent(JSONObject component) throws Exception {
        uuid(component.getString("object"));
        VaultCrypto.decode(component.getString("key"), 32);
        VaultCrypto.decode(component.getString("sha"), 32);
        if (component.getLong("length") < 0) throw new IOException("对象长度无效");
        validateName(component.getString("name"));
    }

    synchronized List<JSONObject> assets() throws Exception {
        requireOpen();
        List<JSONObject> assets = new ArrayList<>();
        JSONArray rows = index.getJSONArray("assets");
        for (int i = 0; i < rows.length(); i++) assets.add(new JSONObject(rows.getJSONObject(i).toString()));
        return assets;
    }

    synchronized List<JSONObject> assetsView() throws Exception {
        requireOpen();
        JSONArray rows = index.getJSONArray("assets");
        List<JSONObject> view = new ArrayList<>(rows.length());
        for (int i = 0; i < rows.length(); i++) view.add(shallowCopy(rows.getJSONObject(i)));
        return Collections.unmodifiableList(view);
    }

    private static JSONObject shallowCopy(JSONObject source) throws JSONException {
        JSONObject copy = new JSONObject();
        Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            copy.put(key, source.get(key));
        }
        return copy;
    }

    boolean fallback() { return fallback; }

    synchronized VaultRepository reopenCopy(VaultFiles copy) throws Exception {
        requireOpen();
        if (!MessageDigest.isEqual(read(files, HEADER, 8192), read(copy, HEADER, 8192)))
            throw new IOException("归档恢复凭证封装与当前保险箱不一致");
        VaultRepository duplicate = new VaultRepository(copy, id, master.clone());
        try { duplicate.load(); return duplicate; }
        catch (Exception error) { duplicate.close(); throw error; }
    }

    public synchronized byte[] wrapDevice(javax.crypto.Cipher authenticated) throws Exception {
        requireOpen();
        authenticated.updateAAD((id + "/v1/device").getBytes(StandardCharsets.UTF_8));
        return authenticated.doFinal(master);
    }

    static VaultRepository openWithDevice(VaultFiles files, String expectedId, byte[] key) throws Exception {
        JSONObject header = json(read(files, HEADER, 8192));
        if (header.getInt("version") != 1 || !uuid(expectedId).equals(header.getString("vaultId")) || key.length != 32)
            throw new IOException("设备解锁与所选保险箱不匹配");
        VaultRepository vault = new VaultRepository(files, expectedId, key.clone());
        try { vault.load(); return vault; }
        catch (Exception error) { vault.close(); throw error; }
    }

    private void checkWritable() throws Exception {
        String previous = committed;
        load();
        if (fallback) throw new IOException("保险箱已回退到较早索引，请先导出已恢复的数据");
        if (!Objects.equals(previous, committed)) throw new IOException("保险箱索引已改变，请重新打开后再试");
    }

    synchronized int importSources(List<Source> sources) throws Exception {
        return importSources(sources,count->{});
    }

    synchronized int importSources(List<Source> sources,java.util.function.IntConsumer progress) throws Exception {
        synchronized (WRITE_LOCK) {
            checkWritable();
            List<JSONObject> assets=assets();
            int added=0;
            for(int start=0;start<sources.size();start+=VaultBatch.SIZE){
                List<Source> batch=sources.subList(start,Math.min(sources.size(),start+VaultBatch.SIZE));
                long addedAt=System.currentTimeMillis();
                List<VaultBatch.Result<JSONObject>> staged=VaultBatch.run(batch,source->storeAsset(source,addedAt));
                for(var entry:staged)if(entry.error()!=null)throw entry.error();
                for(var entry:staged)assets.add(entry.value());
                commit(new JSONArray(assets),Math.addExact(index.getLong("generation"),1));
                for(int i=0;i<batch.size();i++)batch.get(i).committedAsset=staged.get(i).value().getString("id");
                added+=batch.size();
                progress.accept(added);
            }
            return added;
        }
    }

    private JSONObject storeAsset(Source source,long addedAt)throws Exception{
        validateName(source.name);
        validateDirectory(source.directory);
        String assetId=UUID.randomUUID().toString();
        try(VaultThumbnails.Capture capture=VaultSources.isImage(source.name,null)
                &&!"ORPHAN".equals(source.status)?new VaultThumbnails.Capture():null){
            if(capture==null)return storeAsset(source,addedAt,assetId,source.primary);
            JSONObject asset=storeAsset(source,addedAt,assetId,()->{
                InputStream input=source.primary.open();
                return input==null?null:capture.from(input);
            });
            thumbnails.rememberImport(asset,capture);
            return asset;
        }
    }

    private JSONObject storeAsset(Source source,long addedAt,String assetId,Input image)throws Exception{
        JSONObject primary=storeObject(assetId,"primary",source.name,image);
        JSONObject xmp=source.xmp==null?null:storeObject(assetId,"xmp",source.xmpName,source.xmp);
        JSONObject asset=new JSONObject().put("id",assetId).put("name",source.name)
                .put("directory",source.directory).put("modified",source.modified).put("added",addedAt)
                .put("primary",primary).put("xmp",xmp==null?JSONObject.NULL:xmp).put("status",source.status);
        if(source.originalDirectory!=null)asset.put("originalDirectory",source.originalDirectory);
        if(xmp!=null&&source.xmpModified>0)xmp.put("modified",source.xmpModified);
        return asset;
    }

    synchronized Map<String,String> commitMoves(android.content.Context context,List<VaultMove.Entry> moves,
            Map<String,Exception> errors,java.util.function.BooleanSupplier stopped,java.util.function.IntConsumer prepared)throws Exception{
        synchronized(WRITE_LOCK){
            checkWritable();
            List<JSONObject> rows=assets();
            Map<String,JSONObject> prior=new HashMap<>();
            Map<String,List<JSONObject>> locations=new HashMap<>();
            for(JSONObject asset:rows){
                JSONArray movesForAsset=asset.optJSONArray("moveItems");
                if(movesForAsset!=null)for(int i=0;i<movesForAsset.length();i++)
                    prior.put(movesForAsset.getString(i),asset);
                locations.computeIfAbsent(VaultMove.location(asset),key->new ArrayList<>()).add(asset);
            }
            Map<String,List<VaultMove.Entry>> groups=new LinkedHashMap<>();
            for(VaultMove.Entry entry:moves)groups.computeIfAbsent(VaultMove.location(entry.source()),key->new ArrayList<>()).add(entry);
            var directoryIndexes=new java.util.concurrent.ConcurrentHashMap<Thread,VaultMove.DirectoryIndex>();
            List<String> locationsInOrder=new ArrayList<>(groups.keySet());
            long addedAt=System.currentTimeMillis();
            java.util.concurrent.atomic.AtomicInteger count=new java.util.concurrent.atomic.AtomicInteger();
            List<VaultBatch.Result<StagedMoves>> staged=VaultBatch.run(locationsInOrder,location-> {
                List<JSONObject> matches=locations.get(location);
                return stageMoves(context,groups.get(location),prior,
                        matches==null?new ArrayList<>():new ArrayList<>(matches),
                        directoryIndexes.computeIfAbsent(Thread.currentThread(),key->new VaultMove.DirectoryIndex()),
                        addedAt,stopped,()->{
                            synchronized(count){prepared.accept(count.incrementAndGet());}
                        });
            });
            Map<String,String> verified=new LinkedHashMap<>();
            boolean changed=false;
            for(var result:staged){
                if(result.error()!=null)throw result.error();
                StagedMoves group=result.value();
                rows.addAll(group.newAssets());
                errors.putAll(group.errors());
                verified.putAll(group.verified());
                changed|=group.changed();
            }
            if(changed)commit(new JSONArray(rows),Math.addExact(index.getLong("generation"),1));
            return verified;
        }
    }

    private record StagedMoves(List<JSONObject> newAssets,Map<String,String> verified,
                               Map<String,Exception> errors,boolean changed){}

    private StagedMoves stageMoves(android.content.Context context,List<VaultMove.Entry> entries,
            Map<String,JSONObject> prior,List<JSONObject> matches,VaultMove.DirectoryIndex directoryIndex,
            long addedAt,java.util.function.BooleanSupplier stopped,Runnable prepared){
        List<JSONObject> newAssets=new ArrayList<>();
        Map<String,String> verified=new LinkedHashMap<>();
        Map<String,Exception> errors=new LinkedHashMap<>();
        boolean changed=false;
        for(VaultMove.Entry entry:entries){
            if(stopped.getAsBoolean())break;
            try{
                JSONObject asset=prior.get(entry.id());
                if(asset==null){
                    asset=VaultMove.prepare(context,entry.source(),matches.isEmpty()?null:matches,directoryIndex);
                    if(asset==null){
                        asset=storeAsset(entry.source(),addedAt);
                        newAssets.add(asset);
                        matches.add(asset);
                    }
                    JSONArray moveItems=asset.optJSONArray("moveItems");
                    if(moveItems==null){moveItems=new JSONArray();asset.put("moveItems",moveItems);}
                    moveItems.put(entry.id());
                    changed=true;
                }
                verified.put(entry.id(),asset.getString("id"));
            }catch(Exception failure){errors.put(entry.id(),failure);}
            prepared.run();
        }
        return new StagedMoves(newAssets,verified,errors,changed);
    }

    synchronized String sealMoveSource(String scope,JSONObject source)throws Exception{
        requireOpen();
        return VaultCrypto.encode(sealRecord("move",scope,bytes(source)));
    }

    synchronized JSONObject openMoveSource(String scope,String proof)throws Exception{
        requireOpen();
        return json(openRecord("move",scope,Base64.getUrlDecoder().decode(proof)));
    }

    synchronized void update(String assetId, String name, JSONObject annotations) throws Exception {
        synchronized (WRITE_LOCK) {
            checkWritable();
            validateName(name);
            List<JSONObject> rows = assets();
            for (JSONObject row : rows) {
                if (!assetId.equals(row.getString("id"))) continue;
                if (annotations != null) {
                    if ("ORPHAN".equals(row.getString("status"))) throw new IOException("孤立 XMP 保留原始字节");
                    byte[] previous = xmp(row);
                    List<String> tags = new ArrayList<>();
                    JSONArray list = annotations.getJSONArray("tags");
                    for (int i = 0; i < list.length(); i++) tags.add(list.getString(i));
                    byte[] replacement = XmpCodec.writeForSync(previous, tags, annotations.getInt("rating"), annotations.getBoolean("favorite"));
                    row.put("xmp", storeObject(assetId, "xmp", SidecarManager.baseName(name) + ".xmp",
                            () -> new ByteArrayInputStream(replacement)).put("modified",System.currentTimeMillis()));
                    row.put("status", "LINKED").put("annotations", annotations);
                }
                row.put("name", name);
                commit(new JSONArray(rows), Math.addExact(index.getLong("generation"), 1));
                return;
            }
            throw new IOException("资产已变化，请刷新");
        }
    }

    synchronized void attachXmp(String assetId,String name,Input input,String orphanId) throws Exception {
        attachXmp(assetId,name,input,orphanId,0);
    }
    synchronized void attachXmp(String assetId,String name,Input input,String orphanId,long modified) throws Exception {
        synchronized(WRITE_LOCK){
            checkWritable();
            List<JSONObject> rows=assets();
            JSONObject target=null,orphan=null;
            for(JSONObject row:rows){
                if(assetId.equals(row.getString("id")))target=row;
                if(orphanId!=null&&orphanId.equals(row.getString("id")))orphan=row;
            }
            if(target==null||"ORPHAN".equals(target.getString("status"))||!target.isNull("xmp"))
                throw new IOException("资产已变化，无法补充 XMP");
            byte[] raw=null;
            try{
                if(orphanId!=null){
                    if(orphan==null||!"ORPHAN".equals(orphan.getString("status")))throw new IOException("孤立 XMP 已变化");
                    JSONObject ref=orphan.getJSONObject("primary");
                    if(ref.getLong("length")>XMP_LIMIT)throw new IOException("此 XMP 超出内部关联限制，可从原文件补充");
                    ByteArrayOutputStream decoded=new ByteArrayOutputStream();
                    readObject(orphanId,"primary",ref,decoded);
                    raw=decoded.toByteArray();
                    byte[] payload=raw;
                    input=()->new ByteArrayInputStream(payload);
                    name=orphan.getString("name");
                    modified=orphan.optLong("modified",0);
                }
                if(!VaultSources.isXmp(name)||input==null)throw new IOException("请选择 XMP 文件");
                JSONObject ref=storeObject(assetId,"xmp",name,input);
                if(modified>0)ref.put("modified",modified);
                target.put("xmp",ref).put("status","LINKED");
                if(orphan!=null)rows.remove(orphan);
                commit(new JSONArray(rows),Math.addExact(index.getLong("generation"),1));
            }finally{if(raw!=null)Arrays.fill(raw,(byte)0);}
        }
    }

    interface OriginalWriter { void restore(JSONObject asset)throws Exception; }
    void restoreAndRemove(String assetId,OriginalWriter writer)throws Exception{
        Exception failed=restoreAndRemove(Collections.singletonList(assetId),writer).get(assetId);
        if(failed!=null)throw failed;
    }

    synchronized Map<String,Exception> restoreAndRemove(List<String> ids,OriginalWriter writer)throws Exception{
        return restoreAndRemove(ids,asset->"",writer);
    }

    synchronized Map<String,Exception> restoreAndRemove(List<String> ids,java.util.function.Function<JSONObject,String> lane,
                                                        OriginalWriter writer)throws Exception{
        synchronized(WRITE_LOCK){
            checkWritable();
            List<JSONObject> rows=assets();
            Map<String,JSONObject> byId=new HashMap<>();
            for(JSONObject asset:rows)byId.put(asset.getString("id"),asset);
            Set<String> restored=new HashSet<>();
            Map<String,Exception> errors=new LinkedHashMap<>();
            Map<String,List<JSONObject>> groups=new LinkedHashMap<>();
            for(String id:new LinkedHashSet<>(ids)){
                JSONObject asset=byId.get(id);
                if(asset==null)errors.put(id,new IOException("保险箱资产已变化，请刷新"));
                else groups.computeIfAbsent(lane.apply(asset),key->new ArrayList<>()).add(asset);
            }
            for(var result:VaultBatch.run(new ArrayList<>(groups.values()),group->{
                Map<String,Exception> outcomes=new LinkedHashMap<>();
                for(JSONObject asset:group){
                    String id=asset.getString("id");
                    try{writer.restore(asset);outcomes.put(id,null);}
                    catch(Exception failure){outcomes.put(id,failure);}
                }
                return outcomes;
            })){
                if(result.error()!=null)throw result.error();
                result.value().forEach((id,error)->{
                    if(error==null)restored.add(id);else errors.put(id,error);
                });
            }
            if(!restored.isEmpty()){
                rows.removeIf(asset->restored.contains(asset.optString("id")));
                commit(new JSONArray(rows),Math.addExact(index.getLong("generation"),1));
            }
            return errors;
        }
    }

    synchronized byte[] xmp(JSONObject asset) throws Exception {
        if (asset.isNull("xmp")) return null;
        JSONObject ref = asset.getJSONObject("xmp");
        if (ref.getLong("length") > XMP_LIMIT) throw new IOException("XMP 可原样导出，但超出编辑大小限制");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        readObject(asset.getString("id"), "xmp", ref, bytes);
        return bytes.toByteArray();
    }

    void readObject(String assetId, String role, JSONObject ref, OutputStream target) throws Exception {
        requireOpen();
        String object = uuid(ref.getString("object"));
        byte[] key = VaultCrypto.decode(ref.getString("key"), 32);
        try (InputStream in = files.read(objectName(object))) {
            VaultCrypto.decrypt(in, target, key, objectScope(assetId, role, object), ref.getLong("length"), ref.getString("sha"));
        } finally { Arrays.fill(key, (byte) 0); }
    }

    private JSONObject storeObject(String assetId, String role, String name, Input source) throws Exception {
        validateName(name);
        String object = UUID.randomUUID().toString();
        byte[] key = VaultCrypto.random(32);
        try {
            VaultCrypto.Digest digest;
            try (InputStream in = source.open(); OutputStream out = files.create(objectName(object))) {
                if (in == null) throw new IOException("无法打开源文件");
                digest = VaultCrypto.encrypt(in, out, key, objectScope(assetId, role, object));
            }
            if (digest.length == 0 && !VaultSources.isXmp(name)) throw new IOException("源图片为空");
            JSONObject ref = new JSONObject().put("object", object).put("key", VaultCrypto.encode(key))
                    .put("name", name).put("length", digest.length).put("sha", digest.sha);
            readObject(assetId, role, ref, null);
            return ref;
        } finally { Arrays.fill(key, (byte) 0); }
    }

    private String objectScope(String assetId, String role, String object) {
        return id + "/v1/object/" + assetId + "/" + role + "/" + object;
    }

    private void commit(JSONArray assets, long generation) throws Exception {
        String token = String.format(Locale.ROOT, "%019d-%s", generation, UUID.randomUUID());
        JSONObject next = new JSONObject().put("version", 1).put("vaultId", id).put("generation", generation).put("assets", assets);
        byte[] sealed = sealRecord("manifest", token, bytes(next));
        if (sealed.length > INDEX_LIMIT) throw new IOException("保险箱索引超过此版本的大小限制");
        writeChecked(files, manifestName(token), sealed);
        writeChecked(files, commitName(token), sealRecord("commit", token, hash(sealed)));
        index = readCommit(token);
        committed = token;
    }

    synchronized Set<String> snapshotFiles() throws Exception {
        Set<String> names = new LinkedHashSet<>();
        for (JSONObject asset : assetsView()) {
            String assetId = asset.getString("id");
            JSONObject primary = asset.getJSONObject("primary");
            readObject(assetId, "primary", primary, null);
            names.add(objectName(primary.getString("object")));
            if (!asset.isNull("xmp")) {
                JSONObject xmp = asset.getJSONObject("xmp");
                readObject(assetId, "xmp", xmp, null);
                names.add(objectName(xmp.getString("object")));
            }
        }
        names.add(manifestName(committed));
        names.add(commitName(committed));
        names.add(HEADER);
        return names;
    }

    synchronized byte[] archiveProof(Set<String> files) throws Exception {
        requireOpen();
        List<String> names = new ArrayList<>(files);
        Collections.sort(names);
        return VaultCrypto.subkey(master, id + "/vaultpack/v1/" + committed + "/" + String.join("\n", names));
    }

    synchronized String health() throws Exception {
        int complete = 0, xmp = 0, absent = 0, unverified = 0, orphan = 0, damaged = 0;
        List<JSONObject> assets = assetsView();
        for (JSONObject asset : assets) {
            String state = asset.getString("status");
            if ("ORPHAN".equals(state)) orphan++;
            else if (!asset.isNull("xmp")) xmp++;
            else if ("ABSENT".equals(state)) absent++;
            else unverified++;
            try {
                readObject(asset.getString("id"), "primary", asset.getJSONObject("primary"), null);
                if (!asset.isNull("xmp")) readObject(asset.getString("id"), "xmp", asset.getJSONObject("xmp"), null);
                complete++;
            } catch (Exception invalid) { damaged++; }
        }
        return "完整资产 " + complete + " / " + assets.size() + "\n含 XMP " + xmp + " · 无 XMP " + absent
                + " · 未检查或跳过 " + unverified + " · 孤立 XMP " + orphan + "\n缺失或损坏 " + damaged
                + (fallback ? "\n最新索引未通过认证，已回退；当前仅可读取和导出。" : "");
    }

    private byte[] sealRecord(String role, String token, byte[] data) throws Exception {
        String scope = id + "/v1/" + role + "/" + token;
        byte[] key = VaultCrypto.subkey(master, scope);
        try { return VaultCrypto.seal(key, scope, data); }
        finally { Arrays.fill(key, (byte) 0); }
    }

    private byte[] openRecord(String role, String token, byte[] data) throws Exception {
        String scope = id + "/v1/" + role + "/" + token;
        byte[] key = VaultCrypto.subkey(master, scope);
        try { return VaultCrypto.open(key, scope, data); }
        finally { Arrays.fill(key, (byte) 0); }
    }

    private void requireOpen() throws IOException {
        if (closed) throw new IOException("保险箱已锁定");
    }

    @Override public synchronized void close() {
        closed = true;
        Arrays.fill(master, (byte) 0);
        index = null;
    }

    static String objectName(String id) { return "o-" + id + ".blob"; }
    private static String manifestName(String id) { return "m-" + id + ".bin"; }
    private static String commitName(String id) { return "c-" + id + ".bin"; }
    static boolean archiveName(String name) {
        return HEADER.equals(name) || name.matches("o-" + UUID_PATTERN + "\\.blob")
                || name.matches("[mc]-[0-9]{19}-" + UUID_PATTERN + "\\.bin");
    }

    private static String uuid(String value) throws IOException {
        if (!value.matches(UUID_PATTERN)) throw new IOException("保险箱标识无效");
        return value;
    }

    static void validateName(String name) throws IOException {
        if (name == null || name.trim().isEmpty() || name.equals(".") || name.equals("..")
                || name.getBytes(StandardCharsets.UTF_8).length > 255
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.chars().anyMatch(Character::isISOControl))
            throw new IOException("文件名无效");
    }

    private static void validateDirectory(String path) throws IOException {
        if (path.length() > 4096) throw new IOException("目录层级过长");
        if (!path.isEmpty()) for (String segment : path.split("/", -1)) validateName(segment);
    }

    static byte[] hash(byte[] value) throws Exception { return MessageDigest.getInstance("SHA-256").digest(value); }
    private static byte[] bytes(JSONObject data) { return data.toString().getBytes(StandardCharsets.UTF_8); }
    private static JSONObject json(byte[] data) throws JSONException { return new JSONObject(new String(data, StandardCharsets.UTF_8)); }
    private static byte[] read(VaultFiles files, String name, int max) throws Exception { return StorageAccess.bytes(files.read(name), max); }
    private static void writeChecked(VaultFiles files, String name, byte[] value) throws Exception {
        try (OutputStream out = files.create(name)) { out.write(value); }
        if (!MessageDigest.isEqual(value, read(files, name, value.length))) throw new IOException("存储读回校验失败");
    }
}
