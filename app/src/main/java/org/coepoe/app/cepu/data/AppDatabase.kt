package org.coepoe.app.cepu.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/** Migrations must stay additive, and never destructive: this database holds the only copy of the user's rules. */
@Database(entities = [RuleEntity::class, DeliveryLogEntity::class], version = 1)
abstract class AppDatabase : RoomDatabase() {
    abstract fun rules(): RuleDao

    abstract fun deliveryLogs(): DeliveryLogDao

    companion object {
        fun open(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "cepu.db").build()
    }
}
