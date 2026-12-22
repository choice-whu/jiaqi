package com.example.dateapp.planner

import android.app.*
import android.content.*
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.*
import com.example.dateapp.BuildConfig
import com.example.dateapp.MainActivity
import com.example.dateapp.data.local.*
import java.time.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.*
import retrofit2.HttpException

private val Context.settings by preferencesDataStore("personal")
internal val serial = Mutex()

class Repository(private val ctx: Context) {
    val base = serviceUrl(BuildConfig.PLANNER_URL, BuildConfig.DEBUG)
    private val jar = base?.let { PrivateSession(ctx, it) }
    val api by lazy { agentService(requireNotNull(base) { "未配置可信服务地址" }, requireNotNull(jar)) }
    val dao = AppDatabase.getInstance(ctx).tripDao()
    private val store = ctx.settings
    private val owner = stringPreferencesKey("owner:$base")
    private val work = WorkManager.getInstance(ctx)
    var scope = ""

    private fun key(name: String) = stringPreferencesKey("$scope:$name")

    suspend fun value(name: String) = store.data.first()[key(name)].orEmpty()

    suspend fun save(name: String, text: String) {
        store.edit { it[key(name)] = text }
    }

    suspend fun restore() {
        scope = store.data.first()[owner].orEmpty()
    }

    suspend fun clear() {
        if (scope.isNotEmpty()) {
            dao.clear(scope)
            dao.clearQueue(scope)
            work.cancelAllWorkByTag(scope)
            NotificationManagerCompat.from(ctx).cancelAll()
            store.edit { prefs ->
                prefs
                    .asMap()
                    .keys
                    .filter { it.name.startsWith("$scope:") }
                    .forEach { prefs.remove(it) }
                prefs.remove(owner)
            }
        }
        scope = ""
    }

    suspend fun init(): Json {
        restore()
        val conf = read("config")
        require(conf.num("apiVersion") == 2L) { "服务版本不兼容，请升级佳期服务" }
        val next = "$base|" + conf.text("ownerId")
        if (scope != next) {
            clear()
            scope = next
            store.edit { it[owner] = scope }
        }
        return conf
    }

    suspend fun logout(path: String) {
        send(path, json("confirm" to true), method = "DELETE")
        jar?.clear()
        clear()
    }

    suspend fun read(path: String) = api.read("api/v2/$path").asJsonObject

    suspend fun send(
        path: String,
        b: Json,
        revision: Long = 0,
        method: String = "POST",
        request: String = uid(),
    ): Json {
        val headers = mutableMapOf("Idempotency-Key" to request)
        if (revision > 0) headers["If-Match"] = "\"$revision\""
        val url = "api/v2/$path"
        return when (method) {
            "DELETE" -> api.delete(url, headers, b)
            "PUT" -> api.put(url, headers, b)
            else -> api.post(url, headers, b)
        }
    }

    suspend fun detail(id: String): Json {
        val data = read("outings/$id")
        cache(data)
        return data
    }

    suspend fun cache(data: Json) {
        val id = data.text("outingId")
        require(id.isNotBlank() && scope.isNotEmpty())
        dao.put(LocalTrip(scope, id, data.toString(), System.currentTimeMillis()))
        val tag = "$scope/$id"
        work.cancelAllWorkByTag(tag)
        if (value("notify") != "yes") return
        for (r in data.list("reminders")) {
            if (r.text("kind") == "REVIEW") continue
            val delay =
                OffsetDateTime.parse(r.text("dueAt")).toInstant().toEpochMilli() -
                    System.currentTimeMillis()
            if (delay < 0) continue
            val req =
                OneTimeWorkRequestBuilder<ReminderWorker>()
                    .addTag(scope)
                    .addTag(tag)
                    .setInputData(
                        workDataOf(
                            "scope" to scope,
                            "out" to id,
                            "id" to r.text("id"),
                            "plan" to data.text("activePlanId"),
                            "time" to r.text("dueAt"),
                            "kind" to r.text("kind"),
                        )
                    )
                    .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                    .build()
            work.enqueueUniqueWork(r.text("id"), ExistingWorkPolicy.REPLACE, req)
        }
    }

