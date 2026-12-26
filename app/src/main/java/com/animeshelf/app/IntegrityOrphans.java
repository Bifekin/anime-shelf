package com.animeshelf.app;

import android.content.Context;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;

import com.animeshelf.app.Integrity.Control;
import com.animeshelf.app.Integrity.Orphan;
import com.animeshelf.app.Integrity.Row;

import java.io.IOException;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Explicit single-folder inspection. Callers verify the scope before and after the
 * pass and commit provisional records only if this method completes normally. */
final class IntegrityOrphans {
    private IntegrityOrphans() {}

    static void inspect(Context context, Control control, Row anchor, boolean deep, Consumer<Orphan> found) {
        inspect(context,control,anchor,deep,key->true,found);
    }

    static void inspect(Context context, Control control, Row anchor, boolean deep, Predicate<String> wanted,
                        Consumer<Orphan> found) {
        control.check();
        if (anchor==null || anchor.busy() || anchor.offline() || anchor.folder().isEmpty())
            throw new IllegalStateException();
        try (var disk=new IntegrityDisk(context,control,id->false)) {
            disk.mode(deep,true);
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
                if (wanted.test(dir.locationKey(file))) found.accept(disk.orphan(dir,file,deep));
            }
            if (!original.equals(dir.stamp(image))) throw new IOException();
            dir.confirmOwners();
        } catch (OperationCanceledException | IntegrityScan.Invalid stop) {
            throw stop;
        } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException unavailable) {
            throw new IllegalStateException();
        }
    }
}
