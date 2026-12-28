package io.pocketosc.online

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A saved account is not a route. Explicit consents exist only in the current phone session. */
internal class ModelRouting(
    val accounts: OnlineModels,
    private val busy: () -> Boolean,
    private val changed: (speechLocal: Boolean, textLocal: Boolean) -> Unit,
) {
    var speech by mutableStateOf<OnlineProfile?>(null)
        private set
    var translation by mutableStateOf<OnlineProfile?>(null)
        private set
    val accountsRevision get() = accounts.revision
    val online get() = speech != null || translation != null
    val editable get() = !accounts.editing && !busy()

    fun forTask(recognition: Boolean) = if (recognition) speech else translation

    fun available(recognition: Boolean) = OnlineProvider.entries.map(accounts::profile).filter { profile ->
        accounts.hasKey(profile) && profile.configuredFor(recognition)
    }

    /** Re-check the exact displayed host, protocol and model after the user confirms. */
    fun select(recognition: Boolean, profile: OnlineProfile?): Boolean {
        if (!editable || profile != null && profile !in available(recognition)) return false
        if (forTask(recognition) == profile) return true
        if (recognition) speech = profile else translation = profile
        changed(speech == null, translation == null)
        return true
    }

    /** After the paired offline selection succeeds it may still be unloading the old engine. */
    fun returnToLocal(recognition: Boolean) {
        if (forTask(recognition) == null) return
        if (recognition) speech = null else translation = null
        changed(speech == null, translation == null)
    }

    fun accountChanged(provider: OnlineProvider) {
        if (speech?.provider != provider && translation?.provider != provider) return
        if (speech?.provider == provider) speech = null
        if (translation?.provider == provider) translation = null
        changed(speech == null, translation == null)
    }

    fun clear() {
        if (!online) return
        speech = null
        translation = null
        changed(true, true)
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
