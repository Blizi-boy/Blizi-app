package ai.blizi.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [LogEntity::class], version = 1, exportSchema = false)
abstract class BliziDatabase : RoomDatabase() {
    abstract fun logDao(): LogDao

    companion object {
        const val NAME = "blizi.db"

        fun create(context: Context): BliziDatabase =
            Room.databaseBuilder(context.applicationContext, BliziDatabase::class.java, NAME).build()
    }
}
