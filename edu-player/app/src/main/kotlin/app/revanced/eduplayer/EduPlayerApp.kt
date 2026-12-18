package app.revanced.eduplayer

import android.app.Application
import app.revanced.eduplayer.ai.AiDecider
import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.net.RequestManager

/**
 * Application scope. Wires the singletons that back the whole app:
 * settings, the centralized AI request manager (30 RPM budget) and the AI Decider.
 */
class EduPlayerApp : Application() {

    lateinit var settings: SettingsRepository
        private set
    lateinit var requestManager: RequestManager
        private set
    lateinit var aiDecider: AiDecider
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = SettingsRepository(this)
        requestManager = RequestManager(settings)
        aiDecider = AiDecider(this, settings, requestManager)
    }

    companion object {
        lateinit var instance: EduPlayerApp
            private set
    }
}
