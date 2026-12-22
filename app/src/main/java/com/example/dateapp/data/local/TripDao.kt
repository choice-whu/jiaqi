package com.example.dateapp.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Entity(primaryKeys = ["scope", "outing"])
data class LocalTrip(val scope: String, val outing: String, val payload: String, val synced: Long)

@Entity
data class Pending(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val scope: String,
    val outing: String,
    val revision: Long,
    val route: String,
    val requestId: String,
    val payload: String,
)

@Dao
interface TripDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: LocalTrip)

    @Query("select * from LocalTrip where scope=:scope order by synced desc")
    suspend fun all(scope: String): List<LocalTrip>

    @Query("delete from LocalTrip where scope=:scope and outing=:outing")
    suspend fun erase(scope: String, outing: String)

    @Query("delete from LocalTrip where scope=:scope") suspend fun clear(scope: String)

    @Insert suspend fun push(event: Pending)

    @Query("select * from Pending where scope=:scope order by seq")
    suspend fun queue(scope: String): List<Pending>

    @Query("delete from Pending where seq=:seq") suspend fun pop(seq: Long)

    @Query("delete from Pending where scope=:scope") suspend fun clearQueue(scope: String)
}

val TripMigration =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE LocalTrip(scope TEXT NOT NULL,outing TEXT NOT NULL,payload TEXT NOT NULL,synced INTEGER NOT NULL,PRIMARY KEY(scope,outing))"
            )
            db.execSQL(
                "CREATE TABLE Pending(seq INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,scope TEXT NOT NULL,outing TEXT NOT NULL,revision INTEGER NOT NULL,route TEXT NOT NULL,requestId TEXT NOT NULL,payload TEXT NOT NULL)"
            )
        }
    }
