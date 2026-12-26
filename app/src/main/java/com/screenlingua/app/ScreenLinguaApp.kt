package com.screenlingua.app

import android.app.Application
import com.screenlingua.app.data.SettingsRepository
import com.screenlingua.app.translation.ModelManager
import com.screenlingua.app.translation.TranslationCache
import com.screenlingua.app.translation.TranslationEngine

/**
 * Application entry point holding app-scoped singletons shared cleanly between
 * the Compose Settings UI and [com.screenlingua.app.service.FloatingTranslatorService].
 */
class ScreenLinguaApp : Application() {

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var modelManager: ModelManager
        private set

    lateinit var translationCache: TranslationCache
        private set

    lateinit var translationEngine: TranslationEngine
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(applicationContext)
        modelManager = ModelManager()
        translationCache = TranslationCache()
        translationEngine = TranslationEngine(
            modelManager = modelManager,
            cache = translationCache
        )
    }
}
