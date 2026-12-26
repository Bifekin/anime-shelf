package com.animeshelf.app;

import android.content.Intent;
import android.os.SystemClock;
import java.util.UUID;

/** Reserve before requesting a service. A late callback cannot release a newer owner. */
public final class ModelGate {
    private static String owner;
    private static long deadline;
    private ModelGate() {}

    public static synchronized boolean busy() {
        if (deadline != 0 && SystemClock.elapsedRealtime() >= deadline) {
            owner = null;
            deadline = 0;
        }
        return owner != null;
    }
    public static synchronized boolean acquire(String token) {
        if (token == null || busy()) return false;
        owner = token;
        return true;
    }
    public static synchronized void release(String token) {
        if (token != null && token.equals(owner)) {
            owner = null;
            deadline = 0;
        }
    }
    public static synchronized String reserve(Intent intent) {
        String token = UUID.randomUUID().toString();
        if (!acquire(token)) return null;
        deadline = SystemClock.elapsedRealtime() + 30_000;
        intent.putExtra("modelReservation", token);
        return token;
    }
    public static synchronized String claim(Intent intent) {
        if (intent == null) return null;
        String token = intent.getStringExtra("modelReservation");
        if (token == null) {
            token = UUID.randomUUID().toString();
            return acquire(token) ? token : null;
        }
        if (!busy() || deadline == 0 || !token.equals(owner)) return null;
        deadline = 0;
        return token;
    }
}
