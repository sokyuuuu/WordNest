package com.wordnest.ui.navigation

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.wordnest.data.study.StudyRequest
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Điểm vào điều hướng của một phiên học (data-model.md, contracts/navigation.md).
 * Dùng để quyết định nhãn thoát ("Về Tổ" / "Về Trang chủ") và chính sách quay lại.
 */
enum class StudyOrigin {
    HOME,
    DECK_DETAIL,
}

/**
 * Tham số tuyến học đã kiểm chứng cú pháp (chưa mang quyền sở hữu — quyền được kiểm tại Repository 006).
 */
data class StudyRouteArguments(
    val deckId: String?,
    val mode: StudySessionMode,
    val scope: StudyScope,
) {
    val origin: StudyOrigin
        get() = if (deckId != null) StudyOrigin.DECK_DETAIL else StudyOrigin.HOME

    fun toStudyRequest(userId: String): StudyRequest = StudyRequest(
        userId = userId,
        deckId = deckId,
        mode = mode,
        scope = scope,
    )
}

/** Kết quả phân tích route/tham số học có kiểu (contracts/navigation.md). */
sealed interface StudyRouteParseResult {
    data class Valid(
        val arguments: StudyRouteArguments,
        val request: StudyRequest,
    ) : StudyRouteParseResult {
        val origin: StudyOrigin get() = arguments.origin
    }

    data class InvalidStudyRequest(
        val reason: String,
    ) : StudyRouteParseResult
}

/**
 * Bộ dựng và phân tích route học & trang chuẩn bị có kiểu (007 + 009 — contracts/navigation.md):
 * - Giữ tương thích tuyệt đối với điểm vào cũ `"study"`.
 * - Hỗ trợ route trang chuẩn bị `"study_ready?deckId={deckId}&mode={mode}&scope={scope}"` (bắt buộc có `deckId`).
 * - Chỉ áp mặc định (`deckId = null`, `mode = flashcard`, `scope = due`) khi tham số vắng mặt ở route học;
 *   riêng route chuẩn bị luôn yêu cầu `deckId` không rỗng.
 * - Mọi tham số hiện diện nhưng rỗng/khoảng trắng, giá trị sai, lặp khóa hoặc lỗi giải mã `%XX`
 *   trả [StudyRouteParseResult.InvalidStudyRequest], tuyệt đối không rơi về học toàn kho.
 * - Tuyệt đối không nhận `userId` từ query route; UID luôn lấy từ phiên xác thực tại AppContainer.
 * - Phân biệt rõ [isStudyRoute] (`study` / `study?...`) với [isStudyReadyRoute] (`study_ready` / `study_ready?...`)
 *   để guard điều hướng không chặn chuyển tiếp từ trang chuẩn bị sang màn học.
 */
object StudyNavigation {
    const val BASE_ROUTE = "study"
    const val READY_BASE_ROUTE = "study_ready"
    const val ARG_DECK_ID = "deckId"
    const val ARG_MODE = "mode"
    const val ARG_SCOPE = "scope"

    const val ROUTE_PATTERN =
        "$BASE_ROUTE?$ARG_DECK_ID={$ARG_DECK_ID}&$ARG_MODE={$ARG_MODE}&$ARG_SCOPE={$ARG_SCOPE}"
    const val READY_ROUTE_PATTERN =
        "$READY_BASE_ROUTE?$ARG_DECK_ID={$ARG_DECK_ID}&$ARG_MODE={$ARG_MODE}&$ARG_SCOPE={$ARG_SCOPE}"

    private const val NAV_DEEP_LINK_PREFIX = "android-app://androidx.navigation/"

    val navArguments: List<NamedNavArgument> = listOf(
        navArgument(ARG_DECK_ID) {
            type = NavType.StringType
            nullable = true
            defaultValue = null
        },
        navArgument(ARG_MODE) {
            type = NavType.StringType
            nullable = true
            defaultValue = null
        },
        navArgument(ARG_SCOPE) {
            type = NavType.StringType
            nullable = true
            defaultValue = null
        },
    )

    /** Kiểm tra chính xác route màn làm bài (`study` hoặc `study?...`), không khớp nhầm `study_ready`. */
    fun isStudyRoute(route: String?): Boolean {
        if (route.isNullOrBlank()) return false
        return route == BASE_ROUTE || route.startsWith("$BASE_ROUTE?")
    }

    /** Kiểm tra chính xác route trang chuẩn bị (`study_ready` hoặc `study_ready?...`). */
    fun isStudyReadyRoute(route: String?): Boolean {
        if (route.isNullOrBlank()) return false
        return route == READY_BASE_ROUTE || route.startsWith("$READY_BASE_ROUTE?")
    }

