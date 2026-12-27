package org.deskbaton.clipboardprobe;

import rikka.shizuku.ShizukuProvider;

public final class TrialProvider extends ShizukuProvider {
    @Override public boolean onCreate() {
        disableAutomaticSuiInitialization();
        return super.onCreate();
    }
}
