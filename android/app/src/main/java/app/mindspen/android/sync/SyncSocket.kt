package app.mindspen.android.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import app.mindspen.android.api.ApiClient
import app.mindspen.android.auth.SessionStore
import app.mindspen.android.core.AppJson

/**
 * Kanał powiadomień /sync/ws, otwarty tylko gdy aplikacja jest na ekranie (api/README.md, rozdział 6.4).
 * Każde „changed” uruchamia synchronizację; po zerwaniu łączy się ponownie z rosnącym opóźnieniem.
 */
class SyncSocket(
    private val http: OkHttpClient,
    private val session: SessionStore,
    private val api: ApiClient,
    private val scheduler: SyncScheduler,
    private val scope: CoroutineScope,
) : DefaultLifecycleObserver {

    @Volatile private var socket: WebSocket? = null
    @Volatile private var foreground = false
    @Volatile private var attempt = 0

    override fun onStart(owner: LifecycleOwner) {
        foreground = true
        connect()
        scheduler.syncNow()
    }

    override fun onStop(owner: LifecycleOwner) {
        foreground = false
        disconnect()
    }

    @Synchronized
    fun connect() {
        val s = session.current() ?: return
        if (!foreground || socket != null) return
        val url = s.serverUrl.replaceFirst(Regex("^http"), "ws") + "/api/v1/sync/ws"
        socket = http.newWebSocket(Request.Builder().url(url).build(), Listener())
    }

    @Synchronized
    fun disconnect() {
        socket?.close(1000, null)
        socket = null
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val token = session.current()?.accessToken ?: return run { webSocket.close(1000, null) }
            webSocket.send("""{"type":"auth","accessToken":"$token"}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val type = runCatching { AppJson.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content }.getOrNull()
            when (type) {
                "ready" -> {
                    attempt = 0
                    scheduler.syncNow()
                }
                "changed" -> scheduler.syncNow()
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, null)
            closed(webSocket, code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = closed(webSocket, null)

        private fun closed(webSocket: WebSocket, code: Int?) {
            synchronized(this@SyncSocket) { if (socket === webSocket) socket = null }
            if (!foreground || session.current() == null) return
            scope.launch {
                if (code == 4401) runCatching { api.refreshNow() } // token wygasł — odświeżamy i próbujemy znowu
                delay(minOf(60_000L, 1_000L shl minOf(attempt, 6)))
                attempt++
                connect()
            }
        }
    }
}