    /** Kiểm tra route có thuộc luồng chuẩn bị hoặc đang làm bài hay không (chặn nhấn đúp từ Home/Tổ). */
    fun isAnyStudyRoute(route: String?): Boolean =
        isStudyRoute(route) || isStudyReadyRoute(route)

    /**
     * Dựng route học chính thức:
     * - Không có `deckId` với mặc định `(FLASHCARD, DUE)` -> `"study"` (tương thích v1.0/006).
     * - Không có `deckId` với mode/scope khác -> bỏ hẳn tham số `deckId`.
     * - Có `deckId` -> kiểm không rỗng và mã hóa percent-encoding đúng 1 lần theo RFC-3986.
     */
    fun buildRoute(
        deckId: String? = null,
        mode: StudySessionMode = StudySessionMode.FLASHCARD,
        scope: StudyScope = StudyScope.DUE,
    ): String {
        if (deckId == null) {
            return if (mode == StudySessionMode.FLASHCARD && scope == StudyScope.DUE) {
                BASE_ROUTE
            } else {
                "$BASE_ROUTE?$ARG_MODE=${mode.wireValue}&$ARG_SCOPE=${scope.wireValue}"
            }
        }
        require(deckId.isNotBlank()) { "deckId must not be blank when provided" }
        val encodedDeckId = percentEncode(deckId)
        return "$BASE_ROUTE?$ARG_DECK_ID=$encodedDeckId&$ARG_MODE=${mode.wireValue}&$ARG_SCOPE=${scope.wireValue}"
    }

    /**
     * Dựng route trang chuẩn bị học cho một Tổ cụ thể (009):
     * - Bắt buộc có `deckId` không rỗng, mã hóa percent-encoding đúng 1 lần theo RFC-3986.
     * - Không truyền danh sách từ hay `userId` qua route.
     */
    fun buildReadyRoute(
        deckId: String,
        mode: StudySessionMode,
        scope: StudyScope = StudyScope.DUE,
    ): String {
        require(deckId.isNotBlank()) { "deckId must not be blank for study_ready route" }
        val encodedDeckId = percentEncode(deckId)
        return "$READY_BASE_ROUTE?$ARG_DECK_ID=$encodedDeckId&$ARG_MODE=${mode.wireValue}&$ARG_SCOPE=${scope.wireValue}"
    }

    /**
     * Phân tích chuỗi route học thô (ví dụ `"study"`, `"study?deckId=deck-a&mode=type_in&scope=due"`).
     * Phát hiện khóa lặp, tham số present-empty/whitespace, mode/scope sai và lỗi percent-encoding.
     */
    fun parseRoute(
        rawRoute: String,
        currentUserId: String?,
    ): StudyRouteParseResult = parseRouteInternal(
        rawRoute = rawRoute,
        currentUserId = currentUserId,
        expectedBaseRoute = BASE_ROUTE,
        requireDeckId = false,
    )

    /**
     * Phân tích chuỗi route trang chuẩn bị (`"study_ready?deckId=...&mode=...&scope=..."`).
     * Bắt buộc có `deckId` hợp lệ (không rơi về toàn kho khi thiếu).
     */
    fun parseReadyRoute(
        rawRoute: String,
        currentUserId: String?,
    ): StudyRouteParseResult = parseRouteInternal(
        rawRoute = rawRoute,
        currentUserId = currentUserId,
        expectedBaseRoute = READY_BASE_ROUTE,
        requireDeckId = true,
    )

    /**
     * Phân tích [Bundle] từ `NavBackStackEntry.arguments` cho route màn học (`study`).
     * Ưu tiên kiểm tra URI gốc trong `NavController.KEY_DEEP_LINK_INTENT` nếu Navigation cung cấp
     * để bắt đủ khóa lặp, lỗi mã hóa và phân biệt `study` với `study?deckId=`.
     */
    fun parseNavArguments(
        arguments: Bundle?,
        currentUserId: String?,
    ): StudyRouteParseResult = parseNavArgumentsInternal(
        arguments = arguments,
        currentUserId = currentUserId,
        expectedBaseRoute = BASE_ROUTE,
        expectedRoutePattern = ROUTE_PATTERN,
        requireDeckId = false,
    )

    /** Phân tích [Bundle] từ `NavBackStackEntry.arguments` cho route trang chuẩn bị (`study_ready`). */
    fun parseReadyNavArguments(
        arguments: Bundle?,
        currentUserId: String?,
    ): StudyRouteParseResult = parseNavArgumentsInternal(
        arguments = arguments,
        currentUserId = currentUserId,
        expectedBaseRoute = READY_BASE_ROUTE,
        expectedRoutePattern = READY_ROUTE_PATTERN,
        requireDeckId = true,
    )

