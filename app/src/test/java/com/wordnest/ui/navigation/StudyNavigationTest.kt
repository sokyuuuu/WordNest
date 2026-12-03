package com.wordnest.ui.navigation

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.test.core.app.ApplicationProvider
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Kiểm thử hợp đồng điều hướng học theo Tổ (T005, FR-010, FR-013, contracts/navigation.md):
 * - Route cũ "study", giá trị mặc định khi tham số vắng.
 * - Đủ 3 mode × 2 scope.
 * - Roundtrip deckId có ký tự đặc biệt (`/`, `?`, `&`, `=`, `%`, `+`, tiếng Việt có dấu).
 * - Tham số sai/lặp, deckId có mặt nhưng rỗng/chỉ khoảng trắng, lỗi percent-encoding -> InvalidStudyRequest.
 * - Không bao giờ lấy userId từ query route.
 */
@RunWith(RobolectricTestRunner::class)
class StudyNavigationTest {

    private val authUid = "auth-user-real"

    @Test
    fun legacyStudyRoute_defaultsToGlobalFlashcardDueWithAuthUid() {
        val parsed = StudyNavigation.parseRoute("study", currentUserId = authUid)
        assertTrue(parsed is StudyRouteParseResult.Valid)
        val valid = parsed as StudyRouteParseResult.Valid
        assertNull(valid.arguments.deckId)
        assertEquals(StudySessionMode.FLASHCARD, valid.arguments.mode)
        assertEquals(StudyScope.DUE, valid.arguments.scope)
        assertEquals(authUid, valid.request.userId)
        assertNull(valid.request.deckId)
        assertEquals(StudySessionMode.FLASHCARD, valid.request.mode)
        assertEquals(StudyScope.DUE, valid.request.scope)
        assertEquals(StudyOrigin.HOME, valid.origin)
    }

    @Test
    fun allThreeModesAndTwoScopes_roundTripThroughBuildAndParse() {
        for (mode in StudySessionMode.entries) {
            for (scope in StudyScope.entries) {
                val deckRoute = StudyNavigation.buildRoute(
                    deckId = "deck-a",
                    mode = mode,
                    scope = scope,
                )
                val parsedDeck = StudyNavigation.parseRoute(deckRoute, currentUserId = authUid)
                assertTrue("Expected Valid for $deckRoute", parsedDeck is StudyRouteParseResult.Valid)
                val validDeck = parsedDeck as StudyRouteParseResult.Valid
                assertEquals("deck-a", validDeck.request.deckId)
                assertEquals(mode, validDeck.request.mode)
                assertEquals(scope, validDeck.request.scope)
                assertEquals(authUid, validDeck.request.userId)
                assertEquals(StudyOrigin.DECK_DETAIL, validDeck.origin)

                val globalRoute = StudyNavigation.buildRoute(
                    deckId = null,
                    mode = mode,
                    scope = scope,
                )
                val parsedGlobal = StudyNavigation.parseRoute(globalRoute, currentUserId = authUid)
                assertTrue("Expected Valid for $globalRoute", parsedGlobal is StudyRouteParseResult.Valid)
                val validGlobal = parsedGlobal as StudyRouteParseResult.Valid
                assertNull(validGlobal.request.deckId)
                assertEquals(mode, validGlobal.request.mode)
                assertEquals(scope, validGlobal.request.scope)
                assertEquals(StudyOrigin.HOME, validGlobal.origin)
            }
        }
    }

