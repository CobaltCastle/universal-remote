package io.github.rakiir.universalremote.core

import io.github.rakiir.universalremote.core.discovery.DeviceMatcher
import io.github.rakiir.universalremote.core.discovery.KnownDevice
import io.github.rakiir.universalremote.core.discovery.Sameness
import io.github.rakiir.universalremote.models.Device
import io.github.rakiir.universalremote.models.DeviceIdentifier
import io.github.rakiir.universalremote.models.DeviceIdentity
import io.github.rakiir.universalremote.models.DiscoveredDevice
import io.github.rakiir.universalremote.models.IdentifierKind
import io.github.rakiir.universalremote.models.SavedConnection
import io.github.rakiir.universalremote.models.catalog.DiscoveryMethod
import io.github.rakiir.universalremote.models.catalog.ProtocolDefinition
import io.github.rakiir.universalremote.models.catalog.Transport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** Several physical TVs of the same make and model must never be mixed up. */
class IdenticalDevicesTest {
    private val credentials = FakeCredentials()
    private val store = FakeStore()
    private val sent = mutableListOf<String>()
    /** Which TV really answers at an address right now. */
    private val network = mutableMapOf<String, Set<DeviceIdentifier>>()
    private var probes = 0
    private var time = 0L
    private val probe = IdentityProbe { _, endpoint, _ ->
        probes++
        network[endpoint.address.hostAddress]?.let { DeviceIdentity(it) }
    }
    private val manager = DeviceManager(store, credentials, probe) { id ->
        ProtocolDefinition(id, id, if (id == "ir") Transport.INFRARED else Transport.WEBSOCKET, requiresCredentials = id != "ir", description = "")
    }
    private val commands = CommandManager(store, credentials, { target, _ ->
        RemoteDevice { payload -> sent += "${target.endpoint?.address?.hostAddress}/${target.credential}:$payload"; CommandResult.Success }
    }, guard = IdentityGuard(probe) { time })

    private fun serial(value: String) = DeviceIdentifier.of(IdentifierKind.SERIAL_NUMBER, value)!!
    private fun mac(value: String) = DeviceIdentifier.of(IdentifierKind.MAC, value)!!
    private fun udn(value: String) = DeviceIdentifier.of(IdentifierKind.UPNP_UDN, value)!!

    private fun answer(
        host: String, vararg ids: DeviceIdentifier, protocol: String = "wifi", name: String = "[TV] Samsung",
        model: String? = "QN55Q80", method: DiscoveryMethod = DiscoveryMethod.SSDP,
    ) = DiscoveredDevice("$protocol@$host", method, protocol, InetAddress.getByName(host), 8002, name, "Samsung", model, ids.toSet())

    private fun found(host: String, vararg ids: DeviceIdentifier) = DeviceMatcher.group(listOf(answer(host, *ids))).single()

    private fun tv(id: String, host: String, vararg ids: DeviceIdentifier, tls: Boolean = true) =
        Device(id, "TV $id", "tv", "samsung", identifiers = ids.toSet())
            .with(SavedConnection("$id-wifi", "wifi", host, 8002, tls, discoveredName = "[TV] Samsung", discoveredModel = "QN55Q80"))

    private fun saveTwo() = runBlocking {
        manager.save(tv("a", "192.168.1.10", serial("S-A")), mapOf("a-wifi" to "secret-a"))
        manager.save(tv("b", "192.168.1.11", serial("S-B")), mapOf("b-wifi" to "secret-b"))
        network["192.168.1.10"] = setOf(serial("S-A"))
        network["192.168.1.11"] = setOf(serial("S-B"))
    }

    @Test fun identicalTvsAreListedSeparately() {
        val devices = DeviceMatcher.group(listOf(answer("192.168.1.10", serial("S-A")), answer("192.168.1.11", serial("S-B"))))
        assertEquals(listOf("192.168.1.10", "192.168.1.11"), devices.map { it.key })
        assertEquals("the same without any identifier", 2, DeviceMatcher.group(listOf(answer("192.168.1.10"), answer("192.168.1.11"))).size)
    }

    @Test fun repeatedAnnouncementsCollapse() {
        val device = DeviceMatcher.group(
            listOf(
                answer("192.168.1.10", udn("uuid:1"), model = null, method = DiscoveryMethod.MDNS), answer("192.168.1.10", udn("uuid:1")),
                answer("192.168.1.10", udn("uuid:2")), answer("192.168.1.10", protocol = "other"),
            ),
        ).single()
        assertEquals(listOf("wifi", "other"), device.services.map { it.protocolId })
        assertEquals(setOf(udn("uuid:1"), udn("uuid:2")), device.identifiers)
        assertEquals("QN55Q80", device.model)
    }