    private fun parseNavArgumentsInternal(
        arguments: Bundle?,
        currentUserId: String?,
        expectedBaseRoute: String,
        expectedRoutePattern: String,
        requireDeckId: Boolean,
    ): StudyRouteParseResult {
        val deepLinkUri = extractDeepLinkUri(arguments)
        val templateUri = "$NAV_DEEP_LINK_PREFIX$expectedRoutePattern"
        // Navigation Compose 2.10+ có thể gắn URI mẫu chưa thay placeholder (vd. "...?deckId={deckId}&mode={mode}&scope={scope}")
        // vào KEY_DEEP_LINK_INTENT; chỉ phân tích trực tiếp URI khi đó là URI thực tế đã truyền.
        if (deepLinkUri != null && deepLinkUri != templateUri) {
            return parseRouteInternal(
                rawRoute = deepLinkUri,
                currentUserId = currentUserId,
                expectedBaseRoute = expectedBaseRoute,
                requireDeckId = requireDeckId,
            )
        }
        val uid = currentUserId?.takeIf { it.isNotBlank() }
            ?: return StudyRouteParseResult.InvalidStudyRequest("Phiên đăng nhập chưa sẵn sàng để bắt đầu học.")

        val deckIdPresent = arguments?.containsKey(ARG_DECK_ID) == true &&
            arguments.getString(ARG_DECK_ID) != null
        val deckIdVal = arguments?.getString(ARG_DECK_ID)
        val modeVal = arguments?.getString(ARG_MODE)
        val scopeVal = arguments?.getString(ARG_SCOPE)

        return validateParsedValues(
            deckIdPresent = deckIdPresent,
            decodedDeckId = deckIdVal,
            modePresent = modeVal != null,
            decodedMode = modeVal,
            scopePresent = scopeVal != null,
            decodedScope = scopeVal,
            authenticatedUserId = uid,
            requireDeckId = requireDeckId,
        )
    }

    private fun parseRouteInternal(
        rawRoute: String,
        currentUserId: String?,
        expectedBaseRoute: String,
        requireDeckId: Boolean,
    ): StudyRouteParseResult {
        val uid = currentUserId?.takeIf { it.isNotBlank() }
            ?: return StudyRouteParseResult.InvalidStudyRequest("Phiên đăng nhập chưa sẵn sàng để bắt đầu học.")

        val normalizedRoute = rawRoute.removePrefix(NAV_DEEP_LINK_PREFIX)
        val queryIdx = normalizedRoute.indexOf('?')
        val path = if (queryIdx >= 0) normalizedRoute.substring(0, queryIdx) else normalizedRoute
        if (path != expectedBaseRoute) {
            return StudyRouteParseResult.InvalidStudyRequest("Đường dẫn học không hợp lệ.")
        }

        if (queryIdx < 0) {
            if (requireDeckId) {
                return StudyRouteParseResult.InvalidStudyRequest("Thiếu mã Tổ học cho trang chuẩn bị.")
            }
            val args = StudyRouteArguments(
                deckId = null,
                mode = StudySessionMode.FLASHCARD,
                scope = StudyScope.DUE,
            )
            return StudyRouteParseResult.Valid(args, args.toStudyRequest(uid))
        }

        val queryString = normalizedRoute.substring(queryIdx + 1)
        if (queryString.isEmpty()) {
            if (requireDeckId) {
                return StudyRouteParseResult.InvalidStudyRequest("Thiếu mã Tổ học cho trang chuẩn bị.")
            }
            val args = StudyRouteArguments(
                deckId = null,
                mode = StudySessionMode.FLASHCARD,
                scope = StudyScope.DUE,
            )
            return StudyRouteParseResult.Valid(args, args.toStudyRequest(uid))
        }

        val seenKeys = HashSet<String>()
        var deckIdPresent = false
        var rawDeckId: String? = null
        var modePresent = false
        var rawMode: String? = null
        var scopePresent = false
        var rawScope: String? = null

        val pairs = queryString.split('&')
        for (pair in pairs) {
            if (pair.isEmpty()) {
                return StudyRouteParseResult.InvalidStudyRequest("Tham số đường dẫn học không hợp lệ.")
            }
            val eqIdx = pair.indexOf('=')
            val rawKey = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val rawVal = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""

            val key = percentDecodeOrNull(rawKey)
                ?: return StudyRouteParseResult.InvalidStudyRequest("Không thể giải mã tên tham số đường dẫn học.")
            if (key.isEmpty()) {
                return StudyRouteParseResult.InvalidStudyRequest("Tham số đường dẫn học không hợp lệ.")
            }
            if (!seenKeys.add(key)) {
                return StudyRouteParseResult.InvalidStudyRequest("Tham số “$key” bị lặp lại trong đường dẫn học.")
            }

            // Bỏ qua hoàn toàn query userId nếu có liên kết tự tạo (contracts/navigation.md).
            if (key == "userId") continue

            val decodedVal = percentDecodeOrNull(rawVal)
                ?: return StudyRouteParseResult.InvalidStudyRequest("Giá trị tham số “$key” bị lỗi mã hóa.")

            when (key) {
                ARG_DECK_ID -> {
                    deckIdPresent = true
                    rawDeckId = decodedVal
                }
                ARG_MODE -> {
                    modePresent = true
                    rawMode = decodedVal
                }
                ARG_SCOPE -> {
                    scopePresent = true
                    rawScope = decodedVal
                }
                else -> {
                    return StudyRouteParseResult.InvalidStudyRequest("Tham số “$key” không được hỗ trợ.")
                }
            }
        }

        return validateParsedValues(
            deckIdPresent = deckIdPresent,
            decodedDeckId = rawDeckId,
            modePresent = modePresent,
            decodedMode = rawMode,
            scopePresent = scopePresent,
            decodedScope = rawScope,
            authenticatedUserId = uid,
            requireDeckId = requireDeckId,
        )
    }

