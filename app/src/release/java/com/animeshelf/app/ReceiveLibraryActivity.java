package com.animeshelf.app;

/** Only the release variant accepts a call from the signed legacy package. */
public final class ReceiveLibraryActivity extends HandoffActivity {
    @Override protected boolean inbound() { return true; }
}
