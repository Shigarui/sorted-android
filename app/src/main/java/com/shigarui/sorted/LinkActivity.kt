package com.shigarui.sorted

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Receive links outside the Files task. After an upgrade Android can relaunch that task with
 * its original intent. Pass the current request once, keeping commands out of the task history.
 */
class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == Intent.ACTION_VIEW) {
            DeepLink.parse(intent.dataString)?.let { link ->
                pending = link
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        finish()
    }

    companion object {
        // Both activities run on the same main thread. Consume after startup folder restoration.
        internal var pending: DeepLink? = null
            private set

        internal fun takePending(): DeepLink? = pending.also { pending = null }
    }
}