    @Test fun eachTvGetsItsOwnCommandsAndCredential() = runBlocking {
        saveTwo()
        commands.send("b", "up")
        commands.send("a", "up")
        assertEquals(listOf("192.168.1.11/secret-b:up", "192.168.1.10/secret-a:up"), sent)
    }

    @Test fun samenessNeedsProof() {
        val none = emptySet<DeviceIdentifier>()
        assertEquals(Sameness.UNKNOWN, DeviceMatcher.compare(none, setOf(serial("S-A"))))
        assertEquals(Sameness.SAME, DeviceMatcher.compare(setOf(serial("S-A")), setOf(serial("s-a"), mac("a0:b1:c2:d3:e4:f5"))))
        assertEquals(Sameness.DIFFERENT, DeviceMatcher.compare(setOf(serial("S-A")), setOf(serial("S-B"))))
        assertEquals("a serial number outweighs everything", Sameness.DIFFERENT,
            DeviceMatcher.compare(setOf(serial("S-A"), udn("uuid:1")), setOf(serial("S-B"), udn("uuid:1"))))
        assertEquals("a TV has several network adapters", Sameness.UNKNOWN,
            DeviceMatcher.compare(setOf(mac("a0:b1:c2:d3:e4:f5")), setOf(mac("a0:b1:c2:d3:e4:f6"))))
        val host = DeviceIdentifier.of(IdentifierKind.HOSTNAME, "tv.local")!!
        assertEquals("host names prove nothing", Sameness.UNKNOWN, DeviceMatcher.compare(setOf(host), setOf(host)))
    }

    /** The router gives a TV a new address: it is recognised, updated and still paired. */
    @Test fun aNewAddressIsFollowed() = runBlocking {
        saveTwo()
        val moved = found("192.168.1.77", serial("S-A"))
        assertEquals(KnownDevice.Confirmed("a"), DeviceMatcher.match(moved, store.all.value.values.toList()))
        assertEquals(Rediscovery.MOVED, manager.rediscovered("a", moved))
        assertEquals("192.168.1.77", store.get("a")!!.preferred!!.host)
        assertEquals("secret-a", credentials.secrets["a-wifi"])
        assertEquals("the other TV is not touched", "192.168.1.11", store.get("b")!!.preferred!!.host)
        assertEquals(Rediscovery.UNCHANGED, manager.rediscovered("a", moved))
    }

    /** The router swaps the addresses of two identical TVs. Nothing may reach the wrong one. */
    @Test fun swappedAddressesAreNoticedBeforeSending() = runBlocking {
        saveTwo()
        network["192.168.1.10"] = setOf(serial("S-B"))
        network["192.168.1.11"] = setOf(serial("S-A"))
        val result = commands.send("a", "up") as CommandResult.Failure
        assertTrue(result.reason, result.reason.contains("Another device now uses the address"))
        assertEquals(emptyList<String>(), sent)
        manager.rediscovered("a", found("192.168.1.11", serial("S-A")))
        manager.rediscovered("b", found("192.168.1.10", serial("S-B")))
        commands.send("a", "up")
        assertEquals(listOf("192.168.1.11/secret-a:up"), sent)
    }

    @Test fun theIdentityIsNotAskedForEveryButton() = runBlocking {
        saveTwo()
        repeat(5) { commands.send("a", "up") }
        assertEquals(1, probes)
        time += 11 * 60_000
        commands.send("a", "up")
        assertEquals(2, probes)
    }

    /** A TV that is off cannot say who it is, but it must still be possible to switch it on. */
    @Test fun aSilentTvIsStillSentTo() = runBlocking {
        saveTwo()
        network.clear()
        assertEquals(CommandResult.Success, commands.send("a", "power:on"))
    }

    @Test fun ambiguousMatchesAreLeftToTheUser() = runBlocking {
        saveTwo()
        val saved = store.all.value.values.toList().map { it.copy(identifiers = emptySet()) }
        val stranger = found("192.168.1.50")
        assertEquals("same name and model", KnownDevice.Possible(listOf("a", "b")), DeviceMatcher.match(stranger, saved))
        assertEquals("a different serial number rules them out", KnownDevice.None,
            DeviceMatcher.match(found("192.168.1.50", serial("S-C")), store.all.value.values.toList()))
        // A TV connected by cable and Wi-Fi at once, or a copied identifier: the search shows two devices with one serial number.
        val twins = listOf(found("192.168.1.60", serial("S-A")), found("192.168.1.61", serial("S-A")))
        twins.forEach { assertEquals(KnownDevice.Possible(listOf("a")), DeviceMatcher.match(it, store.all.value.values.toList(), twins)) }
    }

    /** The same address alone is no proof: another TV may have it now. */
    @Test fun theSameAddressIsOnlyAPossibleMatch() {
        val saved = listOf(tv("a", "192.168.1.10"))
        assertEquals(KnownDevice.Possible(listOf("a")), DeviceMatcher.match(found("192.168.1.10", serial("S-Z")), saved))
    }

