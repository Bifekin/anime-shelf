package com.animeshelf.app.security;

import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.animeshelf.app.VaultRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.UUID;
import java.util.function.Consumer;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

/** Optional per-install shortcut. This slot is never written to the external vault or backup. */
public final class VaultDeviceKey {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String SLOT = "deviceSlot";

    public static boolean configured(Activity activity, Uri tree) {
        try { return tree.toString().equals(slot(activity).getString("tree")); }
        catch (Exception unavailable) { return false; }
    }

    private static JSONObject slot(Activity activity) throws Exception {
        return new JSONObject(activity.getSharedPreferences("vault", 0).getString(SLOT, "{}"));
    }

    private static KeyStore keyStore() throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE);
        store.load(null);
        return store;
    }

    public static void enroll(Activity activity, Uri tree, VaultRepository vault, Consumer<String> result) throws Exception {
        BiometricManager manager = activity.getSystemService(BiometricManager.class);
        int available = Build.VERSION.SDK_INT >= 30
                ? manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                : manager.canAuthenticate();
        if (available != BiometricManager.BIOMETRIC_SUCCESS)
            throw new IOException("此设备没有可用的强生物识别，仍可使用恢复密码或恢复码");
        String alias = "animeshelf-vault-" + UUID.randomUUID();
        String previous = slot(activity).optString("alias");
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true);
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        else spec.setUserAuthenticationValidityDurationSeconds(-1);
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(spec.build());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        try {
            cipher.init(Cipher.ENCRYPT_MODE, generator.generateKey());
            authenticate(activity, "启用保险箱快速解锁", cipher, authenticated -> {
                byte[] wrapped = vault.wrapDevice(authenticated);
                JSONObject slot = new JSONObject().put("tree", tree.toString()).put("id", vault.id)
                        .put("alias", alias).put("nonce", VaultCrypto.encode(authenticated.getIV()))
                        .put("sealed", VaultCrypto.encode(wrapped));
                if (!activity.getSharedPreferences("vault", 0).edit().putString(SLOT, slot.toString()).commit())
                    throw new IOException("无法保存本机解锁信息");
                delete(previous);
                result.accept("快速解锁已启用。重装或更换设备仍使用恢复凭证。");
            }, failure -> { delete(alias); result.accept(failure); }, () -> delete(alias));
        } catch (Exception error) { delete(alias); throw error; }
    }

    public interface Unlocked { void accept(String id, byte[] key); }

    public static void unlock(Activity activity, Uri tree, Unlocked unlocked, Consumer<String> failure) throws Exception {
        JSONObject slot = slot(activity);
        if (!tree.toString().equals(slot.getString("tree"))) throw new IOException("保险箱位置已改变");
        String id = slot.getString("id");
        SecretKey key = (SecretKey) keyStore().getKey(slot.getString("alias"), null);
        if (key == null) throw new IOException("本机密钥不可用，请使用恢复凭证");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, VaultCrypto.decode(slot.getString("nonce"), 12)));
        authenticate(activity, "解锁加密保险箱", cipher, authenticated -> {
            authenticated.updateAAD((id + "/v1/device").getBytes(StandardCharsets.UTF_8));
            unlocked.accept(id, authenticated.doFinal(VaultCrypto.decode(slot.getString("sealed"), 48)));
        }, failure, () -> {});
    }

    private interface CipherAction { void run(Cipher cipher) throws Exception; }

    private static void authenticate(Activity activity, String title, Cipher cipher,
                                     CipherAction done, Consumer<String> failed, Runnable cancelled) {
        BiometricPrompt.Builder prompt = new BiometricPrompt.Builder(activity).setTitle(title)
                .setNegativeButton("取消", activity.getMainExecutor(), (dialog, which) -> cancelled.run());
        if (Build.VERSION.SDK_INT >= 30) prompt.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        prompt.build().authenticate(new BiometricPrompt.CryptoObject(cipher), new CancellationSignal(),
                activity.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        try {
                            if (activity.isDestroyed() || activity.isFinishing()) throw new IOException("页面已关闭");
                            done.run(result.getCryptoObject().getCipher());
                        } catch (Exception error) { failed.accept("本机解锁失败，请使用恢复密码或恢复码"); }
                    }
                    @Override public void onAuthenticationError(int errorCode, CharSequence text) {
                        if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                                || errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) cancelled.run();
                        else failed.accept(text.toString());
                    }
                });
    }

    private static void delete(String alias) {
        if (!alias.startsWith("animeshelf-vault-")) return;
        try { keyStore().deleteEntry(alias); } catch (Exception ignored) {}
    }
}
