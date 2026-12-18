package app.revanced.eduplayer.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument

private data class TopLevel(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

private val topLevelRoutes = listOf(
    TopLevel("home", "Home", Icons.Filled.Home),
    TopLevel("search", "Search", Icons.Filled.Search),
    TopLevel("library", "Library", Icons.Filled.List),
    TopLevel("downloads", "Downloads", Icons.Filled.Download),
    TopLevel("settings", "AI Settings", Icons.Filled.Settings),
)

/**
 * App navigation: five top-level destinations plus the full-screen player.
 * Home / Search / Library / Downloads / AI Settings per the product spec.
 */
@Composable
fun AppNavHost() {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val onTopLevel = topLevelRoutes.any { it.route == currentRoute }

    Scaffold(
        bottomBar = {
            if (onTopLevel) {
                NavigationBar {
                    topLevelRoutes.forEach { dest ->
                        NavigationBarItem(
                            selected = currentRoute == dest.route,
                            onClick = {
                                navController.navigate(dest.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(padding),
        ) {
            composable("home") {
                HomeScreen(
                    onSearch = { query ->
                        navController.navigate("search?query=${android.net.Uri.encode(query)}")
                    },
                    onOpenVideo = { id -> navController.navigate("player/$id") },
                )
            }
            composable(
                route = "search?query={query}",
                arguments = listOf(navArgument("query") {
                    type = NavType.StringType
                    defaultValue = ""
                }),
            ) { entry ->
                SearchScreen(
                    initialQuery = entry.arguments?.getString("query") ?: "",
                    onOpenVideo = { id -> navController.navigate("player/$id") },
                )
            }
            composable("library") {
                LibraryScreen(
                    onOpenVideo = { id -> navController.navigate("player/$id") },
                    onSearch = { navController.navigate("search?query=${android.net.Uri.encode(it)}") },
                )
            }
            composable("downloads") {
                DownloadsScreen()
            }
            composable("settings") {
                AiSettingsScreen()
            }
            composable(
                route = "player/{videoId}",
                arguments = listOf(navArgument("videoId") { type = NavType.StringType }),
            ) { entry ->
                val videoId = entry.arguments?.getString("videoId") ?: return@composable
                PlayerScreen(
                    videoId = videoId,
                    onBack = { navController.popBackStack() },
                    onOpenVideo = { id ->
                        navController.navigate("player/$id") {
                            popUpTo("player/{videoId}") { inclusive = true }
                        }
                    },
                )
            }
        }
    }
}
