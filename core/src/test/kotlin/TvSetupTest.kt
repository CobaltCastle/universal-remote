package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.ir.IrBlaster
import io.github.rakiir.universalremote.core.net.EndpointCheck
import io.github.rakiir.universalremote.core.net.PortState
import io.github.rakiir.universalremote.core.setup.AddressResult
import io.github.rakiir.universalremote.core.setup.ConnectionAdvisor
import io.github.rakiir.universalremote.core.setup.Fit
import io.github.rakiir.universalremote.core.setup.IrAnswer
import io.github.rakiir.universalremote.core.setup.IrCodeTester
import io.github.rakiir.universalremote.core.setup.NextStep
import io.github.rakiir.universalremote.core.setup.SetupOutcome
import io.github.rakiir.universalremote.core.setup.SetupResult
import io.github.rakiir.universalremote.core.setup.TvFinder
import io.github.rakiir.universalremote.core.setup.TvSetup
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.DeviceIdentity
import io.github.rakiir.universalremote.models.DiscoveredDevice
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.models.catalog.CatalogParser
import io.github.rakiir.universalremote.models.catalog.DiscoveryMethod
import io.github.rakiir.universalremote.models.catalog.TelevisionDatabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket

/** The whole guided setup with pretend TVs, a pretend network and a pretend infrared transmitter. */
class TvSetupTest {
    private val catalog = CatalogParser.parse(File("../app/src/main/assets/catalog/catalog.json").readText())
    private val database = TelevisionDatabase(catalog)
    private val store = FakeStore()
    private val credentials = FakeCredentials()
    private val sent = mutableListOf<String>()
    private var failure: String? = null
    private val identities = mutableMapOf<String, DeviceIdentity>()
    private val probe = IdentityProbe { _, endpoint, _ -> identities[endpoint.address.hostAddress] }
    private val devices = DeviceManager(store, credentials, probe) { catalog.protocol(it) }
    private val commands = CommandManager(store, credentials, { target, _ ->
        RemoteDevice { payload ->
            failure?.let { CommandResult.Failure(it) } ?: CommandResult.Success.also { sent += "${target.protocolId} $payload" }
        }
    })
    private val answers = mutableListOf<DiscoveredDevice>()
    private var blocked = false

    private fun blaster(available: Boolean, vararg ranges: IntRange) = object : IrBlaster {
        override val isAvailable = available
        override val carrierRanges = ranges.toList()
        override suspend fun transmit(carrierHz: Int, pattern: IntArray) = Unit
    }

    private fun setup(infrared: Boolean = false, existing: Device? = null, blaster: IrBlaster = blaster(infrared)) = TvSetup(
        database,
        TvFinder({ _, onProblem -> if (blocked) onProblem(IOException("EPERM")); answers.asFlow().onEach { delay(1) } }, probe),
        ConnectionAdvisor(blaster, bluetoothAvailable = false), devices, commands, blaster, existing,
    )

    private fun answer(protocol: String, host: String, name: String, manufacturer: String? = null, model: String? = null) {
        answers += DiscoveredDevice("$protocol@$host", DiscoveryMethod.SSDP, protocol, InetAddress.getByName(host),
            catalog.protocol(protocol)!!.defaultPort!!, name, manufacturer, model)
    }

    private fun serial(host: String, value: String, model: String? = null) {
        identities[host] = DeviceIdentity(setOf(DeviceIdentifier.of(IdentifierKind.SERIAL_NUMBER, value)!!), model = model)
    }

