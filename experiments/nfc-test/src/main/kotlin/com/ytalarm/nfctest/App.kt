package com.ytalarm.nfctest

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Lab.init(this)
    }
}
