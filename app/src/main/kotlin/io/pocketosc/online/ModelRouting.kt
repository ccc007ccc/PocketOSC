package io.pocketosc.online

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.sharing.ModelPeer
import io.pocketosc.extensions.ExtensionRecord
import io.pocketosc.extensions.ExtensionRouting
import io.pocketosc.extensions.ExtensionRuntime
import io.pocketosc.extensions.ExtensionSource

/** One resolved destination per task. A missing or disabled extension still owns its route. */
internal sealed interface ModelRoute {
    data object Local : ModelRoute
    data class Cloud(val profile: OnlineProfile) : ModelRoute
    data class Shared(val peer: ModelPeer) : ModelRoute
    data class Extension(val id: String, val record: ExtensionRecord?) : ModelRoute {
        val lan get() = record?.source == ExtensionSource.LAN || id.startsWith("lan:")
        val cloud get() = record?.manifest?.runtimes?.contains(ExtensionRuntime.CLOUD) == true
    }
}

/** Remember confirmed choices separately. Restoring a selection never opens a microphone,
 * enables chat translation, resumes a live session or contacts a provider. */
internal class ModelRouting(
    val accounts: OnlineModels,
    private val busy: () -> Boolean,
    private val extensions: ExtensionRouting? = null,
    private val changed: (speechLocal: Boolean, textLocal: Boolean) -> Unit,
) {
    private var asr by mutableStateOf<ModelRoute>(ModelRoute.Local)
    private var mt by mutableStateOf<ModelRoute>(ModelRoute.Local)
    private fun stored(recognition: Boolean) = if (recognition) asr else mt
    fun current(recognition: Boolean): ModelRoute {
        val overrides = extensions ?: return stored(recognition)
        val choice = if (recognition) overrides.speech else overrides.translation
        val id = choice.extensionId ?: return stored(recognition)
        return ModelRoute.Extension(id, overrides.record(id))
    }
    fun extension(recognition: Boolean) = current(recognition) as? ModelRoute.Extension
    fun forTask(recognition: Boolean) = (current(recognition) as? ModelRoute.Cloud)?.profile
    val speech get() = forTask(true)
    val translation get() = forTask(false)
    fun peer(recognition: Boolean) = (current(recognition) as? ModelRoute.Shared)?.peer
    fun local(recognition: Boolean) = current(recognition) === ModelRoute.Local
    fun cloud(recognition: Boolean) = forTask(recognition) != null || extension(recognition)?.cloud == true
    fun lan(recognition: Boolean) = peer(recognition) != null || extension(recognition)?.lan == true
    val shared get() = peer(true) != null || peer(false) != null
    val external get() = !local(true) || !local(false)
    val accountsRevision get() = accounts.revision
    val online get() = cloud(true) || cloud(false)
    val editable get() = !accounts.editing && !busy()
    var storageFailure by mutableStateOf(false)

    init {
        val saved = accounts.selected
        fun restore(provider: OnlineProvider?, recognition: Boolean) = provider?.let(accounts::profile)?.takeIf {
            it.configuredFor(recognition) && accounts.hasKey(it)
        }
        asr = official(restore(saved.speech, true))
        mt = official(restore(saved.text, false))
        if (saved != providers(asr, mt)) persist(asr, mt)
    }

    private fun official(profile: OnlineProfile?) = profile?.let(ModelRoute::Cloud) ?: ModelRoute.Local
    private fun ModelRoute.provider() = (this as? ModelRoute.Cloud)?.profile?.provider
    private fun providers(speech: ModelRoute, text: ModelRoute) = SelectedProviders(speech.provider(), text.provider())

    private fun persist(speech: ModelRoute, text: ModelRoute): Boolean {
        try {
            accounts.selected = providers(speech, text)
        } catch (failure: OnlineException) {
            if (failure.reason != OnlineError.STORAGE) throw failure
            asr = ModelRoute.Local
            mt = ModelRoute.Local
            storageFailure = true
            return false
        }
        storageFailure = false
        return true
    }

    // Only an explicit user choice can displace an extension. Invalidation of an
    // underlying account never silently changes which engine receives data.
    private fun update(speech: ModelRoute, text: ModelRoute, chooseSpeech: Boolean = false,
                       chooseText: Boolean = false): Boolean {
        val updated = speech != asr || text != mt
        val changedProviders = providers(speech, text) != providers(asr, mt)
        if (changedProviders && !persist(speech, text)) {
            changed(local(true), local(false))
            return false
        }
        val cleared = chooseSpeech && extension(true) != null || chooseText && extension(false) != null
        if (cleared && extensions?.useOfficial(chooseSpeech, chooseText) != true) {
            // The override is still in force. Roll back the underlying provider choice as well.
            if (changedProviders && !persist(asr, mt)) changed(local(true), local(false))
            return false
        }
        asr = speech
        mt = text
        if (updated || cleared) changed(local(true), local(false))
        return true
    }

    fun selectPeer(peer: ModelPeer, recognition: Boolean, text: Boolean): Boolean {
        if (!editable || !recognition && !text || recognition && !peer.offer.available(true) ||
            text && !peer.offer.available(false)) return false
        val remote = ModelRoute.Shared(peer)
        return update(if (recognition) remote else asr, if (text) remote else mt, recognition, text)
    }

    fun available(recognition: Boolean) = OnlineProvider.entries.map(accounts::profile).filter { profile ->
        accounts.hasKey(profile) && profile.configuredFor(recognition)
    }

    /** Re-check the exact displayed host, protocol and model after the user confirms. */
    fun select(recognition: Boolean, profile: OnlineProfile?): Boolean {
        if (!editable || profile != null && profile !in available(recognition)) return false
        return choose(recognition, official(profile))
    }

    private fun choose(recognition: Boolean, route: ModelRoute) =
        if (recognition) update(route, mt, chooseSpeech = true) else update(asr, route, chooseText = true)

    /** The offline selection may still be unloading its previous model. */
    fun returnToLocal(recognition: Boolean) {
        choose(recognition, ModelRoute.Local)
    }

    fun accountChanged(provider: OnlineProvider) {
        update(if (asr.provider() == provider) ModelRoute.Local else asr,
            if (mt.provider() == provider) ModelRoute.Local else mt)
    }

    fun clear() {
        // A confirmed model change may still be unloading the previous engine.
        update(ModelRoute.Local, ModelRoute.Local, chooseSpeech = true, chooseText = true)
    }
}

