package com.autoregistershift

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.ui.CoordinateSetupScreen
import com.autoregistershift.ui.LogScreen
import com.autoregistershift.ui.MainScreen
import com.autoregistershift.ui.SettingsScreen
import com.autoregistershift.ui.theme.AutoRegisterTheme
import com.autoregistershift.ui.theme.TabularNumberStyle
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requestedDestination = when (intent.getStringExtra(EXTRA_DESTINATION)) {
            "logs", "booked" -> ROUTE_BOOKED
            "settings" -> ROUTE_SETTINGS
            "coordinates" -> ROUTE_COORDINATES
            else -> ROUTE_HOME
        }
        setContent {
            AutoRegisterTheme {
                AutoRegisterApp(initialRoute = requestedDestination)
            }
        }
    }

    companion object {
        const val EXTRA_DESTINATION = "destination"
        private const val ROUTE_HOME = "main"
        private const val ROUTE_BOOKED = "logs"
        private const val ROUTE_SETTINGS = "settings"
        private const val ROUTE_COORDINATES = "coordinates"
    }
}

@Composable
private fun AutoRegisterApp(initialRoute: String) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val bookingLogRepo = remember { BookingSuccessLogRepository(context.applicationContext) }
    val bookedRecords by bookingLogRepo.observeRecords().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { bookingLogRepo.pruneExpired() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: initialRoute
    val showBottomBar = currentRoute in setOf("main", "logs")

    val onBack: () -> Unit = {
        if (!navController.popBackStack()) {
            navController.navigate("main") {
                popUpTo(navController.graph.findStartDestination().id) { inclusive = true }
            }
        }
    }

    val navigateTopTab: (String) -> Unit = { target ->
        if (currentRoute != target) {
            navController.navigate(target) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBottomBar) {
                BottomTabBar(
                    currentRoute = currentRoute,
                    bookedCount = bookedRecords.size,
                    onSelectTab = navigateTopTab
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            NavHost(navController = navController, startDestination = initialRoute) {
                composable("main") {
                    MainScreen(
                        bookedRecords = bookedRecords,
                        onOpenBooked = { navigateTopTab("logs") },
                        onSettings = { navController.navigate("settings") }
                    )
                }
                composable("logs") {
                    LogScreen(records = bookedRecords)
                }
                composable("settings") {
                    SettingsScreen(
                        onBack = onBack,
                        onCoordinates = { navController.navigate("coordinates") }
                    )
                }
                composable("coordinates") {
                    CoordinateSetupScreen(onBack = onBack)
                }
            }
        }
    }
}

@Composable
private fun BottomTabBar(
    currentRoute: String,
    bookedCount: Int,
    onSelectTab: (String) -> Unit
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        androidx.compose.foundation.layout.Column {
            HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 0.dp
            ) {
                val homeSelected = currentRoute == "main"
                NavigationBarItem(
                    selected = homeSelected,
                    onClick = { onSelectTab("main") },
                    icon = {
                        Icon(
                            imageVector = if (homeSelected) Icons.Rounded.Home else Icons.Outlined.Home,
                            contentDescription = "Trang chủ",
                            modifier = Modifier.size(22.dp)
                        )
                    },
                    label = {
                        Text(
                            "Trang chủ",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (homeSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )

                val bookedSelected = currentRoute == "logs"
                NavigationBarItem(
                    selected = bookedSelected,
                    onClick = { onSelectTab("logs") },
                    icon = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (bookedSelected) {
                                    Icons.Rounded.EventAvailable
                                } else {
                                    Icons.Outlined.EventAvailable
                                },
                                contentDescription = "Đã đặt",
                                modifier = Modifier.size(22.dp)
                            )
                            if (bookedCount > 0) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (bookedSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer
                                    }
                                ) {
                                    Text(
                                        text = if (bookedCount > 99) "99+" else bookedCount.toString(),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (bookedSelected) {
                                            MaterialTheme.colorScheme.onPrimary
                                        } else {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        }
                                    )
                                }
                            }
                        }
                    },
                    label = {
                        Text(
                            "Đã đặt",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (bookedSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            }
        }
    }
}
