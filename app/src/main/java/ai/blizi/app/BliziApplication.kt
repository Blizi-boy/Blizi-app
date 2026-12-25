package ai.blizi.app

import ai.blizi.core.common.BliziInfo
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BliziApplication : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            container.log.info("App", "${BliziInfo.NAME} ${BliziInfo.VERSION} (Phase ${BliziInfo.PHASE}) started")
        }
    }
}
