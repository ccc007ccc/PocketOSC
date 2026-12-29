package org.pocketosc.extension.demo

import android.app.Activity
import android.os.Bundle
import android.widget.Button

/** A user-initiated entry point for devices that restrict cold service starts. */
class DictionaryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(Button(this).apply {
            setText(R.string.dictionary_ready)
            setOnClickListener { finish() }
        })
    }
}
