package com.wiflyly

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.wiflyly.data.History
import com.wiflyly.data.Settings
import com.wiflyly.data.TrustStore
import com.wiflyly.net.ApiRouter
import com.wiflyly.net.Discovery
import com.wiflyly.net.HttpServer
import com.wiflyly.net.Identity
import com.wiflyly.net.Pairing
import com.wiflyly.net.Peer
import com.wiflyly.net.Protocol
import com.wiflyly.net.WebPortal
import com.wiflyly.storage.MediaStoreSaver
import com.wiflyly.transfer.TransferEngine
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/** A question for the user. [code] is set for pairing prompts. */
class Prompt(val id: String, val peerName: String, val code: String?, val detail: String,
             val onAnswer: (accept: Boolean, remember: Boolean) -> Unit)

/** Process-wide object graph. Networking runs on [io]; the UI listens for [changed]. */
object Core {
    lateinit var app: Context
        private set
    lateinit var settings: Settings
    lateinit var trust: TrustStore
    lateinit var history: History
    lateinit var saver: MediaStoreSaver

    val identity by lazy { Identity() }
    val engine by lazy { TransferEngine() }
    val pairing by lazy { Pairing() }
    val portal by lazy { WebPortal() }
    val discovery by lazy {
        Discovery(identity.id, { settings.deviceName }, ::changed) { trust.seen(it.id, it.host, it.port) }
    }

    val io = Executors.newCachedThreadPool()
    val main = Handler(Looper.getMainLooper())
    val prompts = CopyOnWriteArrayList<Prompt>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private var server: HttpServer? = null

    @Volatile var running = false
        private set
    @Volatile var error: String? = null

    fun init(context: Context) {
        app = context.applicationContext
        settings = Settings(app)
        trust = TrustStore(app)
        history = History(app)
        saver = MediaStoreSaver(app) { settings.flatMode }
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    fun changed() {
        main.post { listeners.forEach { it() } }
    }

    fun toast(text: String) {
        main.post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
    }

    fun ask(prompt: Prompt, timeoutMs: Long = 60_000) {
        prompts.add(prompt)
        main.postDelayed({ answer(prompt.id, false, false) }, timeoutMs)
        changed()
    }

    fun answer(id: String, accept: Boolean, remember: Boolean) {
        val prompt = prompts.firstOrNull { it.id == id } ?: return
        if (prompts.remove(prompt)) {
            prompt.onAnswer(accept, remember)
            changed()
        }
    }

    /** Current address of a device: discovery first, then where a trusted device was last seen. */
    fun address(id: String): Peer? = discovery.peer(id)
        ?: trust.get(id)?.takeIf { it.host.isNotEmpty() }?.let { Peer(id, it.name, it.os, it.host, it.port, 0) }

    @Synchronized
    fun startNetwork() {
        if (running) return
        try {
            val socket = identity.tls.serverSocketFactory.createServerSocket() as SSLServerSocket
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(Protocol.API_PORT))
            socket.needClientAuth = true
            socket.enabledProtocols = arrayOf("TLSv1.3")
            val router = ApiRouter()
            server = HttpServer(socket, { identity.peerId((it as SSLSocket).session) }, router::handle).also { it.start() }
            running = true
            error = null
        } catch (e: Exception) {
            error = "Could not listen on port ${Protocol.API_PORT}: ${e.message}"
        }
        try {
            discovery.start()
        } catch (e: Exception) {
            error = "Discovery failed: ${e.message}. Check the local network permission."
        }
        changed()
    }

    @Synchronized
    fun stopNetwork() {
        running = false
        portal.stop()
        engine.pauseAll()
        discovery.stop()
        server?.stop()
        server = null
        changed()
    }

    fun connectManual(host: String, port: Int, expectedId: String? = null) {
        io.execute {
            try {
                val client = com.wiflyly.net.HttpClient(identity)
                client.open(host, port, expectedId).use { socket ->
                    val id = identity.peerId(socket.session)
                    val out = socket.getOutputStream()
                    client.writeHead(out, "GET", "/v1/info", host, 0, "application/json")
                    out.flush()
                    val info = client.read(socket).json()
                    discovery.addManual(Peer(id, info.optString("name", host), info.optString("os"), host, port,
                        System.currentTimeMillis()))
                }
            } catch (e: Exception) {
                toast("Could not reach $host:$port. ${e.message}")
            }
        }
    }

}
