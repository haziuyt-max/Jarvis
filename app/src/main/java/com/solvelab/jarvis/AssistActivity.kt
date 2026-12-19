package com.solvelab.jarvis

import android.app.Activity
import android.os.Bundle

/** Opened by the phone's assist gesture: wakes Jarvis instantly, then disappears. */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        JarvisService.send(this, JarvisService.ACTION_LISTEN)
        finish()
    }
}
