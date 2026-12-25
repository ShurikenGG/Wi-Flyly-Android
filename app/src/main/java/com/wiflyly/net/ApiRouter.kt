package com.wiflyly.net

import com.wiflyly.Core
import org.json.JSONObject

/** Routes for protocol v1. Unpaired devices may only reach info and pairing. */
class ApiRouter {
    fun handle(req: Request): Reply {
        val route = "${req.method} ${req.path}"
        return when {
            route == "GET /v1/info" -> Reply.json(JSONObject().put("id", Core.identity.id)
                .put("name", Core.settings.deviceName).put("os", "android").put("protocolVersion", Protocol.VERSION))
            route == "POST /v1/pair/start" -> Core.pairing.start(req)
            route == "POST /v1/pair/reveal" -> Core.pairing.reveal(req)
            route == "POST /v1/pair/confirm" -> Core.pairing.confirm(req)
            !Core.trust.isPaired(req.peerId) -> Reply.status(403)
            route == "POST /v1/clipboard" -> Core.engine.receiveClipboard(req)
            route == "POST /v1/transfers" -> Core.engine.offer(req)
            req.path.startsWith("/v1/transfers/") ->
                Core.engine.handle(req, req.path.removePrefix("/v1/transfers/").split('/'))
            else -> Reply.status(404)
        }
    }
}