internal fun OnlineProfile.model(recognition: Boolean) = if (recognition) speechModel else translationModel

/** Only fixed messages reach a phone or web status. Never expose transport errors or provider bodies. */
internal fun OnlineException.notice(recognition: Boolean = false): String = when (reason) {
    OnlineError.KEY_REQUIRED, OnlineError.INVALID_KEY, OnlineError.AUTH, OnlineError.STORAGE ->
        "在线服务认证失败，请检查密钥、区域和权限。"
    OnlineError.PAYMENT -> "在线服务计费受限，请检查账单、余额和消费上限。"
    OnlineError.PARAMETERS -> when {
        httpStatus == null -> "在线请求格式不匹配，请检查模型 ID 和接口类型。"
        recognition -> "语音识别请求被拒绝（HTTP $httpStatus）。请检查音频格式和识别接口。"
        else -> "文字翻译请求被拒绝（HTTP $httpStatus）。请检查翻译模型和目标语言。"
    }
    OnlineError.TOO_LARGE -> "在线请求过大，请缩短文字或语音片段。"
    OnlineError.RATE_LIMIT -> "在线请求过于频繁或超出配额，请稍后重试。"
    OnlineError.REJECTED -> "服务商拒绝了请求，请检查模型权限和内容限制。"
    OnlineError.TLS, OnlineError.REDIRECT -> "无法确认在线服务地址，请检查域名和证书。"
    OnlineError.NETWORK, OnlineError.TIMEOUT, OnlineError.SERVER -> "在线服务连接失败或超时，请稍后重试。"
    OnlineError.NO_SPEECH -> "未识别出语音，或识别超时。"
    OnlineError.INVALID_MODEL, OnlineError.NOT_FOUND -> when {
        httpStatus != null && recognition -> "找不到语音识别接口或模型（HTTP $httpStatus）。请核对识别模型 ID。"
        httpStatus != null -> "找不到文字翻译接口或模型（HTTP $httpStatus）。请核对翻译模型 ID。"
        recognition -> "请检查语音识别模型 ID，并选用同步识别接口。"
        else -> "找不到在线模型，请检查接口与模型 ID。"
    }
    else -> "在线服务返回异常，已停止请求。请检查地址和接口。"
}
