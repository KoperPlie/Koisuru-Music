package com.ai.assistance.koisuru.musicdemo

import android.app.Application
import android.app.Activity
import android.os.Bundle
import com.ai.assistance.koisuru.musicdemo.diagnostics.MusicCrashReporter

class MusicApplication : Application() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        MusicCrashReporter.install(this)
    }

    override fun onCreate() {
        super.onCreate()
        if (MusicCrashReporter.isRecoveryProcess(this)) return
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) = MusicCrashReporter.activityResumed(activity)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
