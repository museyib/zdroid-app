package az.inci.zdroid.api

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiErrorTest {

    @Test
    fun problemDetailGivesMessageAndCode() {
        val e = ApiError.fromBody(403, """{"title":"Forbidden","status":403,"detail":"This sales unit is not one of yours.","code":"sales_unit_not_allowed"}""")
        assertEquals("This sales unit is not one of yours.", e.message)
        assertEquals("sales_unit_not_allowed", e.code)
        assertEquals(403, e.status)
    }

    @Test
    fun bodyThatIsNotJsonFallsBackToAStatusMessage() {
        val e = ApiError.fromBody(502, "<html>Bad gateway</html>")
        assertEquals("The server had a problem. Try again later.", e.message)
    }

    @Test
    fun upgradeRequiredIsRecognised() {
        assertTrue(ApiError.fromBody(426, null).isUpgradeRequired)
    }

    @Test
    fun networkFailureIsRecognised() {
        val e = ApiError.from(IOException("timeout"))
        assertTrue(e.isNetwork)
        assertEquals("network", e.code)
    }
}
