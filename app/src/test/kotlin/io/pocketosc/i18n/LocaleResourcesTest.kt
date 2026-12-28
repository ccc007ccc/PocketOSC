package io.pocketosc.i18n

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.w3c.dom.Element

class LocaleResourcesTest {
    private fun elements(path: String): List<Element> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res", path))
        val children = document.documentElement.childNodes
        return (0 until children.length).mapNotNull { children.item(it) as? Element }
    }

    private fun strings(dir: String) = File("src/main/res", dir).listFiles()!!.asSequence()
        .filter { it.extension == "xml" }
        .flatMap { elements("$dir/${it.name}") }
        .filter { (it.tagName == "string" || it.tagName == "string-array") &&
            it.getAttribute("translatable") != "false" }
        .associate { element ->
            val items = element.getElementsByTagName("item")
            val values = if (element.tagName == "string-array")
                List(items.length) { items.item(it).textContent } else listOf(element.textContent)
            element.getAttribute("name") to values
        }

    private val format = Regex("""%%|%(?:\d+[$])?[-#+0,(]*\d*(?:\.\d+)?[a-zA-Z]""")
    private fun placeholders(values: List<String>) = values.map { value ->
        format.findAll(value).map { it.value }.sorted().toList()
    }

    @Test fun catalogCountsUseLocalPluralFormsAndKeepTheCount() {
        for (dir in listOf("values") + LocalePreferences.choices.keys.map {
            "values-" + Locale.forLanguageTag(it).language
        }) {
            val resource = elements("$dir/online.xml").single {
                it.tagName == "plurals" && it.getAttribute("name") == "online_account_fetched"
            }
            val items = resource.getElementsByTagName("item")
            val forms = List(items.length) { items.item(it) as Element }.associate {
                it.getAttribute("quantity") to it.textContent
            }
            val expected = if (dir == "values-en") setOf("one", "other") else setOf("other")
            assertEquals(dir, expected, forms.keys)
            for ((quantity, text) in forms) {
                assertEquals("$dir $quantity", listOf(listOf("%1\$d")), placeholders(listOf(text)))
            }
        }
    }

    @Test fun androidAndAppOfferTheSameLanguages() {
        val android = elements("xml/locales_config.xml").map { it.getAttribute("android:name") }
        assertEquals(LocalePreferences.choices.keys.toList(), android)
    }

    @Test fun eachLanguagePreservesFormatsAndArrayIndexes() {
        val base = strings("values")
        for (tag in LocalePreferences.choices.keys) {
            val localized = strings("values-" + Locale.forLanguageTag(tag).language)
            assertEquals(tag, base.keys, localized.keys)
            for ((name, values) in base) {
                val translation = localized.getValue(name)
                assertFalse("$tag $name", translation.any { it.isBlank() })
                assertEquals("$tag $name", placeholders(values), placeholders(translation))
            }
            if (tag == "zh-Hans") assertEquals(base, localized)
        }
    }
}
