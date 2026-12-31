// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright 2026 Paradoxity and contributors. Games keep their own licence: NOTICE.md
package com.paradox.launcher.runner

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.thread

/**
 * Does one thing in a process of its own, answers, and the process ends. So a crash takes nothing else with it, and the next time begins from
 * nothing: a graphics driver or a game's library can be loaded only once in the life of a process.
 */
abstract class OneShotService : Service() {
    /** Not on the main thread. */
    protected abstract fun work(with: Bundle): Bundle

    override fun onBind(intent: Intent): IBinder = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) {
            val to = m.replyTo ?: return
            val with = m.data
            thread(name = "one shot") {
                val said = work(with)
                runCatching { to.send(Message.obtain().apply { data = said }) }
                Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, 120)
            }
        }
    }).binder
}

/** Asks [service], which has the process [name] for itself, one thing at a time. */
class OneShot(private val context: Context, private val service: Class<out OneShotService>, private val name: String) {
    sealed interface Answer {
        class Said(val what: Bundle) : Answer
        /** The process ended before it answered. */
        data object Gone : Answer
        /** Nothing came in time. */
        data object Late : Answer
        /** Android didn't start it. */
        data object Never : Answer
    }

    private fun process() = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty().firstOrNull { it.processName.endsWith(name) }

    /** Ends it, whatever it is doing. True: there was something to end. */
    fun end(): Boolean = process()?.let { Process.killProcess(it.pid) } != null

    suspend fun ask(with: Bundle, patience: Long): Answer {
        val said = CompletableDeferred<Answer>()
        val answers = Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(m: Message) { said.complete(Answer.Said(m.data)) }
        })
        val line = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val ask = Message.obtain().apply { replyTo = answers; data = with }
                runCatching { Messenger(binder).send(ask) }.onFailure { said.complete(Answer.Gone) }
            }
            override fun onServiceDisconnected(name: ComponentName?) { said.complete(Answer.Gone) }
        }
        try {
            if (!context.bindService(Intent(context, service), line, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)) return Answer.Never
            return withTimeoutOrNull(patience) { said.await() } ?: Answer.Late
        } finally {
            runCatching { context.unbindService(line) }
            // The next one needs a new process, also when nobody wants this answer any more.
            withContext(NonCancellable) {
                var waited = 0
                while (process() != null && waited < 1_500) { delay(50); waited += 50 }
                if (end()) delay(200)
            }
        }
    }
}
