package com.screenlingua.app.data.model

import com.google.mlkit.nl.translate.TranslateLanguage
import java.util.Locale

data class LanguageOption(
    val code: String,
    val displayName: String,
    val nativeName: String,
    val isDownloaded: Boolean = false,
    val isDownloading: Boolean = false
)

object SupportedLanguages {

    val all: List<LanguageOption> by lazy {
        TranslateLanguage.getAllLanguages()
            .map { code ->
                val locale = Locale.forLanguageTag(code)
                val display = locale.getDisplayLanguage(Locale.ENGLISH)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ENGLISH) else it.toString() }
                val native = locale.getDisplayLanguage(locale)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
                LanguageOption(
                    code = code,
                    displayName = display.ifBlank { code.uppercase(Locale.ENGLISH) },
                    nativeName = native.ifBlank { display }
                )
            }
            .sortedBy { it.displayName }
    }

    fun displayNameFor(code: String): String {
        return all.firstOrNull { it.code == code }?.displayName
            ?: Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ENGLISH) else it.toString() }
                .ifBlank { code.uppercase(Locale.ENGLISH) }
    }
}
