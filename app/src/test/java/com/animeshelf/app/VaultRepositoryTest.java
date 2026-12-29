package com.animeshelf.app;

import com.animeshelf.app.security.VaultCrypto;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import org.json.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class VaultRepositoryTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private final char[] password = "correct horse vault password".toCharArray();
    private final String code = VaultRepository.newCode();
    private final byte[] xmp = "破损 XMP 也必须逐字节恢复".getBytes(StandardCharsets.UTF_8);

    private static VaultRepository.Source source(String name, byte[] image, byte[] xmp) {
        return new VaultRepository.Source(name, "原目录/相册", () -> new ByteArrayInputStream(image),
                xmp == null ? null : SidecarManager.baseName(name) + ".XMP",
                xmp == null ? null : () -> new ByteArrayInputStream(xmp), xmp == null ? "ABSENT" : "LINKED");
    }

    @Test public void importPersistsCompletedBatchesBeforeAProblemInTheNextBatch()throws Exception{
        File root=temporary.newFolder();
        List<VaultRepository.Source> sources=new ArrayList<>();
        for(int i=0;i<VaultBatch.SIZE;i++)sources.add(new VaultRepository.Source("asset-"+i+".xmp","",
                ()->new ByteArrayInputStream(new byte[]{1}),null,null,"ORPHAN"));
        sources.add(new VaultRepository.Source("broken.xmp","",()->{throw new IOException("源文件无法读取");},
                null,null,"ORPHAN"));
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(root),password,code)){
            assertThrows(IOException.class,()->vault.importSources(sources));
            assertEquals(VaultBatch.SIZE,vault.assets().size());
            assertNotNull(sources.get(0).committedAsset);
            assertNull(sources.get(VaultBatch.SIZE).committedAsset);
        }
        try(VaultRepository reopened=VaultRepository.open(new VaultFiles.Directory(root),password,false)){
            assertEquals(VaultBatch.SIZE,reopened.assets().size());
        }
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void cacheContainsOnlyEncryptedThumbnailsAndIsExcludedFromBackup()throws Exception{
        File root=temporary.newFolder();
        android.graphics.Bitmap original=android.graphics.Bitmap.createBitmap(32,24,android.graphics.Bitmap.Config.ARGB_8888);
        original.eraseColor(android.graphics.Color.BLUE);
        ByteArrayOutputStream png=new ByteArrayOutputStream();
        assertTrue(original.compress(android.graphics.Bitmap.CompressFormat.PNG,100,png));
        original.recycle();
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(root),password,code)){
            vault.importSources(List.of(source("cache.png",png.toByteArray(),null)));
            JSONObject asset=vault.assets().get(0);
            File thumbnail=new File(new File(root,".thumbs"),asset.getString("id")+".t");
            assertTrue(thumbnail.isFile());
            byte[] sealed=Files.readAllBytes(thumbnail.toPath());
            assertNull(android.graphics.BitmapFactory.decodeByteArray(sealed,0,sealed.length));
            android.graphics.Bitmap cached=vault.thumbnails.thumbnail(asset);
            assertNotNull(cached);
            assertEquals(32,cached.getWidth());
            cached.recycle();
            ByteArrayOutputStream backup=new ByteArrayOutputStream();
            VaultArchive.write(vault,backup);
            try(ZipInputStream zip=new ZipInputStream(new ByteArrayInputStream(backup.toByteArray()))){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                    assertFalse(entry.getName().startsWith(".thumbs"));
                    assertFalse(entry.getName().endsWith(".t"));
                }
            }
        }
    }

    @Test public void vaultGridSelectionUsesGalleryOverlayAndCountToggle() throws Exception {
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()),password,code);
             org.robolectric.android.controller.ActivityController<VaultActivity> controller =
                     org.robolectric.Robolectric.buildActivity(VaultActivity.class).setup()) {
            vault.importSources(Arrays.asList(source("one.jpg",new byte[]{1},null),source("two.jpg",new byte[]{2},null)));
            VaultActivity activity=controller.get();
            org.robolectric.util.ReflectionHelpers.setField(activity,"vault",vault);
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity,"refresh");
            androidx.recyclerview.widget.RecyclerView grid=org.robolectric.util.ReflectionHelpers.getField(activity,"grid");
            android.widget.TextView title=org.robolectric.util.ReflectionHelpers.getField(activity,"title");
            int measure=android.view.View.MeasureSpec.makeMeasureSpec(640,android.view.View.MeasureSpec.EXACTLY);
            grid.measure(measure,measure);
            grid.layout(0,0,640,640);

            MediaGroupHeader header=(MediaGroupHeader)grid.getChildAt(0);
            android.view.ViewGroup heading=(android.view.ViewGroup)header.getChildAt(0);
            assertTrue(((android.widget.TextView)heading.getChildAt(0)).getText().toString().matches("\\d{4}/\\d{2}/\\d{2}"));
            android.view.View first=grid.getChildAt(1);
            android.view.View second=grid.getChildAt(2);
            android.view.View check=first.findViewById(R.id.selectionOverlay);
            assertTrue(check instanceof SelectionOverlay);
            assertEquals(android.view.View.GONE,check.getVisibility());
            assertTrue(first.performLongClick());
            assertEquals("1 / 2 ▾",title.getText().toString());
            assertEquals(android.view.View.VISIBLE,check.getVisibility());
            android.widget.LinearLayout page=org.robolectric.util.ReflectionHelpers.getField(activity,"page");
            android.widget.LinearLayout bar=(android.widget.LinearLayout)page.getChildAt(0);
            bar.getChildAt(bar.getChildCount()-1).performClick();
            android.widget.PopupMenu menu=org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            android.view.SubMenu actions=menu.getMenu().getItem(1).getSubMenu();
            assertEquals("移出到普通图库",actions.getItem(0).getTitle());
            assertEquals("另存明文副本",actions.getItem(1).getTitle());
            assertEquals("立即锁定保险箱",menu.getMenu().getItem(3).getTitle());
            menu.dismiss();
            assertTrue(title.performClick());
            assertEquals("2 / 2 ▾",title.getText().toString());
            assertEquals(android.view.View.VISIBLE,second.findViewById(R.id.selectionOverlay).getVisibility());
            assertTrue(title.performClick());
            assertEquals("加密保险箱",title.getText().toString());
            assertEquals(android.view.View.GONE,check.getVisibility());
            assertFalse(title.isClickable());
            assertTrue(first.performLongClick());
            activity.onBackPressed();
            assertEquals("加密保险箱",title.getText().toString());
            assertFalse(title.isClickable());
        }
    }

    @Test public void importPreviewCanReachTheLastFileWithoutChangingTheBatch() {
        try(org.robolectric.android.controller.ActivityController<VaultActivity> controller =
                    org.robolectric.Robolectric.buildActivity(VaultActivity.class).setup()) {
            VaultActivity activity=controller.get();
            List<VaultRepository.Source> sources=new ArrayList<>();
            for(int i=1;i<=81;i++)sources.add(source("file"+i+".jpg",new byte[]{1},null));
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity,"showImportPreview",
                    org.robolectric.util.ReflectionHelpers.ClassParameter.from(List.class,sources),
                    org.robolectric.util.ReflectionHelpers.ClassParameter.from(int.class,81),
                    org.robolectric.util.ReflectionHelpers.ClassParameter.from(boolean.class,true));
            android.app.AlertDialog preview=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            android.view.View root=preview.getWindow().getDecorView();
            android.view.View next=SettingsLayoutTest.text(root,"下一页");
            android.view.View previous=SettingsLayoutTest.text(root,"上一页");
            assertNotNull(SettingsLayoutTest.text(root,"第 1 / 3 页"));
            assertFalse(previous.isEnabled());
            next.performClick();
            next.performClick();
            assertNotNull(SettingsLayoutTest.text(root,"第 3 / 3 页"));
            assertNotNull(SettingsLayoutTest.text(root,"原目录/相册/file81.jpg · 无 XMP"));
            assertFalse(next.isEnabled());
            assertEquals("移入保险箱",preview.getButton(-1).getText().toString());
            previous.performClick();
            assertNotNull(SettingsLayoutTest.text(root,"第 2 / 3 页"));
        }
    }

    @Test public void lockedVaultUsesAnchoredRecoverySubmenuAndExplanations() {
        try(org.robolectric.android.controller.ActivityController<VaultActivity> controller =
                    org.robolectric.Robolectric.buildActivity(VaultActivity.class).setup()) {
            VaultActivity activity=controller.get();
            android.widget.LinearLayout page=org.robolectric.util.ReflectionHelpers.getField(activity,"page");
            android.view.View more=((android.widget.LinearLayout)page.getChildAt(0)).getChildAt(2);
            more.performClick();
            android.widget.PopupWindow menu=latestVaultMenu();
            android.view.View recovery=SettingsLayoutTest.text(menu.getContentView(),"恢复保险箱");
            assertNotNull(recovery);
            android.app.Dialog before=org.robolectric.shadows.ShadowDialog.getLatestDialog();
            recovery.performClick();
            assertSame(before,org.robolectric.shadows.ShadowDialog.getLatestDialog());
            android.widget.PopupWindow submenu=latestVaultMenu();
            assertNotSame(menu,submenu);
            assertTrue(menu.isShowing());
            assertNotNull(SettingsLayoutTest.text(submenu.getContentView(),"打开已有保险箱文件夹"));
            SettingsLayoutTest.text(submenu.getContentView(),"从保险箱备份恢复").performClick();
            assertFalse(menu.isShowing());
            android.app.AlertDialog restore=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("选择备份文件",restore.getButton(-1).getText().toString());
            assertEquals("取消",restore.getButton(-2).getText().toString());
            restore.dismiss();
            more.performClick();
            SettingsLayoutTest.text(latestVaultMenu().getContentView(),"创建加密保险箱").performClick();
            android.app.AlertDialog create=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("选择空文件夹",create.getButton(-1).getText().toString());
        }
    }

    private static android.widget.PopupWindow latestVaultMenu(){
        return org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).getLatestPopupWindow();
    }

    @Test public void vaultSearchAndSortUseFilenameOriginalTimeAndPlainSize()throws Exception{
        VaultRepository.Source ten=source("Photo10.jpg",new byte[]{1},xmp);
        VaultRepository.Source two=source("photo2.jpg",new byte[]{1,2,3},null);
        VaultRepository.Source other=source("other.jpg",new byte[]{1,2},null);
        ten.modified=200;two.modified=100;
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()),password,code)){
            vault.importSources(Arrays.asList(ten,two,other));
            List<JSONObject> assets=vault.assets();
            assertEquals("photo2.jpg",VaultActivity.filterAndSort(assets,"PHOTO","name",true).get(0).getString("name"));
            assertEquals(2,VaultActivity.filterAndSort(assets,"PHOTO","name",true).size());
            assertEquals("Photo10.jpg",VaultActivity.filterAndSort(assets,"","modified",false).get(0).getString("name"));
            assertEquals("other.jpg",VaultActivity.filterAndSort(assets,"","modified",true).get(2).getString("name"));
            assertEquals("photo2.jpg",VaultActivity.filterAndSort(assets,"","size",false).get(0).getString("name"));
        }
    }

    @Test public void backupExplanationOpensAWriteableFolderPicker() {
        try(org.robolectric.android.controller.ActivityController<VaultActivity> controller =
                    org.robolectric.Robolectric.buildActivity(VaultActivity.class).setup()) {
            VaultActivity activity=controller.get();
            org.robolectric.util.ReflectionHelpers.callInstanceMethod(activity,"askBackup");
            android.app.AlertDialog backup=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("选择备份目录",backup.getButton(-1).getText().toString());
            backup.getButton(-1).performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            android.content.Intent picker=org.robolectric.Shadows.shadowOf(activity).getNextStartedActivity();
            assertNotNull(picker);
            assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT_TREE,picker.getAction());
            assertTrue((picker.getFlags()&android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0);
        }
    }

    @Test @Config(shadows=TrashDeletionTest.PermissionEnvironment.class)
    public void movingOutRecreatesMissingOriginalDirectoryOnlyWithUnifiedAccess() throws Exception {
        File root=temporary.newFolder().getCanonicalFile();
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageDirectory(root.toPath());
        android.content.Context context=org.robolectric.RuntimeEnvironment.getApplication();
        File folder=new File(root,"Pictures/Removed/Album");
        byte[] image={1,2,3};
        long imageTime=1_730_000_000_000L,xmpTime=imageTime+2000;
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()),password,code)) {
            VaultRepository.Source original=source("restore.jpg",image,xmp);
            original.originalDirectory="primary:Pictures/Removed/Album";
            original.modified=imageTime;
            original.xmpModified=xmpTime;
            vault.importSources(Collections.singletonList(original));
            String id=vault.assets().get(0).getString("id");
            TrashDeletionTest.PermissionEnvironment.allowed=false;
            assertThrows(IOException.class,()->vault.restoreAndRemove(id,row->VaultOriginal.restore(context,vault,row,null)));
            assertFalse(folder.exists());
            assertEquals(1,vault.assets().size());
            TrashDeletionTest.PermissionEnvironment.allowed=true;
            vault.restoreAndRemove(id,row->VaultOriginal.restore(context,vault,row,null));
            File restored=new File(folder,"restore.jpg"),sidecar=new File(folder,"restore.XMP");
            assertArrayEquals(image,Files.readAllBytes(restored.toPath()));
            assertArrayEquals(xmp,Files.readAllBytes(sidecar.toPath()));
            assertEquals(imageTime,restored.lastModified());
            assertEquals(xmpTime,sidecar.lastModified());
            assertTrue(vault.assets().isEmpty());
        }finally{TrashDeletionTest.PermissionEnvironment.allowed=false;}
    }

    @Test public void folderPairingRecognizesFullFilenameXmp() throws Exception {
        VaultSources.Row image=new VaultSources.Row("one.jpg","",()->new ByteArrayInputStream(new byte[]{1}),10,"ABSENT");
        VaultSources.Row sidecar=new VaultSources.Row("one.jpg.xmp","",()->new ByteArrayInputStream(xmp),20,"ORPHAN");
        VaultSources.Candidate candidate=new VaultSources.Candidate(sidecar.name,sidecar.input);
        VaultSources.Review review=new VaultSources.Review();
        VaultSources.pair(Collections.singletonList(image),Collections.singletonMap(candidate,sidecar),review);
        assertEquals(1,review.sources().size());
        assertEquals(sidecar.name,review.sources().get(0).xmpName);
        assertFalse(image.decisionRequired);
    }

    @Test public void passwordAndCodeRecoverOriginalPairWithoutAppState() throws Exception {
        File directory = temporary.newFolder();
        byte[] image = VaultCrypto.random(VaultCrypto.CHUNK * 2 + 19);
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(directory), password, code)) {
            assertEquals(3, vault.importSources(Arrays.asList(source("原始.CR3", image, xmp), source("无XMP.jpg", new byte[]{3}, null),
                    source("空XMP.jpg", new byte[]{4}, new byte[0]))));
        }
        try(var paths=Files.walk(directory.toPath())){
            for(var path:paths.filter(Files::isRegularFile).toList()){
                String name=path.getFileName().toString();
                assertFalse(name.contains("原始")||name.contains("相册")||name.endsWith(".xmp"));
                String bytes=new String(Files.readAllBytes(path),StandardCharsets.UTF_8);
                assertFalse(bytes.contains("原始"));
                assertFalse(bytes.contains(code));
            }
        }
        try (VaultRepository restored = VaultRepository.open(new VaultFiles.Directory(directory), code.toCharArray(), true)) {
            JSONObject asset = restored.assets().get(0);
            ByteArrayOutputStream decoded = new ByteArrayOutputStream();
            restored.readObject(asset.getString("id"), "primary", asset.getJSONObject("primary"), decoded);
            assertArrayEquals(image, decoded.toByteArray());
            assertArrayEquals(xmp, restored.xmp(asset));
            assertTrue(restored.assets().get(1).isNull("xmp"));
            assertArrayEquals(new byte[0],restored.xmp(restored.assets().get(2)));
        }
        try (VaultRepository restored = VaultRepository.open(new VaultFiles.Directory(directory), password, false)) {
            assertEquals(3, restored.assets().size());
        }
        assertThrows(Exception.class, () -> VaultRepository.open(new VaultFiles.Directory(directory), VaultRepository.newCode().toCharArray(), true));
    }

    @Test public void xmpFailureLeavesNoPartialAssetAndNeverTouchesSources() throws Exception {
        File directory = temporary.newFolder();
        File image = temporary.newFile();
        byte[] bytes = {7, 8, 9};
        Files.write(image.toPath(), bytes);
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(directory), password, code)) {
            VaultRepository.Source broken = new VaultRepository.Source("a.jpg", "", () -> new FileInputStream(image),
                    "a.xmp", () -> { throw new IOException("injected XMP read failure"); }, "LINKED");
            assertThrows(IOException.class, () -> vault.importSources(Collections.singletonList(broken)));
            assertTrue(vault.assets().isEmpty());
        }
        assertArrayEquals(bytes, Files.readAllBytes(image.toPath()));
        try (VaultRepository reopened = VaultRepository.open(new VaultFiles.Directory(directory), code.toCharArray(), true)) {
            assertTrue(reopened.assets().isEmpty());
        }
    }

    @Test public void interruptedCommitFallsBackAndMakesSnapshotReadOnly() throws Exception {
        File directory = temporary.newFolder();
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(directory), password, code)) {
            vault.importSources(Collections.singletonList(source("first.jpg", new byte[]{1}, null)));
            vault.importSources(Collections.singletonList(source("second.jpg", new byte[]{2}, xmp)));
        }
        File[] commits = directory.listFiles((parent, name) -> name.startsWith("c-"));
        Arrays.sort(commits, Comparator.comparing(File::getName));
        Files.write(commits[commits.length-1].toPath(), new byte[]{1,2});
        try (VaultRepository reopened = VaultRepository.open(new VaultFiles.Directory(directory), code.toCharArray(), true)) {
            assertTrue(reopened.fallback());
            assertEquals("first.jpg", reopened.assets().get(0).getString("name"));
            assertThrows(IOException.class, () -> reopened.importSources(Collections.singletonList(source("a.jpg", new byte[]{1}, null))));
        }
    }

    @Test public void swappedTruncatedAndAppendedObjectsCannotBeVerified() throws Exception {
        File directory = temporary.newFolder();
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(directory), password, code)) {
            vault.importSources(Collections.singletonList(source("a.jpg", VaultCrypto.random(200), xmp)));
            JSONObject asset = vault.assets().get(0), primary = asset.getJSONObject("primary"), sidecar = asset.getJSONObject("xmp");
            File image = new File(directory, VaultRepository.objectName(primary.getString("object")));
            byte[] original = Files.readAllBytes(image.toPath());
            File other = new File(directory, VaultRepository.objectName(sidecar.getString("object")));
            for (byte[] invalid : new byte[][]{Files.readAllBytes(other.toPath()), Arrays.copyOf(original, original.length-1),
                    Arrays.copyOf(original, original.length+1)}) {
                Files.write(image.toPath(), invalid);
                assertThrows(Exception.class, vault::snapshotFiles);
            }
            Files.write(image.toPath(), original);
            assertTrue(vault.health().contains("完整资产 1 / 1"));
        }
    }

    @Test public void encryptedArchiveRequiresAuthenticatedFooterAndRestoresToEmptyDirectory() throws Exception {
        File directory = temporary.newFolder(), target = temporary.newFolder(), cache = temporary.newFolder();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(directory), password, code)) {
            vault.importSources(Collections.singletonList(source("a.NEF", new byte[]{1,2,3}, xmp)));
            VaultArchive.write(vault, bytes);
            VaultArchive.verify(cache, new ByteArrayInputStream(bytes.toByteArray()), vault);
        }
        try (VaultArchive archive = VaultArchive.read(cache, new ByteArrayInputStream(bytes.toByteArray()), code.toCharArray(), true)) {
            archive.restore(new VaultFiles.Directory(target), code.toCharArray(), true);
            assertThrows(IOException.class, () -> archive.restore(new VaultFiles.Directory(target), code.toCharArray(), true));
        }
        try (VaultRepository restored = VaultRepository.open(new VaultFiles.Directory(target), code.toCharArray(), true)) {
            assertArrayEquals(xmp, restored.xmp(restored.assets().get(0)));
        }
        ByteArrayOutputStream incomplete = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()));
             ZipOutputStream out = new ZipOutputStream(incomplete)) {
            for (ZipEntry entry; (entry=in.getNextEntry())!=null; ) {
                if (entry.getName().equals("vaultpack.footer")) break;
                out.putNextEntry(new ZipEntry(entry.getName()));
                VaultArchive.transfer(in, out, Long.MAX_VALUE);
                out.closeEntry();
            }
        }
        assertThrows(IOException.class, () -> VaultArchive.read(cache, new ByteArrayInputStream(incomplete.toByteArray()), code.toCharArray(), true));
        assertEquals(0, Objects.requireNonNull(cache.list()).length);
    }

    @Test public void unreadableLabelsPreventVaultAnnotationCommitButNotRename() throws Exception {
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()), password, code)) {
            byte[] raw = XmpTagExtensionsTest.packet(XmpStructuredTagTest.UNKNOWN);
            vault.importSources(List.of(source("resource.jpg", new byte[]{1}, raw)));
            String id = vault.assets().get(0).getString("id");
            JSONObject data = new JSONObject().put("tags", new JSONArray()).put("rating", 4).put("favorite", true);
            assertThrows(XmpCodec.IncompleteTags.class, () -> vault.update(id, "edited.jpg", data));
            assertEquals("resource.jpg", vault.assets().get(0).getString("name"));
            vault.update(id, "renamed.jpg", null);
            assertEquals("renamed.jpg", vault.assets().get(0).getString("name"));
            assertArrayEquals(raw, vault.xmp(vault.assets().get(0)));
        }
    }

    @Test public void qualifiedTagSurvivesVaultUpdateAndUnsafeChangeLeavesStoredObjectUntouched() throws Exception {
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()), password, code)) {
            byte[] original = XmpTagExtensionsTest.packet(XmpTagExtensionsTest.SKY);
            vault.importSources(List.of(source("test.jpg", new byte[]{1}, original)));
            String id = vault.assets().get(0).getString("id");
            JSONObject data = new JSONObject().put("tags", new JSONArray(List.of("sky")))
                    .put("rating", 4).put("favorite", true);
            vault.update(id, "test.jpg", data);
            byte[] saved = vault.xmp(vault.assets().get(0));
            assertTrue(XmpCodec.preservesExtensions(original, saved));
            assertEquals(Integer.valueOf(4), XmpCodec.read(saved).rating);
            assertThrows(IOException.class, () -> vault.update(id, "renamed.jpg", data.put("tags", new JSONArray())));
            assertArrayEquals(saved, vault.xmp(vault.assets().get(0)));
            assertEquals("test.jpg", vault.assets().get(0).getString("name"));
        }
    }

    @Test public void editsCreateNewSidecarObjectWhileRenameAlonePreservesRawBytes() throws Exception {
        try (VaultRepository vault = VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()), password, code)) {
            vault.importSources(Collections.singletonList(source("a.jpg", new byte[]{1}, null)));
            String id = vault.assets().get(0).getString("id");
            JSONObject annotation = new JSONObject().put("tags", new JSONArray(Collections.singletonList("私密标签")))
                    .put("rating", 4).put("favorite", true);
            vault.update(id, "a.jpg", annotation);
            JSONObject first = vault.assets().get(0);
            byte[] before = vault.xmp(first);
            vault.update(id, "b.jpg", null);
            JSONObject renamed = vault.assets().get(0);
            assertArrayEquals(before, vault.xmp(renamed));
            assertEquals(first.getJSONObject("xmp").getString("object"), renamed.getJSONObject("xmp").getString("object"));
            vault.update(id, "b.jpg", annotation.put("rating", 2));
            JSONObject edited = vault.assets().get(0);
            assertEquals(Integer.valueOf(2), XmpCodec.read(vault.xmp(edited)).rating);
            assertNotEquals(renamed.getJSONObject("xmp").getString("object"), edited.getJSONObject("xmp").getString("object"));
        }
    }

    @Test public void caseAndSharedStemConflictsRequireExplicitDecisionAndPreserveOrphan() throws Exception {
        VaultSources.Row jpeg = new VaultSources.Row("A.jpg", "", () -> null, 0, "ABSENT");
        VaultSources.Row raw = new VaultSources.Row("A.CR3", "", () -> null, 0, "ABSENT");
        VaultSources.Candidate xmp = new VaultSources.Candidate("A.XMP", () -> null);
        VaultSources.Row standalone = new VaultSources.Row("A.XMP", "", () -> null, 0, "ORPHAN");
        VaultSources.Review review = new VaultSources.Review();
        VaultSources.pair(Arrays.asList(jpeg, raw), Collections.singletonMap(xmp, standalone), review);
        assertTrue(jpeg.decisionRequired && raw.decisionRequired);
        assertThrows(IOException.class, review::sources);
        jpeg.decisionRequired = false;
        raw.decisionRequired = false;
        assertEquals(3, review.sources().size());
        raw.selected = xmp;
        assertEquals(2, review.sources().size());
        jpeg.selected = xmp;
        assertThrows(IOException.class, review::sources);
    }

    @Test public void linkingAnOrphanMovesTheRelationshipWithoutChangingItsBytes() throws Exception {
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(temporary.newFolder()),password,code)){
            VaultRepository.Source standalone=new VaultRepository.Source("a.xmp","",
                    ()->new ByteArrayInputStream(xmp),null,null,"ORPHAN");
            vault.importSources(Arrays.asList(source("a.jpg",new byte[]{1},null),standalone));
            List<JSONObject> initial=vault.assets();
            vault.attachXmp(initial.get(0).getString("id"),null,null,initial.get(1).getString("id"));
            assertEquals(1,vault.assets().size());
            assertArrayEquals(xmp,vault.xmp(vault.assets().get(0)));
            assertThrows(IOException.class,()->vault.attachXmp(initial.get(0).getString("id"),"a.xmp",
                    ()->new ByteArrayInputStream(new byte[]{2}),null));
        }
    }

    @Test public void rejectsAppSpecificVaultRootsAndShowsSecureSetup() throws Exception {
        android.content.Context context=org.robolectric.RuntimeEnvironment.getApplication();
        assertThrows(IOException.class,()->VaultFiles.tree(context,android.net.Uri.parse(
                "content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fdata%2Fcom.animeshelf")));
        assertThrows(IOException.class,()->VaultFiles.tree(context,android.net.Uri.parse(
                "content://cloud.provider/tree/primary%3ADocuments")));
        assertTrue(VaultFiles.tree(context,android.net.Uri.parse(
                "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FVault")) instanceof VaultFiles.Saf);
        try(org.robolectric.android.controller.ActivityController<VaultActivity> activity=
                org.robolectric.Robolectric.buildActivity(VaultActivity.class).setup()){
            assertNotEquals(0,activity.get().getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    @Test public void cancelProtectionRestoresOriginalTimesAndNeverOverwritesConflicts()throws Exception{
        File directory=temporary.newFolder(),original=temporary.newFolder();
        File sourceFile=new File(original,"image.jpg");
        byte[] image={4,8,2};
        Files.write(sourceFile.toPath(),image);
        long imageTime=1701234567123L,xmpTime=1701234568987L;
        assertTrue(sourceFile.setLastModified(imageTime));
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(directory),password,code)){
            VaultRepository.Source source=new VaultRepository.Source("image.jpg","Album",
                    ()->new FileInputStream(sourceFile),"image.xmp",()->new ByteArrayInputStream(xmp),"LINKED");
            source.modified=imageTime;
            source.xmpModified=xmpTime;
            source.originalDirectory="primary:Pictures/Album";
            vault.importSources(Collections.singletonList(source));
            assertEquals(imageTime,sourceFile.lastModified());
            JSONObject asset=vault.assets().get(0);
            assertEquals(source.originalDirectory,asset.getString("originalDirectory"));
            String id=asset.getString("id");
            File xmpFile=new File(original,"image.xmp");
            Files.write(xmpFile.toPath(),new byte[]{7});
            assertThrows(IOException.class,()->vault.restoreAndRemove(id,row->VaultOriginal.restorePair(vault,row,original)));
            assertArrayEquals(new byte[]{7},Files.readAllBytes(xmpFile.toPath()));
            assertEquals(1,vault.assets().size());
            assertTrue(xmpFile.delete());
            assertTrue(sourceFile.delete());
            vault.restoreAndRemove(id,row->VaultOriginal.restorePair(vault,row,original));
            assertArrayEquals(image,Files.readAllBytes(sourceFile.toPath()));
            assertArrayEquals(xmp,Files.readAllBytes(xmpFile.toPath()));
            assertEquals(imageTime,sourceFile.lastModified());
            assertEquals(xmpTime,xmpFile.lastModified());
            assertTrue(vault.assets().isEmpty());
        }
    }

    @Test public void movingHidesGalleryRecordOnlyAfterVerifiedPairIsCommitted()throws Exception{
        TrashDeletionTest fixture=new TrashDeletionTest();
        fixture.setup();
        android.content.Context context=fixture.context;
        AppDatabase db=fixture.db;
        File original=temporary.newFolder().getCanonicalFile();
        File image=new File(original,"move.jpg"),sidecar=new File(original,"move.xmp");
        byte[] imageBytes={8,4,2};
        Files.write(image.toPath(),imageBytes);
        Files.write(sidecar.toPath(),xmp);
        assertTrue(image.setLastModified(1701234567000L));
        assertTrue(sidecar.setLastModified(1701234569000L));
        Models.MediaItem item=new Models.MediaItem();
        item.uri=android.net.Uri.fromFile(image).toString();item.path=image.getPath();
        item.name=image.getName();item.mime="image/jpeg";item.relativePath="Pictures/Test/";item.volume="primary";
        item.dateModified=image.lastModified();item.size=image.length();
        long id=db.upsertMedia(item);
        VaultRepository.Source source=new VaultRepository.Source(item.name,"Pictures/Test",
                ()->new FileInputStream(image),sidecar.getName(),()->new FileInputStream(sidecar),"LINKED");
        source.originalDirectory="primary:Pictures/Test";source.localOriginal=image;source.galleryUri=item.uri;
        source.modified=image.lastModified();source.xmpModified=sidecar.lastModified();
        File vaultDir=temporary.newFolder();
        try(VaultRepository vault=VaultRepository.create(new VaultFiles.Directory(vaultDir),password,code)){
            db.setRating(id,3);
            assertThrows(IOException.class,()->VaultMove.move(context,vault,source));
            assertTrue(vault.assets().isEmpty());assertTrue(image.isFile());assertTrue(sidecar.isFile());
            db.getWritableDatabase().delete("sidecar_jobs","media_id=?",new String[]{""+id});
            vault.importSources(Collections.singletonList(source));
            JSONObject copy=vault.assets().get(0);
            String object=copy.getJSONObject("primary").getString("object");
            File vaultObject=new File(vaultDir,VaultRepository.objectName(object));
            byte[] sealed=Files.readAllBytes(vaultObject.toPath());
            Files.write(vaultObject.toPath(),new byte[]{5,6});
            assertThrows(Exception.class,()->VaultMove.move(context,vault,source));
            assertTrue(image.isFile());assertTrue(sidecar.isFile());assertNotNull(db.getMedia(id));
            Files.write(vaultObject.toPath(),sealed);
            VaultMove.move(context,vault,source);
            assertFalse(image.exists());assertFalse(sidecar.exists());assertNull(db.getMedia(id));
            assertEquals(1,vault.assets().size());
            JSONObject asset=vault.assets().get(0);
            assertEquals(source.modified,asset.getLong("modified"));
            vault.restoreAndRemove(asset.getString("id"),row->VaultOriginal.restorePair(vault,row,original));
            assertArrayEquals(imageBytes,Files.readAllBytes(image.toPath()));
            assertArrayEquals(xmp,Files.readAllBytes(sidecar.toPath()));
            assertEquals(source.modified,image.lastModified());assertEquals(source.xmpModified,sidecar.lastModified());
        }
    }

    @Test public void recoveryCodeIsCopiedInFullAndMarkedSensitive(){
        android.content.Context context=org.robolectric.RuntimeEnvironment.getApplication();
        VaultActivity.copyRecoveryCode(context,code);
        android.content.ClipboardManager clipboard=context.getSystemService(android.content.ClipboardManager.class);
        android.content.ClipData clip=clipboard.getPrimaryClip();
        assertEquals(code,clip.getItemAt(0).getText().toString());
        assertTrue(clip.getDescription().getExtras().getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE));
    }
}
