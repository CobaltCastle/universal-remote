package io.github.rakiir.universalremote.protocols

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.github.rakiir.universalremote.core.CommandResult
import io.github.rakiir.universalremote.core.DeviceConnection
import io.github.rakiir.universalremote.core.RemoteDevice
import io.github.rakiir.universalremote.core.net.WakeOnLan
import io.github.rakiir.universalremote.protocols.androidtv.AndroidTvPairing
import io.github.rakiir.universalremote.protocols.androidtv.ProtoMessage
import io.github.rakiir.universalremote.protocols.androidtv.ProtoWriter
import io.github.rakiir.universalremote.protocols.common.PairingResult
import io.github.rakiir.universalremote.protocols.common.TvCredential
import io.github.rakiir.universalremote.protocols.common.div
import io.github.rakiir.universalremote.protocols.common.parseObject
import io.github.rakiir.universalremote.protocols.common.text
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

/** Each brand against a pretend TV that behaves as its protocol describes, over real sockets. */
class TvProtocolsTest {
    private val local = InetAddress.getLoopbackAddress()
    private val received = LinkedBlockingQueue<String>()
    private val cleanup = mutableListOf<Closeable>()
    private val woken = mutableListOf<String>()
    private val registry = ProtocolRegistry(waker = { mac, _ -> woken += mac })

    @After fun tearDown() = cleanup.forEach { it.close() }

    private fun <T : Closeable> T.closeLater() = also { cleanup += it }
    private fun next(): String = received.poll(5, TimeUnit.SECONDS) ?: error("The TV received nothing")
    private fun ProtocolRegistry.device(protocolId: String, paired: PairingResult.Paired): RemoteDevice =
        create(DeviceConnection(protocolId, paired.endpoint, paired.credential.encode())) {}
    private fun PairingResult.paired() = this as? PairingResult.Paired ?: error("Not paired: $this")
    private fun reason(result: Any) = (result as? CommandResult.Failure)?.reason ?: (result as PairingResult.Failed).reason

