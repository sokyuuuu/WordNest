package com.wordnest.ui

import android.app.Application
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.wordnest.data.study.InMemoryStudyWordSource
import com.wordnest.data.study.StudyWordSource
import com.wordnest.ui.auth.LoginScreen
import com.wordnest.ui.decks.DeckScreen
import com.wordnest.ui.home.HomeScreen
import com.wordnest.ui.settings.SettingsScreen
import com.wordnest.ui.study.StatisticsScreenContent
import com.wordnest.ui.study.StudyFlowScreen
import com.wordnest.ui.decks.AddCardScreen
import com.wordnest.viewmodel.DeckViewModel
import com.wordnest.viewmodel.StudyViewModel

private enum class TopLevelRoute(val route: String, val label: String, val icon: ImageVector) {
    Home("home", "Trang chủ", Icons.Filled.Home),
    Decks("decks", "Các Tủ", Icons.Filled.Folder),
    Statistics("statistics", "Thống kê", Icons.Filled.BarChart),
    Settings("settings", "Cài đặt", Icons.Filled.Settings),
}

private const val STUDY_ROUTE = "study"
private const val LOGIN_ROUTE = "login"
private const val ADD_CARD_ROUTE = "add_card"

@Composable
fun WordNestApp() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    // Shared DeckViewModel across tabs
    val deckViewModel: DeckViewModel = viewModel()

    // Application instance for ViewModel factories
    val applicationLocal: Application = LocalContext.current.applicationContext as Application

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                TopLevelRoute.entries.forEach { item ->
                    NavigationBarItem(
                        selected = currentDestination?.hierarchy?.any { it.route == item.route } == true,
                        onClick = {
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
                val decks by deckViewModel.decks.collectAsStateWithLifecycle()
                HomeScreen(
                    decks = decks,
                    onStudyClick = {
                        val firstDeckId = decks.firstOrNull()?.id ?: "local-1"
                        navController.navigate("$STUDY_ROUTE/$firstDeckId")
                    },
                    onDeckClick = { deckId -> navController.navigate("$STUDY_ROUTE/$deckId") },
                    onViewAllDecks = {
                        navController.navigate(TopLevelRoute.Decks.route) { launchSingleTop = true }
                    },
                )
            }
            composable(TopLevelRoute.Decks.route) {
                DeckScreen(
                    viewModel = deckViewModel,
                    onDeckClick = { deckId ->
                        navController.navigate("$STUDY_ROUTE/$deckId")
                    },
                    onAddCardClick = { deckId ->
                        navController.navigate("$ADD_CARD_ROUTE/$deckId")
                    },
                )
            }
            composable(TopLevelRoute.Statistics.route) {
                val studySource: StudyWordSource = deckViewModel.getStudyWordSource("local-1")
                val statsViewModel: StudyViewModel = viewModel { StudyViewModel(application = applicationLocal, source = studySource) }
                val words by statsViewModel.words.collectAsStateWithLifecycle()
                StatisticsScreenContent(words = words, onBack = null)
            }
            composable(TopLevelRoute.Settings.route) {
                SettingsScreen(onLoginClick = { navController.navigate(LOGIN_ROUTE) })
            }
            composable(LOGIN_ROUTE) {
                LoginScreen(onExit = { navController.popBackStack() })
            }
            composable(
                route = "$STUDY_ROUTE/{deckId}",
                arguments = listOf(navArgument("deckId") { type = NavType.StringType })
            ) { backStackEntry ->
                val deckId = backStackEntry.arguments?.getString("deckId") ?: "local-1"
                // Tạo StudyWordSource phù hợp (Firestore nếu login, ngược lại InMemory)
                val studySource: StudyWordSource = deckViewModel.getStudyWordSource(deckId)
                // Tạo StudyViewModel - dùng viewModel factory sẽ tạo Application tự động qua ViewModelProvider
                val studyViewModel: StudyViewModel = viewModel { StudyViewModel(application = applicationLocal, source = studySource) }
                StudyFlowScreen(
                    viewModel = studyViewModel,
                    onExit = { navController.popBackStack() },
                    onAddCard = { navController.navigate("$ADD_CARD_ROUTE/$deckId") },
                )
            }
            composable(
                route = "$ADD_CARD_ROUTE/{deckId}",
                arguments = listOf(navArgument("deckId") { type = NavType.StringType })
            ) { backStackEntry ->
                val deckId = backStackEntry.arguments?.getString("deckId") ?: return@composable
                AddCardScreen(
                    viewModel = deckViewModel,
                    deckId = deckId,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}