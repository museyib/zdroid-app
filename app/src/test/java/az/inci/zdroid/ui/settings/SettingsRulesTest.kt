package az.inci.zdroid.ui.settings

import az.inci.zdroid.api.TerminalParam
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRulesTest {
    private fun p(name: String?, order: String?, hidden: Boolean = false) = TerminalParam(name, null, "v", false, order, hidden)

    @Test
    fun hiddenAndNamelessParamsAreLeftOutTheRestFollowTheDisplayOrder() {
        val params = listOf(p("C", "10"), p("A", "2"), p("SECRET", "1", hidden = true), p(null, "1"), p("B", null), p("D", "2"))
        assertEquals(listOf("A", "D", "C", "B"), SettingsRules.visibleParams(params).map { it.name })
    }

    @Test
    fun onlyTheRightPasswordClearsTheDatabase() = runTest {
        var cleared = 0
        val reset = DatabaseReset({ cleared++ })

        assertFalse(reset.reset("zdbadmin"))
        assertEquals(0, cleared)
        assertTrue(reset.reset(DatabaseReset.PASSWORD))
        assertEquals(1, cleared)
    }
}