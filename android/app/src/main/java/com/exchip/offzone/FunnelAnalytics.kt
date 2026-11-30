package com.exchip.offzone

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.analytics.FirebaseAnalytics

internal object FunnelAnalytics {
    fun log(context: Context, event: String) {
        runCatching {
            val appContext = context.applicationContext
            if (FirebaseApp.getApps(appContext).isNotEmpty()) {
                FirebaseAnalytics.getInstance(appContext).logEvent(event, null)
            }
        }
    }
}
