package az.inci.zdroid.ui.sales

import az.inci.zdroid.R
import az.inci.zdroid.data.local.ItemEntity
import az.inci.zdroid.ui.common.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocStateTest {

    private val item = ItemEntity("A1", null, "Dəftər", null, null, null, false)

    @Test
    fun anAddedItemIsNamedOnlyOnTheOpenItemList() {
        assertEquals(UiText.Res(R.string.item_added, listOf("Dəftər")), DocState(pick = Pick.Item()).addedMessage(item))
        assertNull("scanned on the document itself", DocState().addedMessage(item))
    }
}
