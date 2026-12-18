package az.inci.zdroid.api

/** Request and response bodies of zdroid-api, field names as the API sends them. */

data class LoginRequest(
    val userId: String,
    val password: String,
    /** Stable device identifier (ANDROID_ID). */
    val deviceId: String,
    /** "Phone" or "Tablet", as the legacy app reported. */
    val deviceType: String,
    val appVersion: Int,
)

data class RefreshRequest(val refreshToken: String)

data class TokenPair(
    val accessToken: String,
    val refreshToken: String,
    val tokenType: String?,
    /** Seconds until the access token expires. */
    val expiresIn: Long,
)

data class UserScope(
    val company: String?,
    val branch: String?,
    val salesUnitList: String?,
    val warehouse: String?,
    val orderWarehouse: String?,
    val itemClasses: String?,
    val brands: String?,
    val branchManager: Boolean,
    val warehouseList: String?,
    val priceCode: String?,
)

data class TerminalParam(
    val name: String?,
    val description: String?,
    val value: String?,
    val readOnly: Boolean,
    val displayOrder: String?,
    val hidden: Boolean,
)

data class MeResponse(
    val userId: String,
    val deviceId: String?,
    val scope: UserScope?,
    val permissions: List<String>?,
    val params: List<TerminalParam>?,
)

data class SalesUnitDto(val code: String, val name: String?)

/** [downloadable]: the server has the APK, so the app can update itself. */
data class AppReleaseDto(val versionCode: Int, val downloadable: Boolean = false)

/** The API's error body (RFC 9457 ProblemDetail plus a machine-readable code). */
data class Problem(
    val title: String?,
    val status: Int?,
    val detail: String?,
    val code: String?,
    val requestId: String?,
    /** With 409 open_documents: the unfinished documents. */
    val documents: List<BlockingDocument>?,
    /** With 400 unknown_items: the item codes the ERP does not have. */
    val items: List<String>? = null,
    /** With 409 document_locked: who has the document open, and since when. */
    val lockedBy: String? = null,
    val lockedAt: String? = null,
)

/** A document that blocks reloading the catalog: finish or close it first. */
data class BlockingDocument(val type: String?, val trxNo: String?, val date: String?, val otherWarehouse: String?)
