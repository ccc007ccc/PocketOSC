package io.pocketosc.online

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.sharing.ModelPeer

/** Remember confirmed choices separately. Restoring a selection never opens a microphone,
 * enables chat translation, resumes a live session or contacts a provider. */
internal class ModelRouting(
    val accounts: OnlineModels,
    private val busy: () -> Boolean,
    private val changed: (speechLocal: Boolean, textLocal: Boolean) -> Unit,
) {
    private data class Route(val cloud: OnlineProfile? = null, val peer: ModelPeer? = null) {
        val local get() = cloud == null && peer == null
    }
    private var asr by mutableStateOf(Route())
    private var mt by mutableStateOf(Route())
    val speech get() = asr.cloud
    val translation get() = mt.cloud
    fun peer(recognition: Boolean) = if (recognition) asr.peer else mt.peer
    fun local(recognition: Boolean) = if (recognition) asr.local else mt.local
    val shared get() = asr.peer != null || mt.peer != null
    val external get() = shared || online
    val accountsRevision get() = accounts.revision
    val online get() = speech != null || translation != null
    val editable get() = !accounts.editing && !busy()
    var storageFailure by mutableStateOf(false)

    init {
        val saved = accounts.selected
        fun restore(provider: OnlineProvider?, recognition: Boolean) = provider?.let(accounts::profile)?.takeIf {
            it.configuredFor(recognition) && accounts.hasKey(it)
        }
        asr = Route(restore(saved.speech, true))
        mt = Route(restore(saved.text, false))
        if (saved != SelectedProviders(speech?.provider, translation?.provider)) {
            persist(asr, mt)
        }
    }

    // All paths (consent, local model changes and account invalidation) commit the
    // pair together. A storage error must never turn a local task into a paid one.
    private fun persist(recognition: Route, text: Route): Boolean {
        try {
            // A LAN grant belongs only to the live, explicitly verified connection.
            accounts.selected = SelectedProviders(recognition.cloud?.provider, text.cloud?.provider)
        } catch (failure: OnlineException) {
            if (failure.reason != OnlineError.STORAGE) throw failure
            asr = Route()
            mt = Route()
            storageFailure = true
            return false
        }
        asr = recognition
        mt = text
        storageFailure = false
        return true
    }

    private fun update(recognition: Route, text: Route): Boolean {
        if (recognition == asr && text == mt) return true
        val saved = if (recognition.cloud == speech && text.cloud == translation) {
            asr = recognition
            mt = text
            true
        } else persist(recognition, text)
        changed(asr.local, mt.local)
        return saved
    }

    fun selectPeer(peer: ModelPeer, recognition: Boolean, text: Boolean): Boolean {
        if (!editable || !recognition && !text || recognition && !peer.offer.available(true) ||
            text && !peer.offer.available(false)) return false
        val remote = Route(peer = peer)
        return update(if (recognition) remote else asr, if (text) remote else mt)
    }

    fun forTask(recognition: Boolean) = if (recognition) speech else translation

    fun available(recognition: Boolean) = OnlineProvider.entries.map(accounts::profile).filter { profile ->
        accounts.hasKey(profile) && profile.configuredFor(recognition)
    }

    /** Re-check the exact displayed host, protocol and model after the user confirms. */
    fun select(recognition: Boolean, profile: OnlineProfile?): Boolean {
        if (!editable || profile != null && profile !in available(recognition)) return false
        return if (recognition) update(Route(profile), mt) else update(asr, Route(profile))
    }

    /** After the paired offline selection succeeds it may still be unloading the old engine. */
    fun returnToLocal(recognition: Boolean) {
        if (recognition) update(Route(), mt) else update(asr, Route())
    }

    fun accountChanged(provider: OnlineProvider) {
        update(if (speech?.provider == provider) Route() else asr, if (translation?.provider == provider) Route() else mt)
    }

    fun clear() {
        update(Route(), Route())
    }
}

internal fun OnlineProfile.model(recognition: Boolean) = if (recognition) speechModel else translationModel

/** Only fixed messages reach a phone or web status. Never expose transport errors or provider bodies. */
internal fun OnlineException.notice(): String = when (reason) {
    OnlineError.KEY_REQUIRED, OnlineError.INVALID_KEY, OnlineError.AUTH, OnlineError.STORAGE ->
        "在线服务认证失败，请检查密钥、区域和权限。"
    OnlineError.PAYMENT -> "在线服务余额不足，请检查账号或改用本机模型。"
    OnlineError.PARAMETERS -> "在线请求格式不匹配，请检查模型 ID 和接口类型。"
    OnlineError.TOO_LARGE -> "在线请求过大，请缩短文字或语音片段。"
    OnlineError.RATE_LIMIT -> "在线请求过于频繁或超出配额，请稍后重试。"
    OnlineError.REJECTED -> "在线请求受限，请检查账号额度和模型权限。"
    OnlineError.TLS, OnlineError.REDIRECT -> "无法确认在线服务地址，请检查域名和证书。"
    OnlineError.NETWORK, OnlineError.TIMEOUT, OnlineError.SERVER -> "在线服务连接失败或超时，请稍后重试。"
    OnlineError.NO_SPEECH -> "未识别出语音，或识别超时。"
    OnlineError.INVALID_MODEL, OnlineError.NOT_FOUND -> "找不到在线模型，请检查接口与模型 ID。"
    else -> "在线服务返回异常，已停止请求。请检查地址和接口。"
}
