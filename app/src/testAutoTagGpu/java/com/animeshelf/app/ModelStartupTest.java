package com.animeshelf.app;

import android.content.pm.PackageManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {29, 34, 35})
public class ModelStartupTest {
    @Test public void periodicMaintenanceInitializesOnDemandWithoutDisablingOtherStartupComponents() {
        var app=RuntimeEnvironment.getApplication();
        assertTrue(app instanceof androidx.work.Configuration.Provider);
        var provider=app.getPackageManager().resolveContentProvider(
                app.getPackageName()+".androidx-startup",PackageManager.GET_META_DATA);
        assertNotNull(provider);
        assertNotNull(provider.metaData);
        assertFalse(provider.metaData.containsKey("androidx.work.WorkManagerInitializer"));
        assertTrue(provider.metaData.containsKey("androidx.profileinstaller.ProfileInstallerInitializer"));
    }

    @Test public void localMediaDoesNotNeedOnnxTelemetryAtProcessStart() throws Exception {
        var app = RuntimeEnvironment.getApplication();
        var pm = app.getPackageManager();
        var name = app.getPackageName();
        var providers = pm.getPackageInfo(name, PackageManager.GET_PROVIDERS).providers;
        assertNotNull(providers);
        assertNotNull(pm.resolveContentProvider(name + ".share", 0));
        for (var provider : providers)
            assertNotEquals("ai.onnxruntime.TelemetryInitializer", provider.name);
        // The runtime must still be packaged for the actual model entry points.
        assertNotNull(Class.forName("ai.onnxruntime.OrtEnvironment", false, app.getClassLoader()));
    }
}
