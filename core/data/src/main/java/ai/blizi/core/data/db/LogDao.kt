package ai.blizi.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LogDao {
    @Insert
    suspend fun insert(entity: LogEntity): Long

    @Query("SELECT * FROM logs ORDER BY id DESC LIMIT :limit")
    fun observe(limit: Int): Flow<List<LogEntity>>

    @Query("DELETE FROM logs")
    suspend fun clear()

    @Query("SELECT COUNT(*) FROM logs")
    suspend fun count(): Int
}
