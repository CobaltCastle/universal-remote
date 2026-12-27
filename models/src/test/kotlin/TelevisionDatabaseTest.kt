package io.github.rakiir.universalremote.models

import io.github.rakiir.universalremote.models.catalog.CatalogParser
import io.github.rakiir.universalremote.models.catalog.CatalogValidationException
import io.github.rakiir.universalremote.models.catalog.CompatibilityDefinition
import io.github.rakiir.universalremote.models.catalog.ManufacturerDefinition
import io.github.rakiir.universalremote.models.catalog.MatchLevel
import io.github.rakiir.universalremote.models.catalog.ModelFamilyDefinition
import io.github.rakiir.universalremote.models.catalog.Support
import io.github.rakiir.universalremote.models.catalog.TelevisionDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Against the catalog bundled in the app, so that a change to the data that breaks a lookup is noticed. */
class TelevisionDatabaseTest {
    private val catalog = CatalogParser.parse(File("../app/src/main/assets/catalog/catalog.json").readText())
    private val database = TelevisionDatabase(catalog)

    private fun protocols(manufacturerId: String, model: String?) =
        database.protocols(database.identify(manufacturerId, model)!!).map { it.protocol.id }

    @Test fun manufacturersAreSearchable() {
        val all = database.manufacturers().map { it.name }
        assertTrue(all.containsAll(listOf("Samsung", "LG", "Sony", "Roku", "TCL", "Hisense", "Vizio", "Philips", "Panasonic", "Sharp", "Toshiba", "Insignia")))
        assertEquals(all.sortedBy { it.lowercase() }, all)
        assertEquals(listOf("Sony"), database.manufacturers(" sony").map { it.name })
        assertEquals("a match at the start comes first", "Sharp", database.manufacturers("sh").first().name)
        assertTrue(database.manufacturers("no such maker").isEmpty())
    }

    @Test fun announcedNamesLeadToTheManufacturer() {
        assertEquals("samsung", database.manufacturerNamed("Samsung Electronics")?.id)
        assertEquals("lg", database.manufacturerNamed("LG Electronics.")?.id)
        assertEquals("sony", database.manufacturerNamed("Sony Corporation")?.id)
        assertNull(database.manufacturerNamed("LGTM Industries"))
        assertNull(database.manufacturerNamed(""))
    }

    @Test fun modelNumbersAreFoundHoweverTheyAreWritten() {
        for (typed in listOf("XBR-65X900H", "xbr65x900h", " XBR 65 X900H ")) {
            val selection = database.identify("sony", typed)!!
            assertEquals(MatchLevel.MODEL, selection.level)
            assertEquals("sony-android", selection.family!!.id)
        }
    }

    /** One maker's TVs differ: the family decides which protocols are offered. */
    @Test fun familiesAreRecognisedByTheirModelNumber() {
        fun family(maker: String, model: String) = database.identify(maker, model)!!.family?.id
        assertEquals("samsung-tizen-tv", family("samsung", "QN75QN85DAFXZA"))
        assertEquals("samsung-pre-tizen", family("samsung", "UN48J5000"))
        assertEquals("lg-webos-2014", family("lg", "OLED77G3PUA"))
        assertEquals("tcl-roku", family("tcl", "50S435"))
        assertEquals("tcl-google", family("tcl", "65S546"))
        assertEquals("tcl-fire", family("tcl", "43S551F"))
        assertEquals("hisense-roku", family("hisense", "50R6G"))
        assertEquals("vizio-smartcast-tv", family("vizio", "V435-J01"))
        assertEquals("vizio-pre-smartcast", family("vizio", "E420i-A0"))
        assertEquals("insignia-fire", family("insignia", "NS-50DF710NA21"))
        assertNull("Samsung's family names belong to Samsung", family("lg", "QN55Q60TAFXZA"))
    }

    @Test fun protocolsDependOnTheModel() {
        assertEquals(listOf("roku-ecp"), protocols("tcl", "55S425"))
        assertEquals("android-tv", protocols("tcl", "65R646").first())
        assertEquals(setOf("android-tv", "sony-bravia", "bluetooth-hid"), protocols("sony", "XR-65A80L").toSet())
        assertEquals("a TV without network control offers none", emptyList<String>(), protocols("samsung", "UN55H6350"))
        val roku = database.protocols(database.identify("tcl", "55S425")!!).single()
        assertEquals(Support.KNOWN, roku.support)
        assertEquals(8060, roku.driver!!.controlPorts.first().port)
        assertTrue(roku.protocol.powerControl && roku.protocol.stateFeedback)
        assertEquals("roku-tv", roku.commands.id)
    }

