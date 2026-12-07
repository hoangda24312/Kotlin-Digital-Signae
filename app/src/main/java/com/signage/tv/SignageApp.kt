package com.signage.tv

import android.app.Application
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class SignageApp : Application() {
    lateinit var sharedClient: OkHttpClient
        private set
    lateinit var storage: Storage
        private set

    override fun onCreate() {
        super.onCreate()
        sharedClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
        storage = Storage(applicationContext, sharedClient)
        ServerClock.setTimezone(storage.loadOrgTimezone())
        CrashHandler.install(this, storage)
        ErrorReporter.restorePendingCrash(storage)
    }
}
