// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.bring

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.paradox.launcher.ACTION_BRING
import com.paradox.launcher.MainActivity

/** "Open with Paradox" and "Share to Paradox". It shows nothing: it hands the file to the launcher, which looks at it and asks. */
class BringActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val uri = if (intent.action == Intent.ACTION_SEND) intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) else intent.data
        if (uri != null) startActivity(Intent(this, MainActivity::class.java).setAction(ACTION_BRING).setData(uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        finish()
    }
}