    @Test fun anUnprovenMatchHasToBePairedAgain() = runBlocking {
        manager.save(tv("a", "192.168.1.10"), mapOf("a-wifi" to "secret-a"))
        val candidate = found("192.168.1.50", serial("S-A"))
        assertEquals("nothing changes without the user", Rediscovery.NEEDS_CONFIRMATION, manager.rediscovered("a", candidate))
        assertEquals("192.168.1.10", store.get("a")!!.preferred!!.host)
        assertNull(manager.confirmSame("a", candidate))
        assertEquals("192.168.1.50", store.get("a")!!.preferred!!.host)
        assertTrue(credentials.secrets.isEmpty())
        assertEquals("it is recognised from now on", setOf(serial("S-A")), store.get("a")!!.identifiers)
    }

    @Test fun aProvenDifferentTvCannotBeConfirmed() = runBlocking {
        saveTwo()
        assertNotNull(manager.confirmSame("a", found("192.168.1.11", serial("S-B"))))
        assertEquals("192.168.1.10", store.get("a")!!.preferred!!.host)
    }

    /** A key that travels unencrypted could be collected by whoever claims to be the TV. */
    @Test fun unprotectedCredentialsMoveOnlyWithTheUser() = runBlocking {
        manager.save(tv("a", "192.168.1.10", serial("S-A"), tls = false), mapOf("a-wifi" to "key"))
        val moved = found("192.168.1.50", serial("S-A"))
        assertEquals(Rediscovery.NEEDS_CONFIRMATION, manager.rediscovered("a", moved))
        assertEquals("192.168.1.10", store.get("a")!!.preferred!!.host)
        assertNull(manager.confirmSame("a", moved))
        assertEquals("192.168.1.50", store.get("a")!!.preferred!!.host)
        assertEquals("key", credentials.secrets["a-wifi"])
    }

    @Test fun typingAnotherAddressKeepsTheCredentialOnlyForTheSameTv() = runBlocking {
        saveTwo()
        network["192.168.1.70"] = setOf(serial("S-A"))
        val a = store.get("a")!!
        assertNull(manager.save(a.with(a.preferred!!.copy(host = "192.168.1.70"))))
        assertEquals("secret-a", credentials.secrets["a-wifi"])
        assertNull(manager.save(a.with(a.preferred!!.copy(host = "192.168.1.11"))))
        assertNull("this address belongs to TV b", credentials.secrets["a-wifi"])
        val b = store.get("b")!!
        manager.save(b.with(b.preferred!!.copy(host = "192.168.1.99")))
        assertNull("nobody answers there", credentials.secrets["b-wifi"])
    }

    /** Going away and coming back, even after other devices changed, leaves the device and its other connections alone. */
    @Test fun aTvThatReappearsIsTheSameDevice() = runBlocking {
        saveTwo()
        manager.saveConnection("a", SavedConnection("a-ir", "ir"))
        network.clear()
        val search = DeviceMatcher.group(listOf(answer("192.168.1.11", serial("S-B"))))
        assertTrue(search.none { DeviceMatcher.match(it, listOf(store.get("a")!!)) != KnownDevice.None })
        assertEquals(2, store.all.value.size)
        assertEquals(Rediscovery.MOVED, manager.rediscovered("a", found("192.168.1.80", serial("S-A"))))
        val device = store.get("a")!!
        assertEquals(listOf("a-wifi", "a-ir"), device.connections.map { it.id })
        assertEquals("TV a", device.name)
        assertEquals("secret-a", credentials.secrets["a-wifi"])
    }

    @Test fun anIdentifierBelongsToOneDevice() = runBlocking {
        saveTwo()
        manager.paired("b", "b-wifi", 8002, true, "new", setOf(serial("S-A"), mac("a0:b1:c2:d3:e4:f5")))
        assertEquals(setOf(serial("S-B"), mac("a0:b1:c2:d3:e4:f5")), store.get("b")!!.identifiers)
    }

    @Test fun aProvenIdentityIsNotReplaced() = runBlocking {
        manager.save(tv("a", "192.168.1.10"))
        manager.identified("a", setOf(serial("S-A")))
        manager.identified("a", setOf(serial("S-X")))
        assertEquals(setOf(serial("S-A")), store.get("a")!!.identifiers)
    }

    @Test fun hostNamesFollowTheDeviceByThemselves() = runBlocking {
        val device = tv("a", "tv.local", serial("S-A"))
        manager.save(device)
        assertEquals(Rediscovery.UNCHANGED, manager.rediscovered("a", found("192.168.1.50", serial("S-A"))))
        assertEquals("tv.local", store.get("a")!!.preferred!!.host)
    }
}
