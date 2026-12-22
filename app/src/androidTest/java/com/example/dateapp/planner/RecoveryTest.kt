package com.example.dateapp.planner

import android.net.ConnectivityManager
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dateapp.data.local.*
import java.time.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecoveryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext

    @Test
    fun migrateWishWithoutRebuild() = runBlocking {
        val name = "test-" + uid()
        val cfg =
            SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(name)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(1) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                            db.execSQL(
                                "CREATE TABLE wish_list(id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,title TEXT NOT NULL,category TEXT NOT NULL,locationKeyword TEXT,latitude REAL,longitude REAL,isVisited INTEGER NOT NULL,addedTimestamp INTEGER NOT NULL,source TEXT NOT NULL)"
                            )
                            db.execSQL(
                                "INSERT INTO wish_list(title,category,isVisited,addedTimestamp,source) VALUES('散步','户外',0,1,'migration')"
                            )
                        }

                        override fun onUpgrade(
                            db: androidx.sqlite.db.SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = error("unexpected")
                    }
                )
                .build()
        val old = FrameworkSQLiteOpenHelperFactory().create(cfg)
        old.writableDatabase
        old.close()
        val next =
            Room.databaseBuilder(app, AppDatabase::class.java, name)
                .addMigrations(TripMigration)
                .build()
        try {
            Assert.assertEquals("散步", next.wishDao().getAllWishItems().first().single().title)
            Assert.assertTrue(next.tripDao().all("empty").isEmpty())
        } finally {
            next.close()
            app.deleteDatabase(name)
        }
    }

    // Only run on an isolated emulator against a disposable API. Restore radio state even on
    // failure.
    @Test
    fun offlineReloadAndOrderedReplay() = runBlocking {
        Assume.assumeTrue(
            Build.FINGERPRINT.contains("generic") ||
                Build.MODEL.contains("sdk_gphone") ||
                Build.HARDWARE == "ranchu"
        )
        val today = LocalDate.now(china)
        val time = LocalTime.now(china)
        Assume.assumeTrue(time.hour in 8..18)
        val repo = Repository(app)
        Assume.assumeTrue(repo.base?.host == "10.0.2.2")
        fun shell(s: String) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    inst.uiAutomation.executeShellCommand(s)
                )
                .use { it.readBytes() }
        }
        val cm = app.getSystemService(ConnectivityManager::class.java)
        suspend fun network(on: Boolean) {
            withTimeout(25000) { while ((cm.activeNetwork != null) != on) delay(250) }
        }
        serial.withLock {
            repo.init()
            Assume.assumeTrue(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("liveProviders") == "true")
            val req =
                makeRequest(
                    json(
                        "day" to today.toString(),
                        "start" to time.plusMinutes(10).toString().take(5),
                        "end" to "21:59",
                        "budget" to "200",
                        "count" to "1",
                        "map" to true, "model" to true, "web" to true,
                    ),
                    true,
                )
            val job = repo.send("outings", req)
            val out = job.text("outingId")
            val path = "outings/$out"
            var info = repo.detail(out)
            withTimeout(20000) {
                while (info.child("job").text("state") != "SUCCEEDED") {
                    delay(300)
                    info = repo.detail(out)
                }
            }
            val pid = info.child("job").child("result").list("candidates").first().text("planId")
            val key = repo.read("$path/plans/$pid").list("stops").single().text("stopKey")
            val pass =
                repo.send(
                    "$path/verify",
                    json("planId" to pid, "confirmed" to true, "costs" to json(key to 0)),
                    1,
                )
            val plan = pass.text("planId")
            repo.send("$path/adopt", json("planId" to plan), 1)
            val saved = repo.detail(out)
            try {
                shell("cmd connectivity airplane-mode enable")
                shell("svc wifi disable")
                network(false)
                val restored = Repository(app)
                restored.restore()
                val cached =
                    restored.dao.all(restored.scope).single { it.outing == out }.payload.parse()
                Assert.assertEquals(plan, cached.text("activePlanId"))
                Assert.assertEquals(
                    saved.child("active").list("stops"),
                    cached.child("active").list("stops"),
                )
                for (action in listOf("START", "ARRIVED", "EXPENSE", "LEFT")) {
                    val data =
                        json(
                            "eventId" to uid(),
                            "planId" to plan,
                            "actualAt" to OffsetDateTime.now(china).toString(),
                            "action" to action,
                            "stopKey" to key,
                            "itemId" to key,
                            "amountFen" to 0,
                        )
                    restored.queue(cached, if (action == "EXPENSE") "expenses" else "events", data)
                }
                Assert.assertEquals(4, restored.dao.queue(restored.scope).size)
                Assert.assertNull(restored.projected(cached).nextStop())
            } finally {
                shell("cmd connectivity airplane-mode disable")
                shell("svc wifi enable")
            }
            network(true)
            delay(1500)
            val resumed = Repository(app)
            resumed.restore()
            resumed.flush()
            val synced = resumed.detail(out)
            Assert.assertEquals(4L, synced.num("executionSeq"))
            Assert.assertTrue(repo.dao.queue(repo.scope).isEmpty())
            resumed.send(path, Json(), synced.num("revision"), "DELETE")
            repo.dao.erase(repo.scope, out)
        }
    }
}
