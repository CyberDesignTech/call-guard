package com.wepr.callguard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalizedStringsTest {
    private val resDir: File = listOf("src/main/res", "app/src/main/res")
        .map(::File)
        .first { it.isDirectory }

    private fun keys(file: File): Set<String> =
        Regex("<string\\s+name=\"([^\"]+)\"").findAll(file.readText())
            .map { it.groupValues[1] }
            .toSet()

    @Test
    fun everyAndroidLocaleDefinesAllBaseStringKeys() {
        val base = keys(File(resDir, "values/strings.xml"))
        assertTrue(base.isNotEmpty())
        val nonTranslatable = Regex(
            "<string\\s+name=\"([^\"]+)\"[^>]*translatable=\"false\"",
        ).findAll(File(resDir, "values/strings.xml").readText())
            .map { it.groupValues[1] }
            .toSet()
        for (locale in listOf("uk", "pl", "de", "es", "fr")) {
            val file = File(resDir, "values-$locale/strings.xml")
            assertTrue("${file.path} is missing", file.isFile)
            val missing = (base - nonTranslatable) - keys(file)
            assertEquals("values-$locale misses $missing", emptySet<String>(), missing)
        }
    }
}
