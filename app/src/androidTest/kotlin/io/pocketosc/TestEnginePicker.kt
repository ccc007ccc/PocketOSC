package io.pocketosc

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityOptionsCompat
import java.io.File

/** Give the real OpenDocument callback a private, pending content URI.
 * No file picker, display capture, storage permission or external provider interaction. */
@RequiresApi(29)
internal class TestEnginePicker(private val app: Context) : ActivityResultRegistryOwner {
    @Volatile var launches = 0
        private set
    @Volatile var next: Uri? = null
        private set

    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                                     options: ActivityOptionsCompat?) {
            check(contract is ActivityResultContracts.OpenDocument) { "Unexpected permission or picker request" }
            val selected = next
            Handler(Looper.getMainLooper()).post {
                dispatchResult(requestCode, if (selected == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                    selected?.let { Intent().setData(it) })
                launches++
            }
        }
    }

    fun selection(archive: File?, action: () -> Unit) {
        check(app.packageName == "io.pocketosc.check")
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "PocketOSC-fixture-${System.nanoTime()}.zip")
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output ->
                if (archive == null) output.write(byteArrayOf(1, 2, 3)) else archive.inputStream().use { it.copyTo(output) }
            }
            next = uri
            action()
        } finally {
            next = null
            check(resolver.delete(uri, null, null) == 1)
        }
    }
}
