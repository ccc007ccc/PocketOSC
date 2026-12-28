package io.pocketosc

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import java.io.OutputStream

/** Give the real OpenDocument callback a private, pending content URI.
 * No file picker, display capture, storage permission or external provider interaction. */
@RequiresApi(29)
internal class TestDocumentPicker(private val app: Context) : ActivityResultRegistryOwner {
    @Volatile var launches = 0
        private set
    @Volatile var next: Uri? = null
        private set

    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                                     options: ActivityOptionsCompat?) {
            val intent = contract.createIntent(app, input)
            check(contract is ActivityResultContracts.OpenDocument) { "Unexpected permission or picker request" }
            if (intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.contains("image/*") == true) {
                check(intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
                check(intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION == 0)
            }
            val selected = next
            Handler(Looper.getMainLooper()).post {
                dispatchResult(requestCode, if (selected == null) Activity.RESULT_CANCELED else Activity.RESULT_OK,
                    selected?.let { Intent().setData(it) })
                launches++
            }
        }
    }

    fun selection(archive: File?, action: () -> Unit) = document("zip", "application/zip", action) { output ->
        if (archive == null) output.write(byteArrayOf(1, 2, 3)) else archive.inputStream().use { it.copyTo(output) }
    }

    fun image(corrupt: Boolean = false, blank: Boolean = false, action: () -> Unit) =
        document("jpg", "image/jpeg", action) { output ->
            if (corrupt) output.write(byteArrayOf(1, 2, 3))
            else {
                val frame = if (blank) Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
                    else ReplayChecks.publicClip(app).use { checkNotNull(it.getFrameAtIndex(21)) }
                try { check(frame.compress(Bitmap.CompressFormat.JPEG, 96, output)) }
                finally { frame.recycle() }
            }
        }

    private fun document(extension: String, mime: String, action: () -> Unit, write: (OutputStream) -> Unit) {
        check(app.packageName == "io.pocketosc.check")
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "PocketOSC-fixture-${System.nanoTime()}.$extension")
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use(write)
            next = uri
            action()
        } finally {
            next = null
            check(resolver.delete(uri, null, null) == 1)
        }
    }
}
