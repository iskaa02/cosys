package app.cosys

import android.app.Application
import app.cosys.core.Store

class CosysApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.get(this).identity // create the long-term key on first run
    }
}
