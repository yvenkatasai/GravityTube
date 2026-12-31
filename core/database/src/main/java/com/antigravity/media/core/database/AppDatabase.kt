package com.antigravity.media.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.antigravity.media.core.database.dao.DownloadChunkDao
import com.antigravity.media.core.database.dao.DownloadTaskDao
import com.antigravity.media.core.database.dao.OtaComponentDao
import com.antigravity.media.core.database.entity.DownloadChunkEntity
import com.antigravity.media.core.database.entity.DownloadTaskEntity
import com.antigravity.media.core.database.entity.OtaComponentEntity

@Database(
    entities = [
        DownloadTaskEntity::class,
        DownloadChunkEntity::class,
        OtaComponentEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun downloadChunkDao(): DownloadChunkDao
    abstract fun otaComponentDao(): OtaComponentDao

    companion object {
        private const val DB_NAME = "antigravity_media.db"

        fun create(context: Context, passphrase: ByteArray? = null): AppDatabase {
            val builder = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                .fallbackToDestructiveMigration()
            return builder.build()
        }
    }
}
