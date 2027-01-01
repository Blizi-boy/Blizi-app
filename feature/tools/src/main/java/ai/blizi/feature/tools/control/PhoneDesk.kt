package ai.blizi.feature.tools.control

import android.content.Context
import android.graphics.Rect

/** Per-screen desk: holds reader, executor, screenshots, and a host provider. */
class PhoneDesk(    private val context: Context,
    val session: PhoneUseSession,
    private val reader: ScreenReader,
    private val host: suspend () -> PhoneHost?,
) : ScriptPhone {
    internal val screenshots = PhoneScreenshots()
    internal val executor = PhoneExecutor(context, session, reader)

    override fun begin(chatId: String) = session.begin(chatId)

    override fun say(caption: String) = session.say(caption)

    override suspend fun read(say: String?, detailed: Boolean, find: ElementSelector?): ScreenReading? {
        val active = host() ?: return null
        session.say(say ?: "looking at the screen")
        return executor.read(active, detailed, find)
    }

    suspend fun readPage(say: String?): String? {
        val active = host() ?: return null
        session.say(say ?: "reading the page")
        return executor.page(active)
    }

    suspend fun screenshot(region: ScreenRegion, marks: Boolean, say: String? = null): ScreenshotResult {
        val active = host() ?: return ScreenshotResult.Failed(PhoneControl.NOT_CONNECTED)
        session.say(say ?: "taking a screenshot")
        val numbered = if (marks) reader.snapshot(active).also { reader.markShown(it, session.chatId.value) }.elements else emptyList()
        val area = when (region) {
            ScreenRegion.Full -> null
            is ScreenRegion.Area -> Rect(region.x, region.y, region.x + region.width, region.y + region.height)
            is ScreenRegion.Element -> {
                val element = reader.shown?.elements?.getOrNull(region.number - 1)
                    ?: return ScreenshotResult.Failed("No element [${region.number}] on the last screen, read it again with phone_screen")
                element.bounds.toRect().apply { inset(-16, -16) }
            }
        }
        return session.withOverlayHidden { screenshots.capture(active, area, numbered) }
    }

    override suspend fun run(request: PhoneRequest): PhoneReport? = run(request, guard = null)

    suspend fun run(request: PhoneRequest, guard: ActionGuard?): PhoneReport? = host()?.let { executor.run(it, request, guard) }

    suspend fun awaitCondition(condition: WaitCondition, timeoutMs: Long): WaitOutcome? =
        host()?.let { executor.waiter.await(it, condition, timeoutMs) }
}

/** A scriptable phone (for context-aware tool execution). */
interface ScriptPhone {
    fun begin(chatId: String)
    fun say(caption: String)
    suspend fun read(say: String?, detailed: Boolean, find: ElementSelector?): ScreenReading?
}
