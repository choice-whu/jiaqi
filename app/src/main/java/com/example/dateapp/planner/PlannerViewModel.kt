package com.example.dateapp.planner

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.dateapp.BuildConfig
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl
import org.json.JSONObject
import retrofit2.HttpException

enum class Page {
    PLAN,
    DETAIL,
    HISTORY,
    SERVICE,
    INVITE,
}

data class PlannerState(
    val page: Page = Page.PLAN,
    val origin: HttpUrl? = null,
    val caps: Capabilities? = null,
    val draft: Brief = Brief(),
    val memory: Boolean = false,
    val outing: Outing? = null,
    val history: List<Outing> = emptyList(),
    val invitation: SharedPlan? = null,
    val link: String? = null,
    val pending: Boolean = false,
    val error: String? = null,
    val retry: Boolean = false,
    val info: String? = null,
    val conversation: List<String> = emptyList(),
)

class PlannerViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("planner", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(PlannerState())
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var retryAction: (() -> Unit)? = null
    private var service: AgentApi? = null
    private var previous = Page.PLAN
    private var beforeSettings = Page.PLAN
    private val current
        get() = mutable.value

    private val api
        get() = checkNotNull(service)

    private val pendingKey
        get() = "pending:" + current.origin

    init {
        val url = prefs.getString("url", BuildConfig.PLANNER_URL).orEmpty()
        serviceUrl(url, BuildConfig.DEBUG)?.let { connect(it) }
    }

    private fun update(change: PlannerState.() -> PlannerState) {
        mutable.value = current.change()
    }

    private fun runTask(allowRetry: Boolean = true, action: suspend () -> Unit) {
        if (current.pending) return
        update { copy(pending = true, error = null, info = null, retry = false) }
        retryAction = null
        work =
            viewModelScope.launch {
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    val code = (e as? HttpException)?.code()
                    val ok = allowRetry && (code == null || code == 429 || code >= 500)
                    if (ok) retryAction = { runTask(true, action) }
                    val reason =
                        when (code) {
                            400 ->
                                runCatching {
                                        JSONObject(
                                                (e as HttpException)
                                                    .response()
                                                    ?.errorBody()
                                                    ?.string()
                                                    .orEmpty()
                                            )
                                            .optString("message")
                                            .take(150)
                                            .ifBlank { "请检查时间、预算和活动条件" }
                                    }
                                    .getOrNull() ?: "请检查时间、预算和活动条件"
                            401,
                            403 -> "会话已失效，请重新连接服务"
                            404 -> "找不到行程，可能已删除或邀请已过期"
                            409 -> "行程编号冲突，请重新创建"
                            429 -> "请求有些频繁，请稍后重试"
                            else ->
                                if (e is IOException) "暂时连不上佳期。请检查网络和服务地址，可稍后在行程中找回已提交的任务。"
                                else "服务暂时不可用，请检查服务版本或稍后重试"
                        }
                    update { copy(error = reason, retry = ok) }
                } finally {
                    if (isActive) update { copy(pending = false) }
                }
            }
    }

    private fun stop() {
        work?.cancel()
        retryAction = null
        update { copy(pending = false, error = null, retry = false, info = null) }
    }

    fun retry() {
        retryAction?.invoke()
    }

    fun message(text: String?) = update { copy(info = text, error = null, retry = false) }

    fun edit(b: Brief) = update { copy(draft = b, error = null, info = null, retry = false) }

    fun rememberVotes(enabled: Boolean) = update { copy(memory = enabled) }

    fun connect(base: HttpUrl) {
        stop()
        val changed = current.origin != base
        if (changed) mutable.value = PlannerState(origin = base)
        else update { copy(page = Page.PLAN, caps = null) }
        service = agentService(base, PrivateSession(getApplication(), base))
        prefs.edit().putString("url", base.toString()).apply()
        runTask {
            val caps = api.config()
            update { copy(caps = caps, draft = draft.authorized(caps)) }
            val id = prefs.getString(pendingKey, null)
            if (id != null && current.page == Page.PLAN) {
                try {
                    val result = api.get(id)
                    previous = Page.PLAN
                    observe(result)
                } catch (e: HttpException) {
                    if (e.code() != 404) throw e
                    prefs.edit().remove(pendingKey).apply()
                }
            }
        }
    }

    fun settings() {
        beforeSettings = current.page
        stop()
        update { copy(page = Page.SERVICE) }
    }

    fun home(b: Brief? = null) {
        stop()
        update {
            copy(
                page = Page.PLAN,
                draft = b ?: draft,
                outing = null,
                invitation = null,
                link = null,
            )
        }
    }

    fun back() {
        when (current.page) {
            Page.DETAIL -> if (previous == Page.HISTORY) history() else home()
            Page.SERVICE ->
                when (beforeSettings) {
                    Page.HISTORY -> history()
                    Page.DETAIL -> current.outing?.let { open(it.id) } ?: home()
                    else -> home()
                }
            Page.INVITE -> history()
            else -> home()
        }
    }

    fun history() {
        stop()
        update {
            copy(
                page = Page.HISTORY,
                link = null,
                invitation = null,
                outing = null,
                history = emptyList(),
            )
        }
        if (service == null) return
        runTask {
            val caps = current.caps ?: api.config()
            val list = api.history()
            update { copy(caps = caps, history = list) }
        }
    }

    fun open(id: String) {
        if (current.pending) return
        if (current.page == Page.HISTORY) previous = Page.HISTORY
        runTask {
            val item = api.get(id)
            update { copy(link = null, conversation = emptyList()) }
            observe(item)
        }
    }

    private suspend fun observe(first: Outing) {
        var result = first
        val id = result.id
        update { copy(page = Page.DETAIL, outing = result, draft = result.brief) }
        var polls = 0
        while (result.running) {
            if (polls++ >= 120) {
                update { copy(info = "规划时间较长，请从我的行程刷新进度") }
                return
            }
            delay(if (polls <= 6) 900L else 2000L)
            result = api.get(id)
            update { copy(outing = result) }
        }
        if (prefs.getString(pendingKey, null) == id) prefs.edit().remove(pendingKey).apply()
    }

    fun create(brief: Brief = current.draft, replace: String? = null, change: String? = null) {
        val caps = current.caps ?: return settings()
        if (current.pending) return
        brief.validation()?.let {
            message(it)
            return
        }
        val item = current.outing
        val request =
            CreatePlan(
                if (replace == null) brief.authorized(caps) else brief,
                current.memory,
                if (replace == null) null else item?.id,
                replace,
            )
        val turns = if (change == null) emptyList() else (current.conversation + change).takeLast(4)
        if (current.page == Page.PLAN) previous = Page.PLAN
        runTask {
            // Replaying an interrupted POST uses exactly the same idempotency key.
            val result = api.create(request)
            prefs.edit().putString(pendingKey, request.id).apply()
            update { copy(link = null, conversation = turns) }
            observe(result)
        }
    }

    fun remove(id: String?) {
        stop()
        runTask {
            if (id == null) api.clear() else api.delete(id)
            if (id == null || prefs.getString(pendingKey, null) == id)
                prefs.edit().remove(pendingKey).apply()
            update {
                copy(
                    page = Page.HISTORY,
                    outing = null,
                    link = null,
                    history = emptyList(),
                    conversation = emptyList(),
                    draft = Brief(),
                )
            }
            val items = api.history()
            update { copy(history = items, info = if (id == null) "所有行程已清空" else "已删除行程和关联邀请") }
        }
    }

    fun vote(value: Int) {
        val item = current.outing ?: return
        val next = if (item.reaction == value) 0 else value
        runTask {
            api.vote(item.id, next)
            update {
                copy(
                    outing = item.copy(reaction = next),
                    info = if (next == 0) "已取消评价" else "已记录，可在规划时选择参考评价",
                )
            }
        }
    }

    fun share() {
        val item = current.outing ?: return
        runTask(false) {
            val token = api.share(item.id)
            val url = "${current.origin}#invite/${token.key}"
            require(inviteKey(url, current.origin!!) != null)
            update { copy(link = url, outing = item.copy(shared = true)) }
        }
    }

    fun revoke() {
        val item = current.outing ?: return
        runTask {
            api.revoke(item.id)
            update { copy(link = null, outing = item.copy(shared = false), info = "邀请已撤销") }
        }
    }

    fun resolve(text: String) {
        val base = current.origin ?: return settings()
        val key = inviteKey(text, base) ?: return message("请粘贴当前佳期服务生成的完整邀请链接")
        runTask {
            val shared = api.resolve(Invitation(key))
            update { copy(page = Page.INVITE, invitation = shared) }
        }
    }
}