    @Test fun unknownModelsAreHandledByManufacturer() {
        for (model in listOf(null, "", "XYZ-1")) {
            val selection = database.identify("tcl", model)!!
            assertEquals(MatchLevel.MANUFACTURER, selection.level)
            assertNull(selection.family)
            val found = database.protocols(selection)
            assertEquals(setOf("roku-ecp", "android-tv", "bluetooth-hid"), found.map { it.protocol.id }.toSet())
            assertTrue("nothing is promised", found.none { it.support == Support.KNOWN })
        }
        assertNull(database.identify("no-such-maker", "X"))
    }

    @Test fun modelListCanBeSearchedByNumberNameAndYear() {
        val all = database.models("tcl")
        assertEquals(3, all.size)
        assertTrue(all.all { it.modelNumber == null })
        assertEquals("55S425", database.models("tcl", "s425").first().modelNumber)
        assertEquals("tcl-roku", database.models("tcl", "roku").single().family.id)
        assertEquals("tcl-fire" to null, database.models("tcl", "43S551F").single().let { it.family.id to it.modelNumber })
        assertEquals(setOf("samsung-pre-tizen"), database.models("samsung", "2012").map { it.family.id }.toSet())
        assertTrue(database.models("tcl", "zzz").isEmpty())
    }

    @Test fun infraredProfilesForTheFamilyComeFirst() {
        fun profiles(maker: String, model: String?) = database.irProfiles(database.identify(maker, model)!!).map { it.profile.id }
        assertEquals("roku-tv", profiles("tcl", "55S425").first())
        assertEquals("tcl-android", profiles("tcl", "55S446").first())
        assertEquals(setOf("roku-tv", "tcl-android"), profiles("tcl", null).toSet())
        assertEquals(listOf("samsung-tv"), profiles("samsung", "UN55H6350"))
        assertEquals(catalog.irProfiles.size, database.allIrProfiles().size)
    }

    @Test fun everyKnownModelBelongsToTheFamilyItsNumberSuggests() {
        catalog.televisionModels.forEach { model ->
            val byPattern = TelevisionDatabase(catalog.copy(televisionModels = emptyList())).identify(model.manufacturerId, model.modelNumber)!!
            assertEquals(model.modelNumber, model.familyId, byPattern.family?.id)
        }
    }

    /** Adding a maker is a change to the data only. */
    @Test fun aNewManufacturerNeedsNoCode() {
        val extended = catalog.copy(
            manufacturers = catalog.manufacturers + ManufacturerDefinition("acme", "Acme"),
            modelFamilies = catalog.modelFamilies + ModelFamilyDefinition("acme-tv", "acme", "Acme TV", "Roku TV", modelPatterns = listOf("AC\\d+")),
            compatibility = catalog.compatibility + CompatibilityDefinition("acme", "acme-tv", "roku-ecp", "roku-tv", Support.KNOWN),
        )
        CatalogParser.validate(extended)
        val acme = TelevisionDatabase(extended)
        assertEquals("acme", acme.manufacturers("acm").single().id)
        assertEquals("roku-ecp", acme.protocols(acme.identify("acme", "AC-100")!!).single().protocol.id)
    }

    @Test fun brokenTelevisionDataIsRejected() {
        fun problems(broken: io.github.rakiir.universalremote.models.catalog.DeviceCatalog) =
            runCatching { CatalogParser.validate(broken) }.exceptionOrNull() as? CatalogValidationException
        val family = catalog.modelFamilies.first()
        val entry = catalog.compatibility.first()
        val profile = catalog.irProfiles.first()
        val driver = catalog.networkDrivers.first()
        listOf(
            catalog.copy(modelFamilies = catalog.modelFamilies + family),
            catalog.copy(modelFamilies = catalog.modelFamilies + family.copy(id = "x", modelPatterns = listOf("("))),
            catalog.copy(modelFamilies = catalog.modelFamilies + family.copy(id = "x", yearFrom = 2020, yearTo = 2010)),
            catalog.copy(televisionModels = catalog.televisionModels + catalog.televisionModels.first().copy(modelNumber = "Z", familyId = "nope")),
            catalog.copy(compatibility = catalog.compatibility + entry.copy(familyId = null, protocolId = "nope")),
            catalog.copy(compatibility = catalog.compatibility + entry),
            catalog.copy(irProfiles = catalog.irProfiles + profile.copy(id = "x", commandSetId = "roku-tv")),
            catalog.copy(irProfiles = catalog.irProfiles + profile.copy(id = "x", carrierHz = 38)),
            catalog.copy(networkDrivers = catalog.networkDrivers.drop(1) + driver.copy(controlPorts = emptyList())),
        ).forEachIndexed { index, broken -> assertTrue("case $index", problems(broken) != null) }
    }
}
