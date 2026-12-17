package com.exchip.offzone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restores unexpired persisted focus sessions (including Deep Lock) after device reboot
 * or app update so blocking resumes immediately once Accessibility reconnects.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        FocusController.initialize(context)
        FocusController.tick()
    }
}