    @Test
    fun buildRoute_omitsDeckIdForGlobalDefaultAndProducesLegacyStudyRoute() {
        assertEquals(
            "study",
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE),
        )
        val globalQuizAll = StudyNavigation.buildRoute(
            deckId = null,
            mode = StudySessionMode.QUIZ,
            scope = StudyScope.ALL,
        )
        assertTrue(!globalQuizAll.contains("deckId"))
        assertEquals("study?mode=quiz&scope=all", globalQuizAll)
    }

    @Test
    fun buildRoute_rejectsBlankDeckId() {
        assertThrows(IllegalArgumentException::class.java) {
            StudyNavigation.buildRoute(deckId = "", mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE)
        }
        assertThrows(IllegalArgumentException::class.java) {
            StudyNavigation.buildRoute(deckId = "   ", mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE)
        }
    }

    @Test
    fun specialCharacterDeckId_roundTripsExactlyOnceEncodedAndDecoded() {
        val trickyIds = listOf(
            "deck/a?b=1&c=2#frag",
            "deck+plus space%20raw%2F",
            "tổ-tiếng-việt/có-dấu?k=v&x=1",
            "null",
        )
        for (id in trickyIds) {
            val route = StudyNavigation.buildRoute(
                deckId = id,
                mode = StudySessionMode.TYPE_IN,
                scope = StudyScope.DUE,
            )
            val parsed = StudyNavigation.parseRoute(route, currentUserId = authUid)
            assertTrue("Expected Valid for id=$id, route=$route", parsed is StudyRouteParseResult.Valid)
            assertEquals(id, (parsed as StudyRouteParseResult.Valid).request.deckId)
        }
    }

    @Test
    fun presentEmptyOrWhitespaceDeckId_isRejectedAndDoesNotFallbackToGlobal() {
        val invalidRoutes = listOf(
            "study?deckId=",
            "study?deckId=&mode=flashcard&scope=due",
            "study?deckId=%20%20&mode=quiz&scope=all",
            "study?deckId=%09%0A",
            "study?deckId",
        )
        for (route in invalidRoutes) {
            val parsed = StudyNavigation.parseRoute(route, currentUserId = authUid)
            assertTrue("Expected InvalidStudyRequest for $route, got $parsed", parsed is StudyRouteParseResult.InvalidStudyRequest)
        }
    }

    @Test
    fun invalidModeOrScopeOrDuplicateParamsOrMalformedEncoding_returnsInvalidStudyRequest() {
        val invalidRoutes = listOf(
            "study?mode=unknown",
            "study?mode=",
            "study?mode=statistics",
            "study?mode=flashcard_result",
            "study?scope=future",
            "study?scope=",
            "study?mode=quiz&mode=flashcard",
            "study?scope=due&scope=all",
            "study?deckId=a&deckId=b",
            "study?deckId=bad%ZZid",
            "study?deckId=trailing%",
            "study?deckId=short%2",
            "other?deckId=a",
        )
        for (route in invalidRoutes) {
            val parsed = StudyNavigation.parseRoute(route, currentUserId = authUid)
            assertTrue("Expected InvalidStudyRequest for $route, got $parsed", parsed is StudyRouteParseResult.InvalidStudyRequest)
        }
    }

    @Test
    fun queryUserIdIsNeverTrusted_alwaysUsesAuthenticatedUserId() {
        val parsed = StudyNavigation.parseRoute(
            "study?userId=attacker-uid&deckId=deck-a&mode=type_in&scope=due",
            currentUserId = authUid,
        )
        assertTrue(parsed is StudyRouteParseResult.Valid)
        val valid = parsed as StudyRouteParseResult.Valid
        assertEquals(authUid, valid.request.userId)
        assertEquals("deck-a", valid.request.deckId)
        assertEquals(StudySessionMode.TYPE_IN, valid.request.mode)
        assertEquals(StudyScope.DUE, valid.request.scope)
    }

    @Test
    fun missingOrBlankAuthenticatedUser_returnsInvalidStudyRequest() {
        val nullUser = StudyNavigation.parseRoute("study?deckId=deck-a", currentUserId = null)
        val blankUser = StudyNavigation.parseRoute("study", currentUserId = "   ")
        assertTrue(nullUser is StudyRouteParseResult.InvalidStudyRequest)
        assertTrue(blankUser is StudyRouteParseResult.InvalidStudyRequest)
    }

    @Test
    fun parseNavBundle_handlesDeepLinkUriAndPlainArgumentsCorrectly() {
        // 1. Plain Bundle with all absent -> legacy global flashcard due
        val emptyBundle = Bundle()
        val fromEmpty = StudyNavigation.parseNavArguments(emptyBundle, currentUserId = authUid)
        assertTrue(fromEmpty is StudyRouteParseResult.Valid)
        assertNull((fromEmpty as StudyRouteParseResult.Valid).request.deckId)

        // 2. Plain Bundle with present empty deckId -> InvalidStudyRequest
        val blankDeckBundle = Bundle().apply { putString("deckId", "") }
        assertTrue(StudyNavigation.parseNavArguments(blankDeckBundle, currentUserId = authUid) is StudyRouteParseResult.InvalidStudyRequest)

        // 3. Navigation deep link Intent with duplicate mode -> caught as InvalidStudyRequest
        val dupIntentBundle = Bundle().apply {
            putParcelable(
                NavController.KEY_DEEP_LINK_INTENT,
                Intent(Intent.ACTION_VIEW, Uri.parse("android-app://androidx.navigation/study?mode=quiz&mode=type_in")),
            )
        }
        assertTrue(StudyNavigation.parseNavArguments(dupIntentBundle, currentUserId = authUid) is StudyRouteParseResult.InvalidStudyRequest)

        // 4. Navigation deep link Intent with encoded special deckId -> decoded once cleanly
        val encodedRoute = StudyNavigation.buildRoute("deck/1?a=b&c=d", StudySessionMode.QUIZ, StudyScope.ALL)
        val validIntentBundle = Bundle().apply {
            putParcelable(
                NavController.KEY_DEEP_LINK_INTENT,
                Intent(Intent.ACTION_VIEW, Uri.parse("android-app://androidx.navigation/$encodedRoute")),
            )
        }
        val fromIntent = StudyNavigation.parseNavArguments(validIntentBundle, currentUserId = authUid)
        assertTrue(fromIntent is StudyRouteParseResult.Valid)
        val valid = fromIntent as StudyRouteParseResult.Valid
        assertEquals("deck/1?a=b&c=d", valid.request.deckId)
        assertEquals(StudySessionMode.QUIZ, valid.request.mode)
        assertEquals(StudyScope.ALL, valid.request.scope)
    }

    @Test
    fun realNavHostController_globalAndDeckRoutes_parseAsValid() {
        val navController = NavHostController(ApplicationProvider.getApplicationContext()).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph = createGraph(startDestination = "home") {
                composable("home") {}
                composable(
                    route = StudyNavigation.ROUTE_PATTERN,
                    arguments = StudyNavigation.navArguments,
                ) {}
            }
        }

        // 1. Bắt đầu học từ Trang chủ ("study")
        navController.navigate(StudyNavigation.buildRoute())
        val homeParsed = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        )
        assertTrue("Expected Valid for global route, got $homeParsed", homeParsed is StudyRouteParseResult.Valid)
        val validHome = homeParsed as StudyRouteParseResult.Valid
        assertNull(validHome.request.deckId)
        assertEquals(StudySessionMode.FLASHCARD, validHome.request.mode)
        assertEquals(StudyScope.DUE, validHome.request.scope)
        assertEquals(StudyOrigin.HOME, validHome.origin)

        // 2. Bắt đầu học từ Chi tiết Tổ ("study?deckId=...&mode=...&scope=...")
        navController.navigate(
            StudyNavigation.buildRoute(
                deckId = "deck-real-1",
                mode = StudySessionMode.TYPE_IN,
                scope = StudyScope.DUE,
            ),
        )
        val deckParsed = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        )
        assertTrue("Expected Valid for deck route, got $deckParsed", deckParsed is StudyRouteParseResult.Valid)
        val validDeck = deckParsed as StudyRouteParseResult.Valid
        assertEquals("deck-real-1", validDeck.request.deckId)
        assertEquals(StudySessionMode.TYPE_IN, validDeck.request.mode)
        assertEquals(StudyScope.DUE, validDeck.request.scope)
        assertEquals(StudyOrigin.DECK_DETAIL, validDeck.origin)

        // 3. deckId chứa ký tự đặc biệt đi qua Navigation Compose thật
        navController.navigate(
            StudyNavigation.buildRoute(
                deckId = "deck/1?a=b&c=d",
                mode = StudySessionMode.QUIZ,
                scope = StudyScope.ALL,
            ),
        )
        val specialParsed = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        )
        assertTrue("Expected Valid for special deckId, got $specialParsed", specialParsed is StudyRouteParseResult.Valid)
        val validSpecial = specialParsed as StudyRouteParseResult.Valid
        assertEquals("deck/1?a=b&c=d", validSpecial.request.deckId)
        assertEquals(StudySessionMode.QUIZ, validSpecial.request.mode)
        assertEquals(StudyScope.ALL, validSpecial.request.scope)

        // 4. Toàn kho với mode/scope tùy chỉnh
        navController.navigate(StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.QUIZ, scope = StudyScope.ALL))
        val globalCustom = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        )
        assertTrue("Expected Valid for global custom route, got $globalCustom", globalCustom is StudyRouteParseResult.Valid)
        assertNull((globalCustom as StudyRouteParseResult.Valid).request.deckId)
        assertEquals(StudySessionMode.QUIZ, globalCustom.request.mode)
        assertEquals(StudyScope.ALL, globalCustom.request.scope)

        // 5. Tham số sai đi qua Navigation Compose thật vẫn bị từ chối
        navController.navigate("study?deckId=&mode=flashcard&scope=due")
        val emptyDeck = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        )
        assertTrue("Expected InvalidStudyRequest for empty deckId, got $emptyDeck", emptyDeck is StudyRouteParseResult.InvalidStudyRequest)

        navController.navigate("study?mode=unknown")
        val badMode = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        )
        assertTrue("Expected InvalidStudyRequest for unknown mode, got $badMode", badMode is StudyRouteParseResult.InvalidStudyRequest)
    }

    @Test
    fun routeGuards_distinguishStudyFromStudyReady() {
        assertTrue(StudyNavigation.isStudyRoute("study"))
        assertTrue(StudyNavigation.isStudyRoute("study?deckId=d1&mode=flashcard&scope=due"))
        assertTrue(!StudyNavigation.isStudyRoute("study_ready?deckId=d1&mode=flashcard&scope=due"))
        assertTrue(!StudyNavigation.isStudyRoute("home"))

        assertTrue(StudyNavigation.isStudyReadyRoute("study_ready"))
        assertTrue(StudyNavigation.isStudyReadyRoute("study_ready?deckId=d1&mode=quiz&scope=due"))
        assertTrue(!StudyNavigation.isStudyReadyRoute("study?deckId=d1&mode=quiz&scope=due"))

        assertTrue(StudyNavigation.isAnyStudyRoute("study"))
        assertTrue(StudyNavigation.isAnyStudyRoute("study_ready?deckId=d1&mode=quiz&scope=due"))
        assertTrue(!StudyNavigation.isAnyStudyRoute("deck/d1"))
    }

    @Test
    fun readyRoute_roundTripsAllModesScopesAndSpecialIds_andRejectsMissingOrInvalidArgs() {
        for (mode in StudySessionMode.entries) {
            for (scope in StudyScope.entries) {
                val route = StudyNavigation.buildReadyRoute("deck/a?b=1&c=2", mode, scope)
                val parsed = StudyNavigation.parseReadyRoute(route, currentUserId = authUid)
                assertTrue("Expected Valid ready route for $route", parsed is StudyRouteParseResult.Valid)
                val valid = parsed as StudyRouteParseResult.Valid
                assertEquals("deck/a?b=1&c=2", valid.request.deckId)
                assertEquals(mode, valid.request.mode)
                assertEquals(scope, valid.request.scope)
                assertEquals(authUid, valid.request.userId)
                assertEquals(StudyOrigin.DECK_DETAIL, valid.origin)
            }
        }

        val invalidReadyRoutes = listOf(
            "study_ready",
            "study_ready?",
            "study_ready?mode=flashcard&scope=due",
            "study_ready?deckId=&mode=flashcard&scope=due",
            "study_ready?deckId=%20&mode=flashcard&scope=due",
            "study_ready?deckId=d1&mode=unknown&scope=due",
            "study_ready?deckId=d1&mode=quiz&scope=invalid",
            "study_ready?deckId=d1&deckId=d2&mode=quiz&scope=due",
            "study_ready?deckId=bad%ZZ&mode=quiz&scope=due",
            "study?deckId=d1&mode=quiz&scope=due",
        )
        for (bad in invalidReadyRoutes) {
            val parsed = StudyNavigation.parseReadyRoute(bad, currentUserId = authUid)
            assertTrue("Expected InvalidStudyRequest for $bad, got $parsed", parsed is StudyRouteParseResult.InvalidStudyRequest)
        }

        // Bỏ qua query userId trên study_ready
        val spoofed = StudyNavigation.parseReadyRoute(
            "study_ready?userId=attacker&deckId=deck-1&mode=type_in&scope=all",
            currentUserId = authUid,
        )
        assertTrue(spoofed is StudyRouteParseResult.Valid)
        assertEquals(authUid, (spoofed as StudyRouteParseResult.Valid).request.userId)
    }

    @Test
    fun realNavHost_readyToStudyPopsReadyKeepingDeckDetail_andHomeAfterDeckStudyStaysGlobal() {
        val navController = NavHostController(ApplicationProvider.getApplicationContext()).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph = createGraph(startDestination = "home") {
                composable("home") {}
                composable("decks") {}
                composable("deck/{deckId}") {}
                composable(
                    route = StudyNavigation.READY_ROUTE_PATTERN,
                    arguments = StudyNavigation.navArguments,
                ) {}
                composable(
                    route = StudyNavigation.ROUTE_PATTERN,
                    arguments = StudyNavigation.navArguments,
                ) {}
            }
        }

        // 1. Chi tiết Tổ -> Trang chuẩn bị -> Bắt đầu (popUpTo ready inclusive=true) -> Màn học
        navController.navigate("decks")
        navController.navigate("deck/deck-a")
        navController.navigate(
            StudyNavigation.buildReadyRoute("deck-a", StudySessionMode.QUIZ, StudyScope.DUE),
        )
        val readyEntry = navController.currentBackStackEntry!!
        assertTrue(StudyNavigation.isStudyReadyRoute(readyEntry.destination.route))
        val parsedReady = StudyNavigation.parseReadyNavArguments(readyEntry.arguments, currentUserId = authUid)
        assertTrue("Expected Valid for ready route, got $parsedReady", parsedReady is StudyRouteParseResult.Valid)
        assertEquals("deck-a", (parsedReady as StudyRouteParseResult.Valid).request.deckId)

        // Chuyển tiếp chuẩn bị -> làm bài: guard isStudyRoute KHÔNG chặn khi đang ở study_ready
        assertTrue(!StudyNavigation.isStudyRoute(navController.currentDestination?.route))
        navController.navigate(
            StudyNavigation.buildRoute("deck-a", StudySessionMode.QUIZ, StudyScope.DUE),
        ) {
            popUpTo(readyEntry.destination.id) { inclusive = true }
            launchSingleTop = true
        }
        assertTrue(StudyNavigation.isStudyRoute(navController.currentDestination?.route))

        // Back từ màn học về thẳng Chi tiết Tổ, không lặp lại trang chuẩn bị (U02)
        assertTrue(navController.popBackStack())
        assertEquals("deck/{deckId}", navController.currentDestination?.route)

        // 2. Quay về Trang chủ rồi bấm "Bắt đầu học" -> đi thẳng global DUE, không mang deckId cũ (S01)
        navController.popBackStack("home", inclusive = false)
        assertEquals("home", navController.currentDestination?.route)
        navController.navigate(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.FLASHCARD, scope = StudyScope.DUE),
        ) {
            launchSingleTop = true
        }
        val homeDue = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        ) as StudyRouteParseResult.Valid
        assertNull(homeDue.request.deckId)
        assertEquals(StudySessionMode.FLASHCARD, homeDue.request.mode)
        assertEquals(StudyScope.DUE, homeDue.request.scope)
        assertEquals(StudyOrigin.HOME, homeDue.origin)

        // Back từ học toàn kho về Trang chủ
        assertTrue(navController.popBackStack())
        assertEquals("home", navController.currentDestination?.route)

        // 3. Trang chủ bấm "Bắt đầu học" -> đi thẳng phiên trộn SRS toàn kho (`study?mode=mixed&scope=due`)
        navController.navigate(
            StudyNavigation.buildRoute(deckId = null, mode = StudySessionMode.MIXED, scope = StudyScope.DUE),
        ) {
            launchSingleTop = true
        }
        val homeMixed = StudyNavigation.parseNavArguments(
            navController.currentBackStackEntry!!.arguments,
            currentUserId = authUid,
        ) as StudyRouteParseResult.Valid
        assertNull(homeMixed.request.deckId)
        assertEquals(StudySessionMode.MIXED, homeMixed.request.mode)
        assertEquals(StudyScope.DUE, homeMixed.request.scope)
        assertEquals(StudyOrigin.HOME, homeMixed.origin)
    }
}