    @Test fun aTvIsSetUpOverTheNetwork() = runBlocking {
        answer("samsung-tizen", "192.168.1.10", "[TV] Samsung Q80", "Samsung Electronics", "QN55Q80AAFXZA")
        answer("lg-webos", "192.168.1.12", "[LG] webOS TV", "LG Electronics", "OLED55C1PUB")
        serial("192.168.1.10", "S-A")
        val setup = setup()
        setup.select("samsung", "QN55Q80A")
        setup.search()
        val search = setup.state.value.search
        assertTrue(search.finished && search.problem == null)
        assertEquals(listOf(Fit.MODEL, Fit.OTHER), search.tvs.map { it.fit })
        assertNull("nothing is chosen for the user", setup.state.value.picked)

        setup.pick(search.tvs.first())
        val advice = setup.state.value.advice!!
        assertEquals(SetupOutcome.NETWORK, advice.outcome)
        val result = setup.saveNetwork(advice.network.single(), setup.suggestedName()) as SetupResult.Saved
        assertTrue(result.needsPairing)
        val device = store.get(result.deviceId)!!
        assertEquals("Samsung TV", device.name)
        assertEquals("samsung-tizen-tv", device.familyId)
        assertEquals("samsung-tv", device.preferred!!.commandSetId)
        assertTrue(device.preferred!!.useTls)
        assertEquals(1, device.identifiers.size)
    }

    @Test fun severalIdenticalTvsBecomeSeveralDevices() = runBlocking {
        for ((host, id) in listOf("192.168.1.10" to "S-A", "192.168.1.11" to "S-B")) {
            answer("samsung-tizen", host, "[TV] Samsung Q80", "Samsung Electronics", "QN55Q80AAFXZA")
            serial(host, id)
        }
        for (index in 0..1) {
            val setup = setup()
            setup.select("samsung", "QN55Q80AAFXZA")
            setup.search()
            val tvs = setup.state.value.search.tvs
            assertFalse("a TV that needs pairing cannot be asked to react yet", setup.canIdentify(tvs[index]))
            assertEquals(listOf("192.168.1.10", "192.168.1.11"), tvs.map { it.device.key })
            setup.pick(tvs[index])
            assertNull("a TV that is not set up yet is new", setup.state.value.device)
            setup.saveNetwork(setup.state.value.advice!!.network.single(), setup.suggestedName())
        }
        assertEquals(listOf("Samsung TV", "Samsung TV 2"), store.all.value.values.map { it.name })

        // Setting the first one up again leads to the device that exists.
        val again = setup()
        again.select("samsung")
        again.search()
        again.pick(again.state.value.search.tvs.first { it.device.key == "192.168.1.10" })
        assertEquals("Samsung TV", again.state.value.device!!.name)
        again.saveNetwork(again.state.value.advice!!.network.single(), again.suggestedName())
        assertEquals(2, store.all.value.size)
        assertTrue(store.all.value.values.all { it.connections.size == 1 })
    }

    @Test fun anUncertainMatchIsAskedAbout() = runBlocking {
        answer("samsung-tizen", "192.168.1.10", "[TV] Samsung", "Samsung Electronics")
        val first = setup()
        first.select("samsung")
        first.search()
        first.pick(first.state.value.search.tvs.single())
        val saved = first.saveNetwork(first.state.value.advice!!.network.single(), "Bedroom") as SetupResult.Saved
        credentials.secrets[saved.connectionId] = "secret"

        answers.clear()
        answer("samsung-tizen", "192.168.1.99", "[TV] Samsung", "Samsung Electronics")
        for (same in listOf(false, true)) {
            val setup = setup()
            setup.select("samsung")
            setup.search()
            setup.pick(setup.state.value.search.tvs.single())
            assertEquals(listOf("Bedroom"), setup.state.value.possibleDuplicates.map { it.name })
            val option = setup.state.value.advice!!.network.single()
            assertTrue("nothing is saved before the answer", setup.saveNetwork(option, "Kitchen") is SetupResult.Problem)
            assertNull(setup.resolveDuplicate(saved.deviceId.takeIf { same }))
            if (same) {
                assertEquals("Bedroom", setup.state.value.device!!.name)
                assertEquals("192.168.1.99", store.get(saved.deviceId)!!.preferred!!.host)
                assertNull("a TV that was not proven to be the same has to be paired again", credentials.secrets[saved.connectionId])
            } else {
                assertEquals("secret", credentials.secrets[saved.connectionId])
                val other = setup.saveNetwork(option, "Kitchen") as SetupResult.Saved
                assertNotEquals(saved.deviceId, other.deviceId)
                store.delete(other.deviceId)
            }
        }
    }

