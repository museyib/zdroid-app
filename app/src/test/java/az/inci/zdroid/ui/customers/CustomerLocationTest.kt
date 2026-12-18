package az.inci.zdroid.ui.customers

import az.inci.zdroid.api.CustomerLocationDto
import org.junit.Assert.assertEquals
import org.junit.Test

class CustomerLocationTest {

    @Test
    fun onlyCustomersWithBothCoordinatesHaveALocation() {
        val byCustomer = CustomerRules.locations(listOf(
            CustomerLocationDto("b001", " 40.4093 ", "49.8671"),
            CustomerLocationDto("B002", "40.1", null),
            CustomerLocationDto("B003", "", "49.1"),
            CustomerLocationDto(null, "40.1", "49.1"),
        ))
        assertEquals("codes matched in any case, coordinates trimmed", mapOf("B001" to ("40.4093" to "49.8671")), byCustomer)
    }

    @Test
    fun theLocationOpensInGoogleMapsAsLegacy() {
        assertEquals("https://www.google.com/maps/search/?api=1&query=40.4093,49.8671", CustomerRules.mapsUrl("40.4093", "49.8671"))
    }
}
