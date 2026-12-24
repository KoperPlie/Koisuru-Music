package com.ai.assistance.koisuru.musicdemo

import android.content.Context
import android.content.ContextWrapper
import java.lang.ref.WeakReference

/** Keeps navigation tied to an already validated activity, without retaining it after destruction. */
internal object MusicPluginNavigation {
    private val activities = mutableMapOf<String, WeakReference<MusicPluginActivity>>()

    fun register(activity: MusicPluginActivity, session: String) {
        activities.entries.removeAll { it.value.get() == null }
        activities[session] = WeakReference(activity)
    }

    fun unregister(activity: MusicPluginActivity, session: String) {
        if (activities[session]?.get() === activity) activities.remove(session)
    }

    fun sessionFor(context: Context): String? {
        var current = context
        while (true) {
            if (current is MusicPluginActivity) {
                return activities.entries.firstOrNull { it.value.get() === current }?.key
            }
            if (current !is ContextWrapper) return null
            val base = current.baseContext
            if (base === current) return null
            current = base
        }
    }

    fun returnFromQq(session: String?): Boolean {
        val activity = session?.let { activities[it]?.get() } ?: return false
        return activity.returnFromQq(session)
    }
}