    @Test fun otherModelsOfTheSameMakerAreMarked() = runBlocking {
        answer("samsung-tizen", "192.168.1.10", "A", "Samsung Electronics", "UN55TU8000")
        answer("samsung-tizen", "192.168.1.11", "B", "Samsung Electronics")
        answer("roku-ecp", "192.168.1.12", "C", "Roku", "55S425")
        val setup = setup()
        setup.select("samsung", "QN55Q80AAFXZA")
        setup.search()
        assertEquals(mapOf("A" to Fit.OTHER_MODEL, "B" to Fit.MANUFACTURER, "C" to Fit.OTHER),
            setup.state.value.search.tvs.associate { it.device.name to it.fit })
        setup.select("tcl", "55S425")
        setup.search()
        assertEquals("a Roku TV names Roku, not TCL", Fit.COMPATIBLE, setup.state.value.search.tvs.first { it.device.name == "C" }.fit)
    }

    @Test fun nothingIsFoundWithoutTheNetwork() = runBlocking {
        blocked = true
        val setup = setup()
        setup.select("samsung", "XYZ")
        setup.search()
        assertNotNull(setup.state.value.search.problem)
        setup.pick(null)
        val advice = setup.state.value.advice!!
        assertEquals(SetupOutcome.NEITHER, advice.outcome)
        assertTrue(advice.explanation, advice.explanation.contains("no infrared transmitter"))
        assertEquals(listOf(NextStep.SEARCH_AGAIN, NextStep.ENTER_ADDRESS, NextStep.FIND_MODEL_NUMBER), advice.nextSteps)
    }

    @Test fun infraredIsOfferedOnlyWithHardwareThatFits() = runBlocking {
        fun outcome(blaster: IrBlaster) = runBlocking {
            setup(blaster = blaster).run { select("sony", "KDL-55EX540"); pick(null); state.value.advice!! }
        }
        assertEquals(SetupOutcome.INFRARED, outcome(blaster(true)).outcome)
        assertEquals("Sony needs 40 kHz", SetupOutcome.INFRARED, outcome(blaster(true, 36_000..36_000, 38_000..42_000)).outcome)
        val narrow = outcome(blaster(true, 38_000..38_000))
        assertEquals(SetupOutcome.NEITHER, narrow.outcome)
        assertTrue(narrow.explanation.contains("frequency"))
        assertEquals(SetupOutcome.NEITHER, outcome(blaster(false)).outcome)
    }

    /** An old TV without network control, with codes that only the user can confirm. */
    @Test fun infraredCodesAreTriedUntilTheUserSeesOneWork() = runBlocking {
        val setup = setup(infrared = true)
        setup.select("tcl")
        setup.pick(null)
        assertEquals(SetupOutcome.INFRARED, setup.state.value.advice!!.outcome)
        setup.testInfrared()
        val first = setup.state.value.infrared!!
        assertEquals("vol-up", first.command.id)
        assertEquals(2, first.total)
        setup.answerTest(IrAnswer.REACTED)
        assertFalse("nothing was sent yet", setup.state.value.infrared!!.confirmed)

        setup.sendTest()
        assertTrue(setup.state.value.infrared!!.sent)
        assertFalse("sending is not success", setup.state.value.infrared!!.confirmed)
        setup.otherTestCommand()
        assertEquals("mute", setup.state.value.infrared!!.command.id)
        setup.sendTest()
        setup.answerTest(IrAnswer.NOTHING)
        val second = setup.state.value.infrared!!
        assertNotEquals(first.profile.profile.id, second.profile.profile.id)
        assertFalse(second.sent)
        failure = "The transmitter is busy"
        setup.sendTest()
        assertEquals("The transmitter is busy", setup.state.value.infrared!!.problem)
        failure = null
        setup.sendTest()
        setup.answerTest(IrAnswer.REACTED)
        val result = setup.saveInfrared("Old TV") as SetupResult.Saved
        assertFalse(result.needsPairing)
        val connection = store.get(result.deviceId)!!.preferred!!
        assertEquals(second.profile.profile.id, connection.irProfileId)
        assertNotNull(connection.confirmedAtEpochMillis)
        assertEquals(
            listOf("infrared ${first.command.payload}", "infrared ${first.profile.commands.commands.first { it.id == "mute" }.payload}", "infrared ${second.command.payload}"),
            sent,
        )
    }

