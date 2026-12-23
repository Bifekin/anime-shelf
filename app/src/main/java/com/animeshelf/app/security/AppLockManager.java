package com.animeshelf.app.security;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Local privacy App Lock manager supporting salted PBKDF2-HMAC-SHA256 PINs,
 * optional BiometricPrompt unlock, configurable background auto-lock timeouts,
 * brute-force cooldown, and optional FLAG_SECURE screenshot protection.
 */
public final class AppLockManager {
    private static final String PREFS = "app_lock";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_SALT = "pin_salt";
    private static final String KEY_HASH = "pin_hash";
    private static final String KEY_BIOMETRIC = "biometric";
    private static final String KEY_TIMEOUT_MS = "timeout_ms";
    private static final String KEY_SECURE_SCREEN = "secure_screen";

    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int HASH_BITS = 256;
    private static final int MAX_FAILURES_BEFORE_COOLDOWN = 5;
    private static final long COOLDOWN_MS = 30_000L;

    public static final long[] TIMEOUT_VALUES_MS = {0L, 30_000L, 60_000L, 300_000L};

    private static final SecureRandom RANDOM = new SecureRandom();
    static final java.util.concurrent.ExecutorService PIN_WORKER = java.util.concurrent.Executors.newSingleThreadExecutor(
            task -> new Thread(task, "AnimeShelf-AppLock"));
    private static int startedActivities;
    private static volatile boolean sessionUnlocked;
    private static volatile long backgroundedAtElapsed = -1L;
    private static volatile int failedAttempts;
    private static volatile long cooldownUntilElapsed;

