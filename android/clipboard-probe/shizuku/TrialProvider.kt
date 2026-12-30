package org.deskbaton.clipboardprobe

import rikka.shizuku.ShizukuProvider

class TrialProvider : ShizukuProvider() {
    override fun onCreate(): Boolean {
        disableAutomaticSuiInitialization()
        return super.onCreate()
    }
}
