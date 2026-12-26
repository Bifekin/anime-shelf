package com.animeshelf.app;

import android.content.Context;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Orphan;
import com.animeshelf.app.Integrity.Row;

import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Explicit single-folder inspection. Callers verify the scope before and after the
 * pass and commit provisional records only if this method completes normally. */
final class IntegrityOrphans {
    private static final int MAX_CANDIDATES=8192;

    static final class Stats {
        long reads,bytes;
    }

    static final class Limit extends IllegalStateException {
        Limit(String reason) { super(reason); }
    }

    private IntegrityOrphans() {}

    static void inspect(Context context, Control control, Row anchor, boolean deep, Consumer<Orphan> found) {
        inspect(context,control,anchor,deep,key->true,found);
    }

    static void inspect(Context context, Control control, Row anchor, boolean deep, Predicate<String> wanted,
                        Consumer<Orphan> found) {
        inspect(context,control,anchor,deep,wanted,found,null);
    }

    static void inspect(Context context, Control control, Row anchor, boolean deep, Predicate<String> wanted,
                        Consumer<Orphan> found, Stats stats) {
        control.check();
        if (anchor==null || anchor.busy() || anchor.offline() || anchor.folder().isEmpty())
            throw new IllegalStateException();
        var disk=new IntegrityDisk(context,control,id->false);
        try (disk) {
            disk.mode(deep,stats==null);
            var dir=new IntegrityDirectory(context,control,anchor,id->false);
            if (dir.location.uri!=null) {
                var uri=dir.location.uri;
                String id=DocumentsContract.getDocumentId(uri);
                if (!FolderRules.STORAGE_PROVIDER.equals(uri.getAuthority())
                        || !new ScanFolder(anchor.volume(),anchor.folder()).equals(ScanFolder.fromDocument(id)))
                    throw new IOException();
            }
            var image=dir.original(anchor);
            if (image==null) throw new IOException();
            var original=dir.stamp(image);
            if (!IntegrityDisk.sourceMatches(anchor,original)) throw new IOException();
            // Establish the full candidate budget before opening any XML. Reaching
            // this cap must not discard unrelated media findings.
            var candidates=new ArrayList<IntegrityDirectory.Entry>();
            for (var file:dir.entries()) {
                control.check();
                String name=file.name;
                if (!name.regionMatches(true,name.length()-4,".xmp",0,4) || name.startsWith(".")) continue;
                if (file.ambiguous) throw new IOException();
                if (file.owners!=0 || file.restricted) continue;
                String stem=SidecarManager.baseName(name);
                // A second extension may indicate a legacy full-name sidecar even
                // when an unsupported or no-longer-mounted original is absent.
                if (stem.isEmpty() || stem.indexOf('.')>=0) continue;
                if (!wanted.test(dir.locationKey(file))) continue;
                if (candidates.size()>=MAX_CANDIDATES)
                    throw new Limit("疑似未配对候选超过 8,192 份上限");
                candidates.add(file);
            }
            var stamps=new ArrayList<RestoreSidecars.Stamp>(candidates.size());
            for (var file:candidates) {
                control.check();
                stamps.add(dir.stamp(file));
            }
            for (int i=0;i<candidates.size();i++) {
                control.check();
                found.accept(disk.orphan(dir,candidates.get(i),stamps.get(i),deep));
            }
            // A same-name replacement of an earlier file need not change the
            // directory clock. Revalidate the short-lived evidence before publishing.
            if (dir.location.file!=null) {
                for (int i=0;i<candidates.size();i++) {
                    control.check();
                    if (!stamps.get(i).equals(dir.stamp(candidates.get(i)))) throw new IOException();
                }
            }
            if (!original.equals(dir.stamp(image))) throw new IOException();
            dir.confirmOwners();
        } catch (OperationCanceledException | IntegrityScan.Invalid stop) {
            throw stop;
        } catch (IntegrityDirectory.Limit e) {
            throw new Limit("目录超过完整枚举上限，未配对检查未完成");
        } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException unavailable) {
            throw new IllegalStateException();
        } finally {
            if (stats!=null) {
                stats.reads+=disk.reads();
                stats.bytes+=disk.bytes();
            }
        }
    }
}
