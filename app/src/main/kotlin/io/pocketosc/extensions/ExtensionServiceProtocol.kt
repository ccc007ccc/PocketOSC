package io.pocketosc.extensions

/** Stable service declaration used by an external extension APK. The transport can be replaced
 * later while keeping these message meanings unchanged. */
object ExtensionServiceProtocol {
    const val ACTION_BIND = "io.pocketosc.extension.BIND"
    const val EXTRA_EXTENSION_ID = "io.pocketosc.extension.ID"
    const val EXTRA_API_VERSION = "io.pocketosc.extension.API_VERSION"
    const val EXTRA_REQUEST_ID = "io.pocketosc.extension.REQUEST_ID"

    const val OPEN_RECOGNITION = 1
    const val PUSH_AUDIO = 2
    const val FINISH_RECOGNITION = 3
    const val CANCEL_RECOGNITION = 4
    const val TRANSLATE = 5
    const val EVENT_PARTIAL = 101
    const val EVENT_FINAL = 102
    const val EVENT_ERROR = 103
    const val EVENT_TRANSLATION_RESULT = 104
}

data class ExtensionServiceDescriptor(
    val packageName: String,
    val serviceClass: String,
    val apiVersion: Int = EXTENSION_API_VERSION,
    val extensionId: String = packageName,
) {
    init {
        require(packageName.isNotBlank())
        require(serviceClass.isNotBlank())
        require(apiVersion > 0)
        require(extensionId.isNotBlank())
    }
}
