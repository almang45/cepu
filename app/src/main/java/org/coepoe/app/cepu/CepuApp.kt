package org.coepoe.app.cepu

import android.app.Application
import org.coepoe.app.cepu.data.AppDatabase
import org.coepoe.app.cepu.data.PruneLogsWorker

class CepuApp : Application() {
    val db: AppDatabase by lazy { AppDatabase.open(this) }

    override fun onCreate() {
        super.onCreate()
        PruneLogsWorker.schedule(this)
    }
}