    @Test fun whenNoCodeWorksTheUserCanRetryOrChoose() = runBlocking {
        val setup = setup(infrared = true)
        setup.select("samsung", "UN55H6350")
        setup.pick(null)
        setup.testInfrared()
        setup.sendTest()
        setup.answerTest(IrAnswer.NOTHING)
        assertTrue(setup.state.value.infrared!!.exhausted)
        setup.restartTest()
        assertFalse(setup.state.value.infrared!!.exhausted)
        setup.testInfrared(database.allIrProfiles().first { it.profile.id == "lg-tv" })
        assertEquals("lg-tv", setup.state.value.infrared!!.profile.profile.id)
        val result = setup.saveInfrared("TV") as SetupResult.Saved
        assertNull("it is not recorded as working", store.get(result.deviceId)!!.preferred!!.confirmedAtEpochMillis)
    }

    @Test fun testsNeverUsePower() {
        database.allIrProfiles().forEach { profile ->
            val commands = IrCodeTester.testCommands(profile)
            assertTrue(profile.profile.id, commands.isNotEmpty())
            assertTrue(commands.none { it.group == "power" || it.id.startsWith("power") })
        }
    }

    /** Network and infrared for the same TV are two connections of one device. */
    @Test fun infraredIsAddedToTheSameDevice() = runBlocking {
        answer("roku-ecp", "192.168.1.12", "Roku", "Roku", "55S425")
        val setup = setup(infrared = true)
        setup.select("tcl", "55S425")
        setup.search()
        setup.pick(setup.state.value.search.tvs.single())
        val advice = setup.state.value.advice!!
        assertEquals(SetupOutcome.BOTH, advice.outcome)
        assertEquals(CommandResult.Success, setup.identify(setup.state.value.picked!!))
        assertEquals("roku-ecp VolumeUp", sent.single())
        val network = setup.saveNetwork(advice.network.single(), "Den") as SetupResult.Saved
        assertFalse(network.needsPairing)
        setup.testInfrared()
        val infrared = setup.saveInfrared("ignored") as SetupResult.Saved
        assertEquals(network.deviceId, infrared.deviceId)
        val device = store.get(network.deviceId)!!
        assertEquals("Den", device.name)
        assertEquals(listOf("roku-ecp", "infrared"), device.connections.map { it.protocolId })
        assertEquals("the network stays preferred", "roku-ecp", device.preferred!!.protocolId)

        // Later the same can be done starting from the saved device.
        val later = setup(infrared = true, existing = device)
        assertEquals("tcl-roku", later.state.value.selection!!.family!!.id)
        later.testInfrared(database.allIrProfiles().first { it.profile.id == "roku-tv" })
        later.saveInfrared("")
        assertEquals("a second profile replaces the first", 2, store.get(network.deviceId)!!.connections.size)
    }

    @Test fun aTypedAddressIsCheckedOnTheRightPorts() = runBlocking {
        val finder = TvFinder({ _, _ -> answers.asFlow() }, probe, EndpointCheck(300))
        val tcl = database.identify("tcl", "55S425")!!
        suspend fun at(host: String) = finder.at(host, database, tcl, emptyList())
        listOf("8.8.8.8", "tv.example.com", "").forEach { assertTrue(it, at(it) is AddressResult.Nothing) }
        val closed = at("127.0.0.1")
        assertTrue("$closed", closed is AddressResult.Nothing && "offers nothing" in closed.reason)
        ServerSocket(8060, 5, InetAddress.getLoopbackAddress()).use {
            assertEquals(PortState.OPEN, EndpointCheck().check(InetAddress.getLoopbackAddress(), 8060))
            serial("127.0.0.1", "X1", model = "55S425")
            val found = (at("127.0.0.1") as AddressResult.Found).tv
            assertEquals("roku-ecp", found.protocols.single().protocol.id)
            assertEquals("55S425", found.device.model)
        }
    }
}