    private fun validateParsedValues(
        deckIdPresent: Boolean,
        decodedDeckId: String?,
        modePresent: Boolean,
        decodedMode: String?,
        scopePresent: Boolean,
        decodedScope: String?,
        authenticatedUserId: String,
        requireDeckId: Boolean,
    ): StudyRouteParseResult {
        val resolvedDeckId: String? = if (deckIdPresent) {
            if (decodedDeckId.isNullOrBlank()) {
                return StudyRouteParseResult.InvalidStudyRequest("Mã Tổ học không hợp lệ hoặc đang để trống.")
            }
            decodedDeckId
        } else if (requireDeckId) {
            return StudyRouteParseResult.InvalidStudyRequest("Thiếu mã Tổ học cho trang chuẩn bị.")
        } else {
            null
        }

        val resolvedMode: StudySessionMode = if (modePresent) {
            StudySessionMode.fromWireOrNull(decodedMode)
                ?: return StudyRouteParseResult.InvalidStudyRequest("Cách học được yêu cầu không hợp lệ.")
        } else {
            StudySessionMode.FLASHCARD
        }

        val resolvedScope: StudyScope = if (scopePresent) {
            StudyScope.fromWireOrNull(decodedScope)
                ?: return StudyRouteParseResult.InvalidStudyRequest("Phạm vi ôn tập được yêu cầu không hợp lệ.")
        } else {
            StudyScope.DUE
        }

        val args = StudyRouteArguments(
            deckId = resolvedDeckId,
            mode = resolvedMode,
            scope = resolvedScope,
        )
        return StudyRouteParseResult.Valid(
            arguments = args,
            request = args.toStudyRequest(authenticatedUserId),
        )
    }

    @Suppress("DEPRECATION")
    private fun extractDeepLinkUri(arguments: Bundle?): String? {
        if (arguments == null) return null
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arguments.getParcelable(NavController.KEY_DEEP_LINK_INTENT, Intent::class.java)
        } else {
            arguments.getParcelable(NavController.KEY_DEEP_LINK_INTENT)
        }
        return intent?.dataString?.takeIf { it.isNotBlank() }
    }

    /** Mã hóa RFC-3986 an toàn cho query value (giữ `[A-Za-z0-9-_.~]`, mã hóa UTF-8 thành `%XX`). */
    internal fun percentEncode(input: String): String {
        val bytes = input.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val ch = b.toInt() and 0xFF
            if (isUnreserved(ch)) {
                sb.append(ch.toChar())
            } else {
                sb.append('%')
                sb.append(HEX_DIGITS[ch ushr 4])
                sb.append(HEX_DIGITS[ch and 0x0F])
            }
        }
        return sb.toString()
    }

    /** Giải mã percent-encoding nghiêm ngặt; trả `null` nếu gặp `%` thiếu hoặc sai ký tự hex. */
    internal fun percentDecodeOrNull(input: String): String? {
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c == '%') {
                if (i + 2 >= input.length) return null
                val hi = hexValue(input[i + 1])
                val lo = hexValue(input[i + 2])
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val utf8 = c.toString().toByteArray(StandardCharsets.UTF_8)
                out.write(utf8, 0, utf8.size)
                i++
            }
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun isUnreserved(ch: Int): Boolean =
        (ch in 'A'.code..'Z'.code) ||
            (ch in 'a'.code..'z'.code) ||
            (ch in '0'.code..'9'.code) ||
            ch == '-'.code ||
            ch == '_'.code ||
            ch == '.'.code ||
            ch == '~'.code

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }

    private const val HEX_DIGITS = "0123456789ABCDEF"
}
