package ai.blizi.app

import ai.blizi.core.common.BliziInfo
import ai.blizi.feature.brain.NvidiaApi
import ai.blizi.feature.voice.FishAudioApi
import android.content.Context
import ai.blizi.core.data.db.BliziDatabase
import ai.blizi.core.data.logs.DatabaseLog
import ai.blizi.core.data.secrets.KeystoreSecretStore
import ai.blizi.core.data.settings.SettingsRepository

/**
 * Manual dependency container (no DI framework yet). Everything is lazy so app startup
 * only touches what the first screen needs.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val settingsRepository: SettingsRepository by lazy {
        SettingsRepository(
            secrets = KeystoreSecretStore(appContext),
            prefs = appContext.getSharedPreferences(SettingsRepository.PREFS_NAME, Context.MODE_PRIVATE),
        )
    }

    private val database: BliziDatabase by lazy { BliziDatabase.create(appContext) }

    /** Implements both BliziLog (write) and LogStore (read/clear). */
    val log: DatabaseLog by lazy {
        DatabaseLog(
            dao = database.logDao(),
            secretSnapshot = { settingsRepository.secretSnapshot() },
        )
    }

    val nvidiaApi: NvidiaApi by lazy { NvidiaApi() }

    val fishAudioApi: FishAudioApi by lazy { FishAudioApi() }
}