    suspend fun queue(o: Json, route: String, b: Json) {
        val id = o.text("outingId")
        val pending = dao.queue(scope).filter { it.outing == id }
        val rev = pending.lastOrNull()?.let { it.revision + 1 } ?: o.num("revision")
        dao.push(
            Pending(
                scope = scope,
                outing = id,
                revision = rev,
                route = route,
                requestId = b.text("eventId"),
                payload = b.toString(),
            )
        )
        val request =
            OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .addTag(scope)
                .build()
        work.enqueueUniqueWork("upload:$scope", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    suspend fun flush() {
        for (e in dao.queue(scope)) {
            val path = "outings/" + e.outing + "/" + e.route
            val data =
                try {
                    send(path, e.payload.parse(), e.revision, request = e.requestId)
                } catch (failure: java.io.IOException) {
                    // After a radio change the previous connection can have a stale socket.
                    val fresh = Repository(ctx)
                    fresh.send(path, e.payload.parse(), e.revision, request = e.requestId)
                }
            cache(data)
            dao.pop(e.seq)
        }
    }

    suspend fun projected(data: Json): Json {
        val o = data.deepCopy()
        for (e in dao.queue(scope).filter { it.outing == o.text("outingId") }) {
            val b = e.payload.parse()
            if (e.route == "expenses" && b.text("kind") == "REFUND") {
                val paid =
                    o.list("expenses")
                        .lastOrNull { it.text("itemId") == b.text("itemId") }
                        ?.num("amountFen") ?: 0L
                b.addProperty("amountFen", (paid - b.num("amountFen")).coerceAtLeast(0L))
            }
            o.getAsJsonArray(e.route).add(b)
            if (b.text("action") == "START") o.addProperty("state", "IN_PROGRESS")
        }
        return o
    }
}

class UploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result =
        serial.withLock {
            try {
                val repo = Repository(applicationContext)
                repo.restore()
                if (repo.scope.isNotBlank()) repo.flush()
                Result.success()
            } catch (e: HttpException) {
                if (e.code() >= 500 || e.code() == 429) Result.retry() else Result.failure()
            } catch (_: java.io.IOException) {
                Result.retry()
            }
        }
}

class ReminderWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    @Suppress("MissingPermission")
    override suspend fun doWork(): Result =
        serial.withLock {
            val repo = Repository(applicationContext)
            repo.restore()
            val id = inputData.getString("id") ?: return@withLock Result.failure()
            val out = inputData.getString("out")!!
            if (
                repo.scope != inputData.getString("scope") ||
                    repo.value("notify") != "yes" ||
                    OffsetDateTime.now()
                        .isAfter(OffsetDateTime.parse(inputData.getString("time")).plusMinutes(15))
            )
                return@withLock Result.success()
            val data =
                try {
                    repo.read("outings/$out")
                } catch (e: HttpException) {
                    return@withLock Result.success()
                } catch (_: java.io.IOException) {
                    repo.dao.all(repo.scope).find { it.outing == out }?.payload?.parse()
                }
            if (
                data == null ||
                    data.text("activePlanId") != inputData.getString("plan") ||
                    data.text("state") !in listOf("PLANNED", "IN_PROGRESS") ||
                    data.flag("needsAttention")
            )
                return@withLock Result.success()
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel("trip", "行程提醒", NotificationManager.IMPORTANCE_DEFAULT)
            )
            val tap =
                PendingIntent.getActivity(
                    applicationContext,
                    0,
                    Intent(applicationContext, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            val msg =
                when (inputData.getString("kind")) {
                    "LEAVE" -> "请准备离开"
                    "DEPART" -> "即将出发"
                    else -> "预约时间临近"
                }
            val notification =
                NotificationCompat.Builder(applicationContext, "trip")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("佳期 · $msg")
                    .setContentText("按上次同步计划，点按核对最新行程")
                    .setContentIntent(tap)
                    .setAutoCancel(true)
                    .build()
            if (manager.areNotificationsEnabled()) manager.notify(id.hashCode(), notification)
            Result.success()
        }
}
