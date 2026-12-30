package com.tvtranslation.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.tvtranslation.activities.LeanbackActivity
import com.tvtranslation.data.settings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val result = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                if (context.settings.first().boot) {
                    context.startActivity(Intent(context, LeanbackActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } finally {
                result.finish()
            }
        }
    }
}
