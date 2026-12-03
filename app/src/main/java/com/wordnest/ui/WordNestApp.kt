package com.wordnest.ui

import android.app.Application
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.wordnest.data.study.StudyScope
import com.wordnest.data.study.StudySessionMode
import com.wordnest.di.appContainer
import com.wordnest.ui.decks.DeckDetailScreen
import com.wordnest.ui.decks.DeckDetailViewModel
import com.wordnest.ui.decks.DeckDetailViewModelFactory
import com.wordnest.ui.decks.DeckFormScreen
import com.wordnest.ui.decks.DeckListScreen
import com.wordnest.ui.decks.DeckViewModel
import com.wordnest.ui.decks.DeckViewModelFactory
import com.wordnest.ui.decks.PresetDeckViewModel
import com.wordnest.ui.decks.PresetDeckViewModelFactory
import com.wordnest.ui.decks.SearchScreen
import com.wordnest.ui.decks.SearchViewModel
import com.wordnest.ui.decks.SearchViewModelFactory
import com.wordnest.ui.decks.WordFormScreen
import com.wordnest.ui.decks.WordFormViewModel
import com.wordnest.ui.decks.WordFormViewModelFactory
import com.wordnest.ui.ai.GeminiChatScreen
import com.wordnest.ui.home.HomeScreen
import com.wordnest.ui.navigation.StudyNavigation
import com.wordnest.ui.settings.SettingsScreen
import com.wordnest.ui.study.StatisticsScreenContent
import com.wordnest.ui.study.StudyFlowScreen
import com.wordnest.ui.study.StudyReadyScreen
import com.wordnest.viewmodel.GeminiViewModel
import com.wordnest.viewmodel.GeminiViewModelFactory
import com.wordnest.viewmodel.StudyReadyViewModel
import com.wordnest.viewmodel.StudyReadyViewModelFactory
import com.wordnest.viewmodel.StudyViewModel
import com.wordnest.viewmodel.StudyViewModelFactory

private enum class TopLevelRoute(val route: String, val label: String, val icon: ImageVector) {
    Home("home", "Trang chủ", Icons.Filled.Home),
    Decks("decks", "Các Tổ", Icons.Filled.Folder),
    Statistics("statistics", "Thống kê", Icons.Filled.BarChart),
    Settings("settings", "Cài đặt", Icons.Filled.Settings),
}

private const val AI_ROUTE = "ai_chat"
private const val DECK_NEW_ROUTE = "deck/new"
private const val DECK_DETAIL_ROUTE = "deck/{deckId}"
private const val DECK_EDIT_ROUTE = "deck/{deckId}/edit"
private const val WORD_NEW_ROUTE = "deck/{deckId}/word/new"
private const val WORD_EDIT_ROUTE = "deck/{deckId}/word/{wordId}/edit"
private const val SEARCH_ROUTE = "search"

private fun deckDetailRoute(deckId: String): String = "deck/$deckId"
private fun deckEditRoute(deckId: String): String = "deck/$deckId/edit"
private fun wordNewRoute(deckId: String): String = "deck/$deckId/word/new"
private fun wordEditRoute(deckId: String, wordId: String): String = "deck/$deckId/word/$wordId/edit"

