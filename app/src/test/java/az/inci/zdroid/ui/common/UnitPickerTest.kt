package az.inci.zdroid.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class UnitPickerTest {
    private val units = listOf(UnitOption("SM01", "Baş ofis"), UnitOption("SM01-04", "Bakı 4"), UnitOption("SM09", null))

    @Test
    fun searchMatchesCodeOrNameAndKeepsTheHierarchyOrder() {
        assertEquals(units, UnitPickerRules.filter(units, " "))
        assertEquals(listOf("SM01", "SM01-04"), UnitPickerRules.filter(units, "sm01").map { it.code })
        assertEquals(listOf("SM01-04"), UnitPickerRules.filter(units, "BAKI").map { it.code })
        assertEquals(listOf("SM09"), UnitPickerRules.filter(units, "09").map { it.code })
    }

    @Test
    fun aDocumentMayBeBookedToTheCustomersUnitOrTheManagersOwn() {
        val names = mapOf("SM11" to "B/M-BAKI 4", "48" to "Bakı 4 - Ş.A.")
        assertEquals(listOf(UnitOption("48", "Bakı 4"), UnitOption("SM11", "B/M-BAKI 4")),
            UnitPickerRules.bookingUnits("48", "Bakı 4", "SM11", names))
        assertEquals("several own units, the customer's not repeated", listOf("SM11", "SM09"),
            UnitPickerRules.bookingUnits("SM11", null, " SM11, SM09 ,", names).map { it.code })
        assertEquals("SM11 named from the list", "B/M-BAKI 4", UnitPickerRules.bookingUnits("SM11", null, null, names).single().name)
        assertEquals(listOf("SM11"), UnitPickerRules.bookingUnits(null, null, "SM11", emptyMap()).map { it.code })
    }

    @Test
    fun unitNamesAskTheServerOnlyOnceAndOnlyForMissingNames() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val names = UnitNames({ listOf(az.inci.zdroid.data.local.SalesUnitRow("48", "Bakı 4")) },
            { calls++; listOf(UnitOption("SM11", "B/M-BAKI 4"), UnitOption("48", "other")) })
        assertEquals("Bakı 4", names.names(listOf("48"))["48"])
        assertEquals(0, calls)
        val all = names.names(listOf("48", "SM11"))
        assertEquals("the device's name wins", "Bakı 4", all["48"])
        assertEquals("B/M-BAKI 4", all["SM11"])
        names.names(listOf("SM11", "X"))
        assertEquals(1, calls)
    }

    @Test
    fun theLabelShowsCodeAndName() {
        assertEquals("SM01-04 - Bakı 4", units[1].label)
        assertEquals("SM09", units[2].label)
        assertEquals("X", UnitOption("X", "X").label)
    }
}
