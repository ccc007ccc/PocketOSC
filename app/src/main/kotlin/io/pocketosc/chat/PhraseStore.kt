package io.pocketosc.chat

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException

internal class PhraseStore(private val prefs: SharedPreferences) {
    companion object {
        const val LIMIT = 30
        private const val KEY = "quickPhrases"
    }

    var items by mutableStateOf(read())
        private set

    private fun read(): List<String> = try {
        val json = JSONArray(prefs.getString(KEY, "[]"))
        (0 until json.length()).asSequence().mapNotNull { json.opt(it) as? String }
            .filter { textProblem(it).isEmpty() }.distinct().take(LIMIT).toList()
    } catch (_: JSONException) { emptyList() }

    fun problem(original: String?, value: String): String {
        val phrase = value.trim()
        return when {
            original == null && items.size >= LIMIT -> "最多可以保存 $LIMIT 条常用语。"
            phrase != original && phrase in items -> "这条常用语已经保存。"
            else -> textProblem(phrase)
        }
    }

    fun save(original: String?, value: String): Boolean {
        if (problem(original, value).isNotEmpty() || original != null && original !in items) return false
        val phrase = value.trim()
        write(if (original == null) items + phrase else items.map { if (it == original) phrase else it })
        return true
    }

    fun remove(phrase: String) = write(items - phrase)

    private fun write(value: List<String>) {
        items = value
        prefs.edit { putString(KEY, JSONArray(value).toString()) }
    }
}