@Composable
fun WordNestApp() {
    val aiEnabled = LocalWordNestConfig.current.aiEnabled
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val app = LocalContext.current.applicationContext as Application
    val deckViewModel: DeckViewModel = viewModel(
        factory = remember(app) { DeckViewModelFactory(
                app.appContainer().deckRepository,
                app.appContainer().appCurrentUserId,
            ) },
    )
    val authViewModel: com.wordnest.viewmodel.AuthViewModel = viewModel()
    val activeSession by authViewModel.activeSession.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(aiEnabled, currentDestination?.route) {
        if (!aiEnabled && currentDestination?.route == AI_ROUTE) navController.popBackStack()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            if (aiEnabled && currentDestination?.route == TopLevelRoute.Home.route) {
                FloatingActionButton(
                    onClick = {
                        navController.navigate(AI_ROUTE) {
                            launchSingleTop = true
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(
                        imageVector = Icons.Filled.ChatBubble,
                        contentDescription = "Mở WordNest AI",
                    )
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                TopLevelRoute.entries.forEach { item ->
                    val isSelected = when (item) {
                        TopLevelRoute.Decks -> currentDestination?.hierarchy?.any {
                            it.route == item.route ||
                                it.route?.startsWith("deck/") == true ||
                                it.route == SEARCH_ROUTE
                        } == true
                        else -> currentDestination?.hierarchy?.any { it.route == item.route } == true
                    }
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = {
                            // Lưu ý: KHÔNG dùng restoreState=true — với Navigation hiện tại,
                            // navigate() về destination start (Trang chủ) bị ngắt lặng lẽ khi
                            // đang ở màn học (F17-US: bấm tab không phản ứng).
                            navController.navigate(item.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                            }
                        },
                        icon = { Icon(item.icon, contentDescription = item.label) },
                        label = { Text(item.label) },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopLevelRoute.Home.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(TopLevelRoute.Home.route) {
                HomeScreen(
                    onStudyClick = {
                        if (!StudyNavigation.isAnyStudyRoute(navController.currentDestination?.route)) {
                            navController.navigate(
                                StudyNavigation.buildRoute(
                                    deckId = null,
                                    mode = StudySessionMode.MIXED,
                                    scope = StudyScope.DUE,
                                ),
                            ) {
                                launchSingleTop = true
                            }
                        }
                    },
                    onSeeAllDecks = {
                        navController.navigate(TopLevelRoute.Decks.route) {
                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                        }
                    },
                    onOpenDeck = { deckId -> navController.navigate(deckDetailRoute(deckId)) },
                    onCreateDeck = { navController.navigate(DECK_NEW_ROUTE) },
                    userName = activeSession?.profile?.displayName,
                )
            }
            composable(TopLevelRoute.Decks.route) {
                DeckListScreen(
                    viewModel = deckViewModel,
                    onCreateDeck = { navController.navigate(DECK_NEW_ROUTE) },
                    onOpenDeck = { deckId -> navController.navigate(deckDetailRoute(deckId)) },
                    onEditDeck = { deckId -> navController.navigate(deckEditRoute(deckId)) },
                    onOpenSearch = { navController.navigate(SEARCH_ROUTE) },
                )
            }
            composable(SEARCH_ROUTE) {
                val searchViewModel: SearchViewModel = viewModel(
                    factory = remember(app) {
                        SearchViewModelFactory(
                            app.appContainer().wordRepository,
                            app.appContainer().appCurrentUserId,
                        )
                    },
                )
                SearchScreen(
                    viewModel = searchViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onOpenDeck = { deckId -> navController.navigate(deckDetailRoute(deckId)) },
                )
            }
            composable(DECK_NEW_ROUTE) {
                val container = app.appContainer()
                val presetViewModel: PresetDeckViewModel = viewModel(
                    factory = remember(container) { PresetDeckViewModelFactory(container) },
                )
                DeckFormScreen(
                    deckId = null,
                    viewModel = deckViewModel,
                    presetViewModel = presetViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onPresetDeckAdded = { createdDeckId ->
                        navController.popBackStack(DECK_NEW_ROUTE, inclusive = true)
                        navController.navigate(deckDetailRoute(createdDeckId)) {
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(
                route = DECK_DETAIL_ROUTE,
                arguments = listOf(navArgument("deckId") { type = NavType.StringType }),
            ) { entry ->
                val deckId = entry.arguments?.getString("deckId") ?: return@composable
                val detailViewModel: DeckDetailViewModel = viewModel(
                    viewModelStoreOwner = entry,
                    factory = remember(app, deckId) {
                        DeckDetailViewModelFactory(
                            deckId = deckId,
                            container = app.appContainer(),
                        )
                    },
                )
                DeckDetailScreen(
                    viewModel = detailViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onEditDeck = { navController.navigate(deckEditRoute(deckId)) },
                    onAddWord = { navController.navigate(wordNewRoute(deckId)) },
                    onEditWord = { wordId -> navController.navigate(wordEditRoute(deckId, wordId)) },
                    onStartStudy = { mode, _ ->
                        val verifiedDeckId = detailViewModel.uiState.value.deck?.deckId
                        if (!StudyNavigation.isAnyStudyRoute(navController.currentDestination?.route) &&
                            !verifiedDeckId.isNullOrBlank()
                        ) {
                            navController.navigate(
                                StudyNavigation.buildReadyRoute(
                                    deckId = verifiedDeckId,
                                    mode = mode,
                                    scope = StudyScope.ALL,
                                ),
                            ) {
                                launchSingleTop = true
                            }
                        }
                    },
                )
            }
            composable(
                route = DECK_EDIT_ROUTE,
                arguments = listOf(navArgument("deckId") { type = NavType.StringType }),
            ) { entry ->
                val deckId = entry.arguments?.getString("deckId")
                DeckFormScreen(
                    deckId = deckId,
                    viewModel = deckViewModel,
                    onNavigateBack = { navController.popBackStack() },
                )
            }
            composable(
                route = WORD_NEW_ROUTE,
                arguments = listOf(navArgument("deckId") { type = NavType.StringType }),
            ) { entry ->
                val deckId = entry.arguments?.getString("deckId") ?: return@composable
                val wordFormViewModel: WordFormViewModel = viewModel(
                    factory = remember(app) {
                        val container = app.appContainer()
                        WordFormViewModelFactory(
                            wordRepository = container.wordRepository,
                            dictionaryRepository = container.dictionaryRepository,
                        )
                    },
                )
                WordFormScreen(
                    deckId = deckId,
                    wordId = null,
                    viewModel = wordFormViewModel,
                    onNavigateBack = { navController.popBackStack() },
                )
            }
            composable(
                route = WORD_EDIT_ROUTE,
                arguments = listOf(
                    navArgument("deckId") { type = NavType.StringType },
                    navArgument("wordId") { type = NavType.StringType },
                ),
            ) { entry ->
                val deckId = entry.arguments?.getString("deckId") ?: return@composable
                val wordId = entry.arguments?.getString("wordId") ?: return@composable
                val wordFormViewModel: WordFormViewModel = viewModel(
                    factory = remember(app) {
                        val container = app.appContainer()
                        WordFormViewModelFactory(
                            wordRepository = container.wordRepository,
                            dictionaryRepository = container.dictionaryRepository,
                        )
                    },
                )
                WordFormScreen(
                    deckId = deckId,
                    wordId = wordId,
                    viewModel = wordFormViewModel,
                    onNavigateBack = { navController.popBackStack() },
                )
            }
            composable(AI_ROUTE) { entry ->
                if (aiEnabled) {
                    val container = app.appContainer()
                    val geminiViewModel: GeminiViewModel = viewModel(
                        viewModelStoreOwner = entry,
                        factory = remember(container) { GeminiViewModelFactory(container) },
                    )
                    GeminiChatScreen(
                        onBack = { navController.popBackStack() },
                        viewModel = geminiViewModel,
                    )
                }
            }
            composable(TopLevelRoute.Statistics.route) { entry ->
                // Thống kê dùng dữ liệu đàn từ hiện tại (F16); tạo ViewModel chỉ đọc riêng
                // cho tab để không đụng phiên học đang dở của route "study".
                val container = app.appContainer()
                val statsViewModel: StudyViewModel = viewModel(
                    viewModelStoreOwner = entry,
                    factory = remember(app, container) {
                        StudyViewModelFactory(application = app, container = container)
                    },
                )
                val words by statsViewModel.words.collectAsStateWithLifecycle()
                StatisticsScreenContent(words = words, onBack = null)
            }
            composable(TopLevelRoute.Settings.route) {
                SettingsScreen()
            }
            composable(
                route = StudyNavigation.READY_ROUTE_PATTERN,
                arguments = StudyNavigation.navArguments,
            ) { entry ->
                val container = app.appContainer()
                val capturedUid = remember(entry, container) {
                    container.activeSession.value?.uid ?: container.appCurrentUserId.value
                }
                val routeResult = remember(entry, capturedUid) {
                    StudyNavigation.parseReadyNavArguments(entry.arguments, currentUserId = capturedUid)
                }
                val readyViewModel: StudyReadyViewModel = viewModel(
                    viewModelStoreOwner = entry,
                    factory = remember(container, routeResult) {
                        StudyReadyViewModelFactory(
                            container = container,
                            routeResult = routeResult,
                        )
                    },
                )
                StudyReadyScreen(
                    viewModel = readyViewModel,
                    onNavigateBack = {
                        if (!navController.popBackStack()) {
                            navController.navigate(TopLevelRoute.Home.route) {
                                popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    },
                    onExitToDeckList = {
                        val poppedToDecks = navController.popBackStack(
                            route = TopLevelRoute.Decks.route,
                            inclusive = false,
                        )
                        if (!poppedToDecks) {
                            val poppedToHome = navController.popBackStack(
                                route = TopLevelRoute.Home.route,
                                inclusive = false,
                            )
                            if (!poppedToHome) {
                                navController.navigate(TopLevelRoute.Decks.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                                    launchSingleTop = true
                                }
                            }
                        }
                    },
                    onLaunchStudy = { request ->
                        if (!StudyNavigation.isStudyRoute(navController.currentDestination?.route)) {
                            navController.navigate(
                                StudyNavigation.buildRoute(
                                    deckId = request.deckId,
                                    mode = request.mode,
                                    scope = request.scope,
                                ),
                            ) {
                                popUpTo(entry.destination.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    },
                )
            }
            composable(
                route = StudyNavigation.ROUTE_PATTERN,
                arguments = StudyNavigation.navArguments,
            ) { entry ->
                val container = app.appContainer()
                val capturedUid = remember(entry, container) {
                    container.activeSession.value?.uid ?: container.appCurrentUserId.value
                }
                val routeResult = remember(entry, capturedUid) {
                    StudyNavigation.parseNavArguments(entry.arguments, currentUserId = capturedUid)
                }
                val studyViewModel: StudyViewModel = viewModel(
                    viewModelStoreOwner = entry,
                    factory = remember(app, container, routeResult) {
                        StudyViewModelFactory(
                            application = app,
                            container = container,
                            routeResult = routeResult,
                        )
                    },
                )
                StudyFlowScreen(
                    viewModel = studyViewModel,
                    onExit = {
                        if (!navController.popBackStack()) {
                            navController.navigate(TopLevelRoute.Home.route) {
                                popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    },
                    onExitToDeckList = {
                        val poppedToDecks = navController.popBackStack(
                            route = TopLevelRoute.Decks.route,
                            inclusive = false,
                        )
                        if (!poppedToDecks) {
                            val poppedToHome = navController.popBackStack(
                                route = TopLevelRoute.Home.route,
                                inclusive = false,
                            )
                            if (!poppedToHome) {
                                navController.navigate(TopLevelRoute.Decks.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                                    launchSingleTop = true
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}
