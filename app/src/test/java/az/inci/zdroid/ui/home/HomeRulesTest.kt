package az.inci.zdroid.ui.home

import az.inci.zdroid.api.UserScope
import az.inci.zdroid.data.local.SyncMetaEntity
import az.inci.zdroid.data.sync.Dataset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeRulesTest {
    private fun scope(company: String?, branch: String?, warehouse: String?) =
        UserScope(company, branch, "S01", warehouse, null, null, null, false, null, "P01")

    private fun meta(d: Dataset, checked: Long) = SyncMetaEntity(d.name, null, null, checked, checked, 1)

    @Test
    fun theProfileLineSkipsWhatIsMissing() {
        assertEquals("1000 / 01 · V1", HomeRules.profileLine(scope("1000", "01", "V1")))
        assertEquals("1000 · V1", HomeRules.profileLine(scope("1000", " ", "V1")))
        assertEquals("", HomeRules.profileLine(scope(null, null, null)))
    }

    @Test
    fun missingDatasetsAndTheOldestCheckAreSummarised() {
        assertEquals(Dataset.entries.size, HomeRules.missing(emptyList()))
        assertNull(HomeRules.oldestCheck(emptyList()))

        val stored = listOf(meta(Dataset.CATALOG, 500), meta(Dataset.CUSTOMERS, 300), SyncMetaEntity("OLD", null, null, 1, 1, 0))
        assertEquals(Dataset.entries.size - 2, HomeRules.missing(stored))
        assertEquals(300L, HomeRules.oldestCheck(stored))
    }
}