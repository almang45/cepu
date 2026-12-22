package org.coepoe.app.cepu.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert

/** The single pre-import snapshot. It lives in the database so it commits or rolls back with the rules. */
@Entity(tableName = "config_snapshot")
data class ConfigSnapshotEntity(val config: String, @PrimaryKey val id: Int = 0)

@Dao
interface ConfigSnapshotDao {
    @Query("SELECT config FROM config_snapshot")
    suspend fun get(): String?

    @Upsert
    suspend fun put(snapshot: ConfigSnapshotEntity)

    @Query("DELETE FROM config_snapshot")
    suspend fun clear()
}
