package com.example.dateapp.planner

import android.app.Application
import androidx.lifecycle.*
import com.example.dateapp.data.local.*
import java.time.OffsetDateTime
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException

data class Page(
    val config: Json = Json(),
    val detail: Json = Json(),
    val history: List<Json> = emptyList(),
    val discovery: List<Json> = emptyList(),
    val preferences: List<Json> = emptyList(),
    val proposals: List<Json> = emptyList(),
    val draft: Json = Json(),
    val tab: Int = 0,
    val message: String = "",
    val stage: String = "",
    val busy: Boolean = false,
    val offline: Boolean = false,
    val lastSync: Long = 0,
    val pending: Int = 0,
    val challenge: String = "",
    val notify: Boolean = false,
    val cursor: String = "",
)

class PlannerViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = Repository(app)
    private val wishesDao = AppDatabase.getInstance(app).wishDao()
    val wishes =
        wishesDao
            .getAllWishItems()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val state = MutableStateFlow(Page())
    val ui = state.asStateFlow()
    private val page
        get() = state.value

    private val current
        get() = page.detail

    private var load: Job? = null
    private var polling: Job? = null
    private var editor: Job? = null

    fun message(s: String) {
        state.update { it.copy(message = s) }
    }

    private fun run(task: suspend () -> Unit) {
        if (load?.isActive == true) {
            message("上次操作仍在同步，请稍后再试")
            return
        }
        load =
            viewModelScope.launch {
                state.update { it.copy(busy = true, message = "") }
                try {
                    serial.withLock { task() }
                } catch (e: HttpException) {
                    val msg =
                        runCatching {
                                e.response()?.errorBody()?.string()?.parse()?.text("message")
                            }
                            .getOrNull()
                    if (e.code() == 412) {
                        val old = current
                        val new = runCatching { repo.detail(old.text("id")) }.getOrNull()
                        state.update {
                            it.copy(
                                detail = new ?: old,
                                pending = repo.dao.queue(repo.scope).size,
                                message =
                                    "版本冲突，已保留待传记录。原版本 " +
                                        old.num("revision") +
                                        "，云端 " +
                                        new?.num("revision") +
                                        "。请核对进度。",
                            )
                        }
                    } else message(msg ?: "请求失败（" + e.code() + "），请刷新")
                } catch (e: java.io.IOException) {
                    offline()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message(
                        if (e is IllegalArgumentException) e.message ?: "请检查输入" else "未能完成操作，请刷新重试"
                    )
                } finally {
                    state.update { it.copy(busy = false) }
                }
            }
    }

    private suspend fun offline() {
        val cached = repo.dao.all(repo.scope)
        val row = cached.find { it.outing == current.text("id") } ?: cached.firstOrNull()
        val o = row?.let { repo.projected(it.payload.parse()) } ?: Json()
        val count = repo.dao.queue(repo.scope).size
        state.update {
            it.copy(
                offline = true,
                history = cached.map { r -> r.payload.parse() },
                detail = o,
                lastSync = row?.synced ?: 0,
                pending = count,
                message = "连接中断 · 显示本机记录，云端操作尚未确认",
            )
        }
    }

    fun resume() = run { refresh() }

    private suspend fun refresh() {
        val c = repo.init()
        val saved = repo.value("draft")
        val enabled = repo.value("notify") == "yes"
        state.update {
            if (it.config.text("ownerId") != c.text("ownerId"))
                Page(
                    config = c,
                    tab = if (it.config.has("ownerId")) 0 else it.tab,
                    draft =
                        if (!it.config.has("ownerId") && it.draft.size() > 0) it.draft
                        else if (saved.isEmpty()) Json() else saved.parse(),
                    notify = enabled,
                    busy = true,
                )
            else it.copy(config = c, offline = false, notify = enabled)
        }
        repo.flush()
        val all = history()
        if (page.tab == 1) {
            val places = repo.read("discovery").list("items")
            state.update { it.copy(discovery = places) }
        }
        val messages = repo.api.read("api/v2/inbox").asJsonArray.map { it.asJsonObject }
        for (m in messages.take(6)) {
            if (m.text("kind") in setOf("INVALID", "REVIEW", "ADOPTED", "RESULT")) {
                val changed =
                    runCatching { repo.detail(m.text("outingId")) }.getOrNull() ?: continue
                if (changed.flag("needsAttention")) message("行程有变化，请打开行程查看")
            }
            repo.send("inbox/" + m.text("id"), Json())
        }
        val id =
            repo.value("last").ifBlank {
                all.firstOrNull { it.text("state") in setOf("PLANNED", "IN_PROGRESS") }
                    ?.text("id")
                    .orEmpty()
            }
        if (id.isNotEmpty()) {
            try {
                show(id, false)
            } catch (e: HttpException) {
                if (e.code() != 404) throw e
                repo.dao.erase(repo.scope, id)
                repo.save("last", "")
                state.update { it.copy(detail = Json(), proposals = emptyList()) }
            }
        }
    }

    private suspend fun history(more: Boolean = false): List<Json> {
        val h = repo.read("outings" + if (more) "?cursor=" + page.cursor else "")
        val all = (if (more) page.history else emptyList()) + h.list("items")
        state.update { it.copy(history = all, cursor = h.text("nextCursor")) }
        return all
    }

    fun export(uri: android.net.Uri) = run {
        val data = repo.read("me/export")
        withContext(Dispatchers.IO) {
            requireNotNull(getApplication<Application>().contentResolver.openOutputStream(uri))
                .bufferedWriter()
                .use { it.write(data.toString()) }
        }
        message("已导出个人数据，请妥善保管")
    }

    fun more() = run { history(true) }

    fun tab(i: Int) {
        state.update { it.copy(tab = i, message = "") }
        if (i == 1)
            run {
                val places = repo.read("discovery").list("items")
                state.update { it.copy(discovery = places) }
            }
        if (i == 2 && !page.offline) run { history() }
        if (i == 3) run { memories() }
    }

    private suspend fun memories() {
        val items = repo.api.read("api/v2/me/preferences").asJsonArray.map { it.asJsonObject }
        state.update { it.copy(preferences = items) }
    }

    fun draft(b: Json) {
        state.update { it.copy(draft = b) }
        editor?.cancel()
        val scope = repo.scope
        editor =
            viewModelScope.launch {
                delay(150)
                serial.withLock {
                    if (scope == repo.scope && scope.isNotEmpty()) repo.save("draft", b.toString())
                }
            }
    }

    fun create(body: Json) = run {
        require(!page.offline && repo.scope.isNotBlank()) { "请先连接服务" }
        val previous = repo.value("create")
        val request =
            if (previous.isNotEmpty() && previous.parse().child("body") == body)
                previous.parse().text("key")
            else uid()
        repo.save("create", json("key" to request, "body" to body).toString())
        val j = repo.send("outings", body, request = request)
        repo.save("last", j.text("outingId"))
        repo.save("create", "")
        show(j.text("outingId"))
        history()
    }

    fun open(id: String) = run {
        if (page.offline) {
            val row = repo.dao.all(repo.scope).first { it.outing == id }
            val o = repo.projected(row.payload.parse())
            state.update {
                it.copy(detail = o, lastSync = row.synced, tab = 2, proposals = emptyList())
            }
        } else show(id)
    }

    private suspend fun show(id: String, jump: Boolean = true) {
        val o = repo.detail(id)
        repo.save("last", id)
        val j = o.child("job")
        val ps = mutableListOf<Json>()
        val allowed = j.child("result").list("candidates").map { it.text("planId") }
        if (
            j.text("state") == "SUCCEEDED" &&
                o.text("state") in setOf("DRAFT", "PLANNED", "IN_PROGRESS")
        ) {
            val versions = o.list("versions")
            val proposals =
                versions
                    .takeWhile {
                        it.text("state") == "PROPOSED" && it.text("jobId") == j.text("id")
                    }
                    .take(4)
            for (p in
                proposals.sortedBy {
                    if (it.text("validation") == "PASS") -1 else allowed.indexOf(it.text("id"))
                }) {
                val pid = p.text("id")
                if (pid in allowed || p.text("validation") == "PASS")
                    ps.add(repo.read("outings/$id/plans/$pid"))
            }
        }
        state.update {
            it.copy(
                detail = o,
                tab = if (jump) 2 else it.tab,
                proposals = ps,
                offline = false,
                pending = repo.dao.queue(repo.scope).size,
                lastSync = System.currentTimeMillis(),
                stage = "",
            )
        }
        if (j.text("state") in setOf("QUEUED", "RUNNING")) watch(id, j.text("id"))
    }

    private fun watch(out: String, id: String) {
        polling?.cancel()
        polling =
            viewModelScope.launch {
                var last = "0"
                var wait = 500L
                while (
                    isActive && current.text("id") == out && current.child("job").text("id") == id
                ) {
                    delay(wait + Random.nextLong(200))
                    try {
                        val done =
                            serial.withLock {
                                val stream =
                                    withContext(Dispatchers.IO) {
                                        repo.api.events("api/v2/jobs/$id/events", last).use {
                                            it.string()
                                        }
                                    }
                                for (line in stream.lines()) if (line.startsWith("data: ")) {
                                    val event = line.drop(6).parse()
                                    last = event.text("seq")
                                    state.update { it.copy(stage = event.text("stage")) }
                                }
                                val status = repo.read("jobs/$id")
                                if (status.text("state") !in setOf("QUEUED", "RUNNING")) {
                                    if (current.text("id") == out) show(out, false)
                                    true
                                } else false
                            }
                        if (done) break
                    } catch (e: java.io.IOException) {
                        message("连接暂时中断，恢复后继续查询")
                    } catch (e: HttpException) {
                        if (e.code() in listOf(401, 404)) break
                    }
                    wait = (wait * 1.6).toLong().coerceAtMost(6000)
                }
            }
    }

    fun change(action: String, data: Json = Json()) = run {
        val o = current
        val id = o.text("id")
        val path =
            if (action in listOf("cancel", "answers"))
                "jobs/" + o.child("job").text("id") + "/$action"
            else "outings/$id/$action"
        require(page.pending == 0) { "请先同步待传记录" }
        val previous = repo.value("retry").takeIf { it.isNotEmpty() }?.parse()
        val request =
            if (
                previous?.text("path") == path &&
                    previous.child("body") == data &&
                    previous.num("rev") == o.num("revision")
            )
                previous.text("key")
            else uid()
        repo.save(
            "retry",
            json("path" to path, "body" to data, "rev" to o.num("revision"), "key" to request)
                .toString(),
        )
        repo.send(path, data, o.num("revision"), request = request)
        repo.save("retry", "")
        show(id)
        history()
        if (action == "feedback") message("已保存本次评价")
    }

    fun replan(
        patch: Json = Json(),
        target: String? = null,
        type: String = "REPLAN",
        closed: Boolean = false,
        delay: Int = 0,
        currentPlace: String? = null,
        unlock: Boolean = false,
    ) =
        change(
            "jobs",
            json(
                "delayMinutes" to delay,
                "currentPlace" to currentPlace,
                "confirmUnlock" to unlock,
                "confirmedClosed" to closed,
                "type" to if (target == null) type else "REPLACE_STOP",
                "basePlanId" to current.text("activePlanId"),
                "stopKey" to target,
                "brief" to patch,
            ),
        )

    fun event(action: String, key: String? = null, amount: Long? = null, kind: String? = null) =
        run {
            val body =
                json(
                    "planId" to current.text("activePlanId"),
                    "eventId" to uid(),
                    "actualAt" to OffsetDateTime.now(china).toString(),
                    "action" to action,
                    "stopKey" to key,
                    "itemId" to key,
                    "amountFen" to amount,
                    "kind" to kind,
                )
            val id = current.text("id")
            repo.queue(current, if (amount == null) "events" else "expenses", body)
            repo.flush()
            show(id)
            history()
        }

    fun forgetPending() = run {
        repo.dao.clearQueue(repo.scope)
        refresh()
    }

    fun delete() = run {
        val id = current.text("id")
        require(page.pending == 0) { "请先处理待传事件" }
        repo.send("outings/$id", Json(), current.num("revision"), "DELETE")
        repo.dao.erase(repo.scope, id)
        repo.save("last", "")
        androidx.work.WorkManager.getInstance(getApplication<Application>())
            .cancelAllWorkByTag(repo.scope + "/" + id)
        state.update { it.copy(detail = Json(), proposals = emptyList()) }
        history()
    }

    fun wish(title: String) = run {
        wishesDao.insertWishItem(
            WishItem(
                title = title,
                category = "灵感",
                locationKeyword = null,
                latitude = null,
                longitude = null,
                addedTimestamp = System.currentTimeMillis(),
                source = "佳期",
            )
        )
    }

    fun removeWish(w: WishItem) = run { wishesDao.deleteWishItem(w) }

    fun account(path: String, data: Json = Json(), method: String = "POST") = run {
        if (path == "session" || path == "me") {
            repo.logout(path)
            state.value = Page()
            refresh()
        } else {
            val r = repo.send(path, data, method = method)
            if (path == "auth/challenges")
                state.update {
                    it.copy(challenge = r.text("challengeId"), message = "验证码已提交投递，请查收")
                }
            else {
                refresh()
                memories()
                message("已更新")
            }
        }
    }

    fun alerts(enabled: Boolean) = run {
        repo.save("notify", if (enabled) "yes" else "no")
        state.update { it.copy(notify = enabled) }
        if (!enabled) {
            androidx.work.WorkManager.getInstance(getApplication<Application>())
                .cancelAllWorkByTag(repo.scope)
            androidx.core.app.NotificationManagerCompat.from(getApplication<Application>())
                .cancelAll()
        } else for (row in repo.dao.all(repo.scope)) repo.cache(row.payload.parse())
    }
}