    private AppLockManager() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, 0);
    }

    public static boolean isEnabled(Context context) {
        SharedPreferences p = prefs(context);
        return p.getBoolean(KEY_ENABLED, false)
                && !p.getString(KEY_HASH, "").isEmpty()
                && !p.getString(KEY_SALT, "").isEmpty();
    }

    public static boolean isBiometricEnabled(Context context) {
        return prefs(context).getBoolean(KEY_BIOMETRIC, false);
    }

    public static void setBiometricEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_BIOMETRIC, enabled).apply();
    }

    public static boolean isSecureScreenEnabled(Context context) {
        return prefs(context).getBoolean(KEY_SECURE_SCREEN, false);
    }

    public static void setSecureScreenEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_SECURE_SCREEN, enabled).apply();
    }

    public static long timeoutMs(Context context) {
        return Math.max(0L, prefs(context).getLong(KEY_TIMEOUT_MS, 0L));
    }

    public static void setTimeoutMs(Context context, long ms) {
        prefs(context).edit().putLong(KEY_TIMEOUT_MS, Math.max(0L, ms)).apply();
    }

    public static int timeoutIndex(Context context) {
        long current = timeoutMs(context);
        for (int i = 0; i < TIMEOUT_VALUES_MS.length; i++) {
            if (TIMEOUT_VALUES_MS[i] == current) return i;
        }
        return 0;
    }

    public static boolean canUseBiometric(Context context) {
        try {
            BiometricManager manager = context.getSystemService(BiometricManager.class);
            if (manager == null) return false;
            int status = Build.VERSION.SDK_INT >= 30
                    ? manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG | BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    : manager.canAuthenticate();
            return status == BiometricManager.BIOMETRIC_SUCCESS;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static synchronized void enablePin(Context context, String pin) {
        validatePinFormat(pin);
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] hash = deriveHash(pin, salt);
        try {
            SharedPreferences settings=prefs(context);
            persistPin(settings, settings.edit()
                    .putBoolean(KEY_ENABLED, true)
                    .putString(KEY_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
                    .putString(KEY_HASH, Base64.encodeToString(hash, Base64.NO_WRAP)));
            sessionUnlocked = true;
            failedAttempts = 0;
            cooldownUntilElapsed = 0L;
        } finally {
            Arrays.fill(hash, (byte) 0);
        }
    }

    public static synchronized void disable(Context context) {
        SharedPreferences settings=prefs(context);
        persistPin(settings, settings.edit()
                .putBoolean(KEY_ENABLED, false)
                .remove(KEY_SALT)
                .remove(KEY_HASH)
                .putBoolean(KEY_BIOMETRIC, false));
        sessionUnlocked = true;
        failedAttempts = 0;
        cooldownUntilElapsed = 0L;
    }

    private static void persistPin(SharedPreferences settings, SharedPreferences.Editor change) {
        SharedPreferences.Editor previous=settings.edit()
                .putBoolean(KEY_ENABLED,settings.getBoolean(KEY_ENABLED,false))
                .putString(KEY_SALT,settings.getString(KEY_SALT,null))
                .putString(KEY_HASH,settings.getString(KEY_HASH,null))
                .putBoolean(KEY_BIOMETRIC,settings.getBoolean(KEY_BIOMETRIC,false));
        if (!change.commit()) {
            previous.commit();
            throw new IllegalStateException("无法保存应用锁设置，请重试");
        }
    }

    static String cooldownMessage() {
        return "尝试次数过多，请 " + ((remainingCooldownMs()+999)/1000) + " 秒后重试";
    }

    public static void validatePinFormat(String pin) {
        if (pin == null || pin.length() < 4 || pin.length() > 8) {
            throw new IllegalArgumentException("PIN 码长度需为 4–8 位数字");
        }
        for (int i = 0; i < pin.length(); i++) {
            char c = pin.charAt(i);
            if (c < '0' || c > '9') {
                throw new IllegalArgumentException("PIN 码只能包含数字");
            }
        }
    }

    public static long remainingCooldownMs() {
        long now = SystemClock.elapsedRealtime();
        return Math.max(0L, cooldownUntilElapsed - now);
    }

    public static boolean verifyPin(Context context, String pin) {
        if (!checkPin(context,pin)) return false;
        markUnlocked();
        return true;
    }

    static synchronized boolean checkPin(Context context, String pin) {
        if (remainingCooldownMs() > 0L) return false;
        if (!isEnabled(context) || pin == null) return false;
        SharedPreferences p = prefs(context);
        byte[] salt = Base64.decode(p.getString(KEY_SALT, ""), Base64.NO_WRAP);
        byte[] expected = Base64.decode(p.getString(KEY_HASH, ""), Base64.NO_WRAP);
        byte[] actual = deriveHash(pin, salt);
        boolean matched;
        try {
            matched = expected.length > 0 && MessageDigest.isEqual(expected, actual);
        } finally {
            Arrays.fill(actual, (byte) 0);
            Arrays.fill(expected, (byte) 0);
        }
        if (matched) {
            failedAttempts = 0;
            cooldownUntilElapsed = 0L;
            return true;
        }
        failedAttempts++;
        if (failedAttempts >= MAX_FAILURES_BEFORE_COOLDOWN) {
            cooldownUntilElapsed = SystemClock.elapsedRealtime() + COOLDOWN_MS;
            failedAttempts = 0;
        }
        return false;
    }

    private static byte[] deriveHash(String pin, byte[] salt) {
        char[] chars = pin.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, salt, PBKDF2_ITERATIONS, HASH_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PIN 摘要计算失败", e);
        } finally {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
        }
    }

    public static void markUnlocked() {
        sessionUnlocked = true;
        backgroundedAtElapsed = -1L;
        failedAttempts = 0;
        cooldownUntilElapsed = 0L;
    }

    private static final java.util.Set<Runnable> lockObservers =
            new java.util.concurrent.CopyOnWriteArraySet<>();
    public static void observeLock(Runnable observer, boolean add) {
        if(add)lockObservers.add(observer);
        else lockObservers.remove(observer);
    }
    public static void lockNow() {
        sessionUnlocked = false;
        for(Runnable observer:lockObservers)observer.run();
    }

    public static boolean needsUnlock(Context context) {
        if (!isEnabled(context)) return false;
        if (!sessionUnlocked) return true;
        if (backgroundedAtElapsed >= 0L) {
            long away = SystemClock.elapsedRealtime() - backgroundedAtElapsed;
            if (away >= timeoutMs(context)) {
                sessionUnlocked = false;
                return true;
            }
        }
        return false;
    }

    public static boolean onActivityStarted(Activity activity) {
        if (activity instanceof AppLockActivity) return false;
        boolean returningFromBackground = startedActivities == 0;
        startedActivities++;
        if (!isEnabled(activity)) return false;
        boolean requireLock = !sessionUnlocked;
        if (!requireLock && returningFromBackground && backgroundedAtElapsed >= 0L) {
            long away = SystemClock.elapsedRealtime() - backgroundedAtElapsed;
            if (away >= timeoutMs(activity)) {
                sessionUnlocked = false;
                requireLock = true;
            }
        }
        if (!requireLock) {
            backgroundedAtElapsed = -1L;
        }
        return requireLock;
    }

    public static void onActivityStopped(Activity activity) {
        if (activity instanceof AppLockActivity) return;
        startedActivities = Math.max(0, startedActivities - 1);
        if (startedActivities == 0 && isEnabled(activity)) {
            backgroundedAtElapsed = SystemClock.elapsedRealtime();
        }
    }

    public static void resetProcessStateForTest() {
        startedActivities = 0;
        sessionUnlocked = false;
        backgroundedAtElapsed = -1L;
        failedAttempts = 0;
        cooldownUntilElapsed = 0L;
    }
}
