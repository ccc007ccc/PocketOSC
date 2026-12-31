package io.pocketosc.extensions

import io.pocketosc.R

internal fun InstallationNotice.messageId(): Int = when (this) {
    InstallationNotice.INSTALLED -> R.string.extensions_install_success
    InstallationNotice.REMOVED -> R.string.extensions_removed
    InstallationNotice.CANCELLED -> R.string.extensions_install_cancelled
    InstallationNotice.SAVED -> R.string.online_account_saved
    InstallationNotice.FAILED -> R.string.extensions_install_failed
    InstallationNotice.MODEL_READY -> R.string.extensions_model_ready
    InstallationNotice.RUNTIME_ERROR -> R.string.extensions_runtime_error
    InstallationNotice.MODEL_ERROR -> R.string.extensions_model_error
    InstallationNotice.ACCOUNT_ERROR -> R.string.extensions_account_error
    InstallationNotice.SHARED -> R.string.sharing_busy
    InstallationNotice.NO_HANDLER -> R.string.extensions_no_handler
}
