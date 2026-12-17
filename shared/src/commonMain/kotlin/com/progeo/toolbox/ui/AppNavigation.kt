package com.progeo.toolbox.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.progeo.core.legal.ImpressumScreen
import com.progeo.lang.tr
import com.progeo.toolbox.BuildInfo
import com.progeo.toolbox.APP_NAME
import androidx.savedstate.read
import com.progeo.toolbox.ui.bundles.BundlesScreen
import com.progeo.toolbox.ui.flash.FlashScreen
import com.progeo.toolbox.ui.home.HomeScreen
import com.progeo.toolbox.ui.dragino.DraginoScreen
import com.progeo.toolbox.ui.lcd349.Lcd349ListScreen
import com.progeo.toolbox.ui.lcd349.Lcd349ProfileScreen
import com.progeo.toolbox.ui.m5.M5ProfileScreen
import com.progeo.toolbox.ui.m5.M5ReadScreen
import com.progeo.toolbox.ui.monitor.MonitorScreen
import com.progeo.toolbox.ui.photos.PhotoSubject
import com.progeo.toolbox.ui.photos.PhotosScreen
import com.progeo.toolbox.ui.profiles.ProfileEditorScreen
import com.progeo.toolbox.ui.profiles.ProfilesScreen
import com.progeo.toolbox.ui.profiles.ReadFromControllerScreen
import com.progeo.toolbox.ui.routers.AntennaScreen
import com.progeo.toolbox.ui.routers.WifiQualityScreen
import com.progeo.toolbox.ui.routers.RouterScreen
import com.progeo.toolbox.ui.routers.RoutersScreen
import com.progeo.toolbox.ui.settings.SettingsScreen

private enum class Tab(val route: String, private val en: String, private val de: String, val icon: ImageVector) {
    HOME("home", "Home", "Start", Icons.Default.Home),
    BUNDLES("bundles", "Bundles", "Bundles", Icons.Default.Inventory2),
    PROFILES("profiles", "Profiles", "Profile", Icons.Default.Badge),
    ROUTERS("routers", "Routers", "Router", Icons.Default.Router),
    MONITOR("monitor", "Monitor", "Monitor", Icons.Default.Terminal),
    SETTINGS("settings", "Settings", "Einstellungen", Icons.Default.Settings),
    ;

    val label: String get() = tr(en, de)
}

/** Third-party software of this app on top of progeo-core's. */
private val APP_LICENSES = listOf(
    "usb-serial-for-android" to "MIT License",
    "Tink" to "Apache License 2.0",
)

/** A string argument of the route, null if absent. */
private fun NavBackStackEntry.arg(name: String): String? = arguments?.read { getStringOrNull(name) }

@Composable
fun AppNavigation() {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showBar = Tab.entries.any { it.route == route }

    Scaffold(
        bottomBar = {
            if (showBar) {
                NavigationBar {
                    Tab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = Tab.HOME.route, modifier = Modifier.padding(padding)) {
            composable(Tab.HOME.route) {
                HomeScreen(
                    onFlash = { nav.navigate("flash") },
                    onBundles = { nav.navigate(Tab.BUNDLES.route) },
                    onPhotos = { nav.navigate("photos") },
                    onDragino = { nav.navigate("dragino") },
                )
            }
            composable("dragino") { DraginoScreen(onBack = { nav.popBackStack() }) }
            composable(Tab.BUNDLES.route) { BundlesScreen() }
            composable(Tab.PROFILES.route) {
                ProfilesScreen(
                    onEdit = { id -> nav.navigate("profile/$id") },
                    onScan = { nav.navigate("profile/new") },
                    onRead = { nav.navigate("read") },
                    onFlash = { id -> nav.navigate("flash?profile=$id") },
                    onOpenM5 = { id -> nav.navigate("m5/$id") },
                    onReadM5 = { nav.navigate("m5-read") },
                    onLcd349 = { nav.navigate("lcd349") },
                )
            }
            composable("lcd349") {
                Lcd349ListScreen(
                    onOpen = { id -> nav.navigate("lcd349/$id") },
                    onNew = { nav.navigate("lcd349/new") },
                    onBack = { nav.popBackStack() },
                )
            }
            composable("lcd349/{id}") { e ->
                Lcd349ProfileScreen(
                    id = e.arg("id")?.takeIf { it != "new" },
                    onBack = { nav.popBackStack() },
                    onSaved = { id -> nav.navigate("lcd349/$id") { popUpTo("lcd349") } },
                )
            }
            composable("profile/{id}") { e ->
                ProfileEditorScreen(
                    id = e.arg("id")?.takeIf { it != "new" },
                    onDone = { nav.popBackStack() },
                    onFlash = { id -> nav.navigate("flash?profile=$id") { popUpTo(Tab.PROFILES.route) } },
                    onM5 = { id -> nav.navigate("m5/$id") { popUpTo(Tab.PROFILES.route) } },
                    onPhotos = { id -> nav.navigate("photos?profile=$id") },
                )
            }
            composable("m5/{id}") { e -> M5ProfileScreen(id = e.arg("id").orEmpty(), onBack = { nav.popBackStack() }) }
            composable("m5-read") {
                M5ReadScreen(
                    onBack = { nav.popBackStack() },
                    onSaved = { id -> nav.navigate("m5/$id") { popUpTo(Tab.PROFILES.route) } },
                )
            }
            composable("read") {
                ReadFromControllerScreen(
                    onBack = { nav.popBackStack() },
                    onSaved = { id -> nav.navigate("profile/$id") { popUpTo(Tab.PROFILES.route) } },
                )
            }
            composable(Tab.ROUTERS.route) {
                RoutersScreen(
                    onOpen = { nav.navigate("router") { launchSingleTop = true } },
                    onPhotos = { serial -> nav.navigate("photos?serial=$serial") },
                )
            }
            composable("router") {
                RouterScreen(
                    onBack = { nav.popBackStack() },
                    onAntenna = { nav.navigate("router/antenna") },
                    onWifi = { nav.navigate("router/wifi") },
                    onPhotos = { serial -> nav.navigate("photos?serial=$serial") },
                )
            }
            composable(
                "photos?serial={serial}&profile={profile}",
                arguments = listOf(
                    navArgument("serial") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("profile") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { e ->
                PhotosScreen(PhotoSubject(serial = e.arg("serial"), profileId = e.arg("profile")), onBack = { nav.popBackStack() })
            }
            composable("router/antenna") { AntennaScreen(onBack = { nav.popBackStack() }) }
            composable("router/wifi") { WifiQualityScreen(onBack = { nav.popBackStack() }) }
            composable(Tab.MONITOR.route) { MonitorScreen() }
            composable(Tab.SETTINGS.route) { SettingsScreen(onImpressum = { nav.navigate("impressum") }) }
            composable("impressum") {
                ImpressumScreen(
                    appName = APP_NAME,
                    appVersion = BuildInfo.VERSION_NAME,
                    onBack = { nav.popBackStack() },
                    extraLicenses = APP_LICENSES,
                )
            }
            composable(
                "flash?profile={profile}",
                arguments = listOf(navArgument("profile") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { e ->
                FlashScreen(profileId = e.arg("profile"), onClose = { nav.popBackStack() })
            }
        }
    }
}