    private fun http(tls: FakeTvIdentity? = null, handle: (HttpExchange, String) -> Pair<Int, String>): HttpServer {
        val address = InetSocketAddress(local, 0)
        val server = if (tls == null) HttpServer.create(address, 0) else HttpsServer.create(address, 0).apply { httpsConfigurator = HttpsConfigurator(tls.context()) }
        server.createContext("/") { exchange ->
            val (status, body) = handle(exchange, exchange.requestBody.readBytes().decodeToString())
            exchange.sendResponseHeaders(status, body.toByteArray().size.toLong().let { if (it == 0L) -1 else it })
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        cleanup += Closeable { server.stop(0) }
        return server
    }

    // ---- Samsung ----------------------------------------------------------

    private fun samsungInfo(model: String, tokenAuth: Boolean) = http { _, _ ->
        200 to """{"device":{"modelName":"$model","TokenAuthSupport":"$tokenAuth","wifiMac":"a0:b1:c2:d3:e4:f5"}}"""
    }

    private fun samsungRemote(tv: FakeTvIdentity, port: Int = 0, token: () -> String = { "12345678" }) =
        FakeServer(tv.serverSocket(port)) { socket ->
            val ws = FakeWebSocket(socket)
            received += ws.path
            ws.send("""{"event":"ed.edenTV.update","data":{}}""")
            if ("token=revoked" in ws.path) ws.send("""{"event":"ms.channel.unauthorized"}""")
            ws.send("""{"event":"ms.channel.connect","data":{"token":"${token()}"}}""")
            while (true) received += ws.receive()
        }.closeLater()

    @Test fun samsungPairsAndSendsKeys() = runBlocking {
        val tv = samsungRemote(FakeTvIdentity())
        val info = samsungInfo("QN55Q80AAFXZA", tokenAuth = true)
        val ports = TvPorts(samsungTls = tv.port, samsungPlain = info.address.port)
        val paired = TvPairing(ports = ports).start(Protocols.SAMSUNG_TIZEN, local).paired()
        assertEquals("/api/v2/channels/samsung.remote.control?name=VW5pdmVyc2FsIFJlbW90ZQ%3D%3D", next())
        assertEquals("12345678", paired.credential.secret)
        assertTrue(paired.endpoint.useTls)

        val device = registry.device(Protocols.SAMSUNG_TIZEN, paired)
        assertEquals(CommandResult.Success, device.send("KEY_VOLUP"))
        assertTrue(next().endsWith("&token=12345678"))
        val message = parseObject(next())
        assertEquals("ms.remote.control", (message / "method").text)
        assertEquals("KEY_VOLUP", (message / "params" / "DataOfCmd").text)
        // The second press reuses the connection, and a dropped connection is reopened.
        device.send("KEY_MUTE")
        assertEquals("KEY_MUTE", (parseObject(next()) / "params" / "DataOfCmd").text)
        tv.dropConnections()
        Thread.sleep(200)
        assertEquals(CommandResult.Success, device.send("KEY_HOME"))
        assertTrue(next().startsWith("/api/v2"))

        assertEquals(CommandResult.Success, device.send("power:on"))
        assertEquals(listOf("a0:b1:c2:d3:e4:f5"), woken)
        assertTrue(reason(device.send("rm -rf")).startsWith("Invalid Samsung key"))
    }

    @Test fun samsungReportsWithdrawnAccessAndRenewsTokens() = runBlocking {
        val tv = samsungRemote(FakeTvIdentity(), token = { "new" })
        val endpoint = io.github.rakiir.universalremote.core.net.LocalEndpoint(local, tv.port, useTls = true)
        var stored: String? = null
        fun device(token: String) = registry.create(DeviceConnection(Protocols.SAMSUNG_TIZEN, endpoint, TvCredential(token).encode())) { stored = it }
        assertTrue(reason(device("revoked").send("KEY_HOME")).contains("no longer accepts"))
        assertEquals(CommandResult.Success, device("old").send("KEY_HOME"))
        assertEquals("new", TvCredential.decode(stored).secret)
    }

    @Test fun samsungModelsWithTheEncryptedProtocolAreExplained() = runBlocking {
        val info = samsungInfo("UE40JU6400", tokenAuth = false)
        // The fifth character of the model code is the generation.
        val result = TvPairing(ports = TvPorts(samsungPlain = info.address.port)).start(Protocols.SAMSUNG_TIZEN, local)
        assertTrue(reason(result).contains("2014 and 2015"))
    }

    /** Another machine that takes over the TV's address must not receive the token. */
    @Test fun aDifferentCertificateIsRefused() = runBlocking {
        val tv = samsungRemote(FakeTvIdentity())
        val info = samsungInfo("QN55Q80AAFXZA", tokenAuth = true)
        val paired = TvPairing(ports = TvPorts(samsungTls = tv.port, samsungPlain = info.address.port)).start(Protocols.SAMSUNG_TIZEN, local).paired()
        next()
        tv.close()
        samsungRemote(FakeTvIdentity(), tv.port)
        assertTrue(reason(registry.device(Protocols.SAMSUNG_TIZEN, paired).send("KEY_HOME")).contains("not the TV you paired with"))
        assertNull(received.poll(300, TimeUnit.MILLISECONDS))
    }

    // ---- LG ---------------------------------------------------------------

    private var lgState = "Active"

    private fun lgTv(tv: FakeTvIdentity, rejectsSignature: Boolean): FakeServer {
        lateinit var server: FakeServer
        server = FakeServer(tv.serverSocket()) { socket ->
            val ws = FakeWebSocket(socket)
            if (ws.path != "/") while (true) received += ws.receive()
            while (true) {
                val message = parseObject(ws.receive())
                val id = (message / "id").text
                val uri = (message / "uri").text
                when {
                    (message / "type").text == "register" -> {
                        val known = (message / "payload" / "client-key").text == "key-1"
                        when {
                            rejectsSignature && message / "payload" / "manifest" / "signed" != null ->
                                ws.send("""{"id":"$id","type":"error","error":"403 invalid signature"}""")
                            known -> ws.send("""{"id":"$id","type":"registered","payload":{"client-key":"key-1"}}""")
                            else -> {
                                ws.send("""{"id":"$id","type":"response","payload":{"pairingType":"PROMPT","returnValue":true}}""")
                                Thread.sleep(100)
                                ws.send("""{"id":"$id","type":"registered","payload":{"client-key":"key-1"}}""")
                            }
                        }
                    }
                    uri!!.endsWith("connectionmanager/getinfo") ->
                        ws.send("""{"id":"$id","type":"response","payload":{"returnValue":true,"wiredInfo":{"macAddress":"00:00:00:00:00:00"},"wifiInfo":{"macAddress":"aa:bb:cc:dd:ee:ff"}}}""")
                    uri.endsWith("getPointerInputSocket") ->
                        // The address in this reply is ignored: the app must connect to the paired TV.
                        ws.send("""{"id":"$id","type":"response","payload":{"returnValue":true,"socketPath":"wss://203.0.113.9:${server.port}/resources/abc/netinput.pointer.sock"}}""")
                    uri.endsWith("switchInput") && "HDMI_9" in message.toString() ->
                        ws.send("""{"id":"$id","type":"error","error":"500 no such input"}""")
                    uri.endsWith("getPowerState") ->
                        ws.send("""{"id":"$id","type":"response","payload":{"returnValue":true,"state":"$lgState"}}""")
                    else -> {
                        received += "$uri ${message / "payload"}"
                        ws.send("""{"id":"$id","type":"response","payload":{"returnValue":true}}""")
                    }
                }
            }
        }
        return server.closeLater()
    }

    @Test fun lgPairsAndSendsButtonsAndRequests() = runBlocking {
        for (rejectsSignature in listOf(false, true)) {
            val tv = lgTv(FakeTvIdentity(), rejectsSignature)
            val paired = TvPairing(ports = TvPorts(webOsTls = tv.port)).start(Protocols.LG_WEBOS, local).paired()
            assertEquals("key-1", paired.credential.secret)
            assertEquals(listOf("aa:bb:cc:dd:ee:ff"), paired.credential.macAddresses)
            val device = registry.device(Protocols.LG_WEBOS, paired)
            assertEquals(CommandResult.Success, device.send("button:VOLUMEUP"))
            assertEquals("type:button\nname:VOLUMEUP\n\n", next())
            assertEquals(CommandResult.Success, device.send("""ssap://tv/switchInput {"inputId":"HDMI_1"}"""))
            assertEquals("""ssap://tv/switchInput {"inputId":"HDMI_1"}""", next())
            assertTrue(reason(device.send("""ssap://tv/switchInput {"inputId":"HDMI_9"}""")).contains("no such input"))
            assertEquals(CommandResult.Success, device.send("ssap://system/turnOff"))
            assertEquals("ssap://system/turnOff {}", next())
        }
    }

    @Test fun lgAsksToPairAgainWhenTheKeyIsUnknown() = runBlocking {
        val tv = lgTv(FakeTvIdentity(), rejectsSignature = false)
        val endpoint = io.github.rakiir.universalremote.core.net.LocalEndpoint(local, tv.port, useTls = true)
        val device = registry.create(DeviceConnection(Protocols.LG_WEBOS, endpoint, TvCredential("stale").encode())) {}
        assertTrue(reason(device.send("button:HOME")).contains("no longer accepts"))
    }

    // ---- Power as one button ----------------------------------------------

    @Test fun lgTogglesPower() = runBlocking {
        val tv = lgTv(FakeTvIdentity(), rejectsSignature = false)
        val paired = TvPairing(ports = TvPorts(webOsTls = tv.port)).start(Protocols.LG_WEBOS, local).paired()
        val device = registry.device(Protocols.LG_WEBOS, paired)
        assertEquals(CommandResult.Success, device.send("power:toggle"))
        assertEquals("ssap://system/turnOff {}", next())
        // Off, but still answering.
        lgState = "Active Standby"
        assertEquals(CommandResult.Success, device.send("power:toggle"))
        assertEquals(1, woken.size)
        // Off and gone from the network.
        tv.close()
        Thread.sleep(200)
        assertEquals(CommandResult.Success, device.send("power:toggle"))
        assertEquals(2, woken.size)
        assertEquals("only power is of use then", "Could not reach the device", reason(device.send("button:HOME")))
        assertEquals(2, woken.size)
    }

    @Test fun samsungPowerWakesATvThatDoesNotAnswer() = runBlocking {
        val tv = samsungRemote(FakeTvIdentity())
        val info = samsungInfo("QN55Q80AAFXZA", tokenAuth = true)
        val paired = TvPairing(ports = TvPorts(samsungTls = tv.port, samsungPlain = info.address.port)).start(Protocols.SAMSUNG_TIZEN, local).paired()
        next()
        val device = registry.device(Protocols.SAMSUNG_TIZEN, paired)
        assertEquals(CommandResult.Success, device.send("KEY_POWER"))
        next()
        assertEquals("KEY_POWER", (parseObject(next()) / "params" / "DataOfCmd").text)
        assertTrue(woken.isEmpty())
        tv.close()
        Thread.sleep(200)
        assertEquals(CommandResult.Success, device.send("KEY_POWER"))
        assertEquals(1, woken.size)
        // Something else at the TV's address is not a TV that is off.
        samsungRemote(FakeTvIdentity(), tv.port)
        assertTrue(reason(device.send("KEY_POWER")).contains("not the TV you paired with"))
        assertEquals(1, woken.size)
    }

    @Test fun sonyAndRokuSwitchToTheOtherState() = runBlocking {
        var on = true
        val sony = http { _, body ->
            if ("getPowerStatus" in body) 200 to """{"result":[{"status":"${if (on) "active" else "standby"}"}],"id":1}"""
            else 200 to """{"result":[],"id":1}""".also { received += body }
        }
        val roku = http { exchange, _ ->
            if (exchange.requestMethod == "GET") 200 to "<device-info><power-mode>${if (on) "PowerOn" else "DisplayOff"}</power-mode></device-info>"
            else 200 to "".also { received += exchange.requestURI.path }
        }
        fun device(protocol: String, port: Int) = registry.create(
            DeviceConnection(protocol, io.github.rakiir.universalremote.core.net.LocalEndpoint(local, port), TvCredential("1234").encode()),
        ) {}
        for (state in listOf(true, false)) {
            on = state
            assertEquals(CommandResult.Success, device(Protocols.SONY_BRAVIA, sony.address.port).send("power:toggle"))
            assertTrue(""""status":${!state}""" in next())
            assertEquals(CommandResult.Success, device(Protocols.ROKU_ECP, roku.address.port).send("power:toggle"))
            assertEquals(if (state) "/keypress/PowerOff" else "/keypress/PowerOn", next())
        }
    }

    // ---- Sony -------------------------------------------------------------

    @Test fun sonyChecksTheKeyAndSendsCodes() = runBlocking {
        val tv = http { exchange, body ->
            val path = exchange.requestURI.path
            val authorised = exchange.requestHeaders.getFirst("X-Auth-PSK") == "1234"
            when {
                path == "/sony/ircc" -> 404 to ""
                !authorised -> 200 to """{"error":[403,"Forbidden"],"id":1}"""
                path == "/sony/IRCC" -> {
                    received += exchange.requestHeaders.getFirst("SOAPACTION") + Regex("<IRCCCode>(.*)</IRCCCode>").find(body)!!.groupValues[1]
                    200 to "<ok/>"
                }
                else -> {
                    received += body
                    200 to """{"result":[{"model":"XR-55A80J"}],"id":1}"""
                }
            }
        }
        val pairing = TvPairing(ports = TvPorts(bravia = tv.address.port))
        assertTrue(reason(pairing.start(Protocols.SONY_BRAVIA, local, "9999")).contains("rejected the pre-shared key"))
        assertTrue(reason(pairing.start(Protocols.SONY_BRAVIA, local, "")).contains("Enter the pre-shared key"))
        val device = registry.device(Protocols.SONY_BRAVIA, pairing.start(Protocols.SONY_BRAVIA, local, "1234").paired())
        next()
        assertEquals(CommandResult.Success, device.send("AAAAAQAAAAEAAAASAw=="))
        assertEquals("\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\"AAAAAQAAAAEAAAASAw==", next())
        assertEquals(CommandResult.Success, device.send("power:on"))
        assertEquals("""{"method":"setPowerStatus","id":1,"params":[{"status":true}],"version":"1.0"}""", next())
        assertTrue(reason(device.send("<x/>")).contains("Invalid"))
    }

    // ---- Vizio ------------------------------------------------------------

    @Test fun vizioPairsWithPinAndSendsKeys() = runBlocking {
        val ok = """"STATUS":{"RESULT":"SUCCESS","DETAIL":"Success"}"""
        val inputs = "/menu_native/dynamic/tv_settings/devices"
        val tv = http(FakeTvIdentity()) { exchange, body ->
            val path = exchange.requestURI.path
            val json = parseObject(body)
            200 to when {
                path == "/pairing/start" -> """{$ok,"ITEM":{"CHALLENGE_TYPE":1,"PAIRING_REQ_TOKEN":4000000123}}"""
                path == "/pairing/pair" ->
                    if ((json / "RESPONSE_VALUE").text == "0042" && (json / "PAIRING_REQ_TOKEN").text == "4000000123") """{$ok,"ITEM":{"AUTH_TOKEN":"Ztoken"}}"""
                    else """{"STATUS":{"RESULT":"INVALID_PARAMETER"}}"""
                path == "/pairing/cancel" -> "{$ok}".also { received += "cancel" }
                exchange.requestHeaders.getFirst("AUTH") != "Ztoken" -> """{"STATUS":{"RESULT":"REQUIRES_PAIRING"}}"""
                path == "$inputs/name_input" -> """{$ok,"ITEMS":[{"CNAME":"hdmi1","NAME":"HDMI-1","VALUE":{"NAME":"PS5"}},{"CNAME":"hdmi2","NAME":"HDMI-2","VALUE":{"NAME":"HDMI-2"}}]}"""
                path == "$inputs/current_input" && exchange.requestMethod == "GET" -> """{$ok,"ITEMS":[{"CNAME":"current_input","VALUE":"HDMI-2","HASHVAL":3254371}]}"""
                else -> "{$ok}".also { received += "$path $body" }
            }
        }
        val pairing = TvPairing(ports = TvPorts(smartCast = listOf(plainServerSocket().use { it.localPort }, tv.address.port)))
        val wrong = pairing.start(Protocols.VIZIO_SMARTCAST, local) as PairingResult.PinRequired
        assertTrue(reason(wrong.finish("1111")).contains("invalid_parameter"))
        wrong.cancel()
        assertEquals("cancel", next())

        val paired = (pairing.start(Protocols.VIZIO_SMARTCAST, local) as PairingResult.PinRequired).finish("0042").paired()
        val device = registry.device(Protocols.VIZIO_SMARTCAST, paired)
        assertEquals(CommandResult.Success, device.send("5,1"))
        assertEquals("""/key_command/ {"KEYLIST":[{"CODESET":5,"CODE":1,"ACTION":"KEYPRESS"}]}""", next())
        assertEquals(CommandResult.Success, device.send("input:hdmi1"))
        assertEquals("""$inputs/current_input {"REQUEST":"MODIFY","VALUE":"PS5","HASHVAL":3254371}""", next())
        // Already active: nothing is sent, because the TV would report an error.
        assertEquals(CommandResult.Success, device.send("input:hdmi2"))
        assertTrue(received.isEmpty())
        val stranger = registry.create(DeviceConnection(Protocols.VIZIO_SMARTCAST, paired.endpoint, TvCredential("other").encode())) {}
        assertTrue(reason(stranger.send("5,1")).contains("no longer accepts"))
    }

    // ---- Android TV ---------------------------------------------------------

    private fun Socket.reply(build: ProtoWriter.() -> Unit) = getOutputStream().run { write(ProtoWriter().apply(build).framed()); flush() }

    @Test fun androidTvPairsWithCodeAndSendsKeys() = runBlocking {
        val tv = FakeTvIdentity()
        var known: java.security.PublicKey? = null
        val shownCode = LinkedBlockingQueue<String>()
        val pairingServer = FakeServer(tv.serverSocket(wantClientCertificate = true)) { socket ->
            val client = (socket as SSLSocket).run { startHandshake(); session.peerCertificates.first().publicKey }
            val input = DataInputStream(socket.getInputStream())
            while (true) {
                val message = ProtoMessage.read(input)
                check(message.int(1) == 2 && message.int(2) == 200)
                fun ok(field: Int, build: ProtoWriter.() -> Unit = {}) = socket.reply { int(1, 2); int(2, 200); message(field, build) }
                when {
                    message.has(10) -> { check(String(message.message(10)!!.bytes(1)!!) == "atvremote"); ok(11) { string(1, "tv") } }
                    message.has(20) -> ok(20) { int(3, 1) }
                    message.has(30) -> {
                        val rest = "B2C3"
                        val hash = AndroidTvPairing.secret(client as java.security.interfaces.RSAPublicKey, tv.identity.publicKey, "00$rest")
                        shownCode += "%02X".format(hash[0]) + rest
                        ok(31)
                    }
                    message.has(40) -> {
                        known = client
                        ok(41) { bytes(1, message.message(40)!!.bytes(1)!!) }
                    }
                }
            }
        }.closeLater()
        val remote = FakeServer(tv.serverSocket(wantClientCertificate = true)) { socket ->
            val client = (socket as SSLSocket).run { startHandshake(); session.peerCertificates.first().publicKey }
            if (client != known) return@FakeServer
            val input = DataInputStream(socket.getInputStream())
            socket.reply { message(1) { int(1, 639); message(2) { string(1, "Chromecast") } } }
            check(ProtoMessage.read(input).message(1)!!.int(1) == 99)
            socket.reply { message(2) }
            check(ProtoMessage.read(input).message(2)!!.int(1) == 99)
            socket.reply { message(8) { int(1, 7) } }
            check(ProtoMessage.read(input).message(9)!!.int(1) == 7)
            socket.reply { message(40) { int(1, 1) } }
            while (true) ProtoMessage.read(input).message(10)?.let { received += "${it.int(1)}/${it.int(2)}" }
        }.closeLater()

        val pairing = TvPairing(ports = TvPorts(androidTv = remote.port, androidTvPairing = pairingServer.port))
        val challenge = pairing.start(Protocols.ANDROID_TV, local) as PairingResult.PinRequired
        val code = shownCode.poll(5, TimeUnit.SECONDS)!!
        assertTrue(reason(challenge.finish("xyz")).contains("six letters"))
        val typo = code.take(5) + if (code.last() == '3') '4' else '3'
        assertTrue(reason(challenge.finish(typo)).contains("does not match"))
        val paired = challenge.finish(code.lowercase()).paired()

        val device = registry.device(Protocols.ANDROID_TV, paired)
        assertEquals(CommandResult.Success, device.send("KEYCODE_VOLUME_UP"))
        assertEquals("24/3", next())
        assertEquals(CommandResult.Success, device.send("85"))
        assertEquals("85/3", next())
        assertTrue(reason(device.send("KEYCODE_NOPE")).contains("Unknown Android key"))

        val stranger = TvCredential(io.github.rakiir.universalremote.core.net.ClientIdentity.generate().encode(), paired.credential.certificatePin)
        val result = ProtocolRegistry().create(DeviceConnection(Protocols.ANDROID_TV, paired.endpoint, stranger.encode())) {}.send("3")
        assertTrue(reason(result), reason(result).contains("no longer accepts"))
    }

    // ---- Hisense VIDAA --------------------------------------------------------

    private fun vidaaTv(server: java.net.ServerSocket, loginAccepted: Boolean = true) = FakeServer(server) { socket ->
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        fun packet(type: Int, body: ByteArray) = output.run {
            write(type)
            if (body.size > 127) { write(body.size and 0x7f or 0x80); write(body.size ushr 7) } else write(body.size)
            write(body); flush()
        }
        fun publish(topic: String, payload: String) =
            packet(0x30, byteArrayOf((topic.length ushr 8).toByte(), topic.length.toByte()) + topic.toByteArray() + payload.toByteArray())
        val approved = AtomicBoolean()
        while (true) {
            val type = input.readUnsignedByte()
            val length = input.readUnsignedByte().let { if (it > 127) (it and 0x7f) + (input.readUnsignedByte() shl 7) else it }
            val body = ByteArray(length).also(input::readFully)
            val data = DataInputStream(body.inputStream())
            when (type) {
                0x10 -> {
                    check(data.readUTF() == "MQTT" && data.readByte().toInt() == 4 && data.readUnsignedByte() == 0xc2)
                    data.readUnsignedShort(); data.readUTF()
                    check(data.readUTF() == "hisenseservice" && data.readUTF() == "multimqttservice")
                    packet(0x20, byteArrayOf(0, if (loginAccepted) 0 else 5))
                }
                0x82 -> packet(0x90, byteArrayOf(body[0], body[1], 0, 0))
                0x30 -> {
                    val topic = data.readUTF()
                    val payload = String(data.readBytes())
                    val (service, client, action) = Regex("/remoteapp/tv/(.*)/(.*)/actions/(.*)").matchEntire(topic)!!.destructured
                    val answers = "/remoteapp/mobile/$client/$service/data"
                    when (action) {
                        "gettvstate" -> publish("$answers/authentication", "")
                        "authenticationcode" -> {
                            approved.set(payload == """{"authNum":"0815"}""")
                            publish("$answers/authenticationcode", if (approved.get()) """{"result":1,"info":""}""" else """{"result":100,"info":"Wrong authNum!!"}""")
                        }
                        "sourcelist" -> publish("$answers/sourcelist",
                            """[{"sourceid":"1","sourcename":"TV","displayname":"TV"},{"sourceid":"4","sourcename":"HDMI 2","displayname":"Xbox"},{"sourceid":"3","sourcename":"HDMI 1","displayname":"HDMI 1"}]""")
                        else -> received += "$action $payload"
                    }
                }
            }
        }
    }.closeLater()

    @Test fun vidaaPairsWithAndWithoutTls() = runBlocking {
        for (server in listOf(FakeTvIdentity().serverSocket(), plainServerSocket())) {
            val tv = vidaaTv(server)
            val pairing = TvPairing(ports = TvPorts(vidaa = tv.port))
            val wrong = pairing.start(Protocols.HISENSE_VIDAA, local) as PairingResult.PinRequired
            assertTrue(reason(wrong.finish("1111")).contains("does not match"))
            wrong.cancel()
            val paired = (pairing.start(Protocols.HISENSE_VIDAA, local) as PairingResult.PinRequired).finish("0815").paired()
            assertEquals(server is javax.net.ssl.SSLServerSocket, paired.endpoint.useTls)
            val device = registry.device(Protocols.HISENSE_VIDAA, paired)
            assertEquals(CommandResult.Success, device.send("KEY_VOLUMEUP"))
            assertEquals("sendkey KEY_VOLUMEUP", next())
            assertEquals(CommandResult.Success, device.send("source:HDMI 1"))
            assertEquals("""changesource {"sourceid":"3","sourcename":"HDMI 1"}""", next())
            assertTrue(reason(device.send("source:HDMI 7")).contains("no input called"))
        }
    }

    @Test fun vidaaFirmwareThatNeedsTheVendorAppIsExplained() = runBlocking {
        val refusesLogin = vidaaTv(FakeTvIdentity().serverSocket(), loginAccepted = false)
        val needsCertificate = FakeTvIdentity().serverSocket().apply { (this as javax.net.ssl.SSLServerSocket).needClientAuth = true }
        for (port in listOf(refusesLogin.port, vidaaTv(needsCertificate).port)) {
            val result = TvPairing(ports = TvPorts(vidaa = port)).start(Protocols.HISENSE_VIDAA, local)
            assertTrue(reason(result), reason(result).contains("only accepts Hisense's own app"))
        }
    }

    /** With TLS 1.3 the refusal comes after the phone's side of the handshake and can reach it as a bare connection reset. */
    @Test fun vidaaTvThatResetsTheConnectionAfterTheHandshakeIsExplained() = runBlocking {
        val tls = FakeTvIdentity().context().socketFactory as javax.net.ssl.SSLSocketFactory
        val server = FakeServer(plainServerSocket()) { socket ->
            socket.setSoLinger(true, 0) // Closing sends a reset, without a TLS goodbye.
            tls.createSocket(socket, null, false).getInputStream().read()
        }.closeLater()
        val result = TvPairing(ports = TvPorts(vidaa = server.port)).start(Protocols.HISENSE_VIDAA, local)
        assertTrue(reason(result), reason(result).contains("only accepts Hisense's own app"))
    }

    // ---- Shared ---------------------------------------------------------------

    @Test fun unpairedAndUnreachableTvsAreExplained() = runBlocking {
        val port = plainServerSocket().use { it.localPort }
        val endpoint = io.github.rakiir.universalremote.core.net.LocalEndpoint(local, port)
        val nowhere = TvPairing(ports = TvPorts(port, port, port, port, port, listOf(port), port, port, port))
        for (id in Protocols.IMPLEMENTED.filter { Protocols.pairingMethod(it) != null }) {
            assertTrue(id, reason(registry.create(DeviceConnection(id, endpoint)) {}.send("KEY_HOME")).contains("not paired yet"))
            val text = reason(nowhere.start(id, local, "key"))
            assertTrue("$id: $text", text == "Could not reach the device" || text.startsWith("No Samsung"))
        }
    }

    @Test fun wakePacketFollowsTheStandard() {
        val packet = WakeOnLan.packet("a0:b1:c2:d3:e4:f5")
        assertEquals(102, packet.size)
        assertArrayEquals(ByteArray(6) { -1 }, packet.copyOf(6))
        assertArrayEquals(packet.copyOfRange(6, 12), packet.copyOfRange(96, 102))
        assertFalse(WakeOnLan.isValidMac("00:00:00:00:00:00"))
        assertFalse(WakeOnLan.isValidMac("nonsense"))
    }

    @Test fun credentialsDoNotLeakThroughToString() {
        val credential = TvCredential("hunter2", "pin")
        assertFalse(credential.toString().contains("hunter2"))
        assertFalse(DeviceConnection("x", null, credential.encode()).toString().contains("hunter2"))
    }
}
