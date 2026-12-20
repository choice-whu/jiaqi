package com.example.dateapp

import com.example.dateapp.planner.PlannerViewModel
import com.example.dateapp.planner.PlannerScreen
import com.example.dateapp.planner.openVenue
import android.Manifest
import com.example.dateapp.planner.copyText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.dateapp.core.model.RouteTargetRequest
import com.example.dateapp.ui.decision.DecisionScreen
import com.example.dateapp.ui.decision.DecisionViewModel
import com.example.dateapp.ui.timeline.TimelineScreen
import com.example.dateapp.ui.timeline.TimelineViewModel
import com.example.dateapp.ui.timeline.openAmapRouteCompat
import com.example.dateapp.ui.theme.DateAppTheme
import com.example.dateapp.ui.wish.WishListScreen
import com.example.dateapp.ui.wish.WishViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val appContainer = AppContainer(applicationContext)
        val decisionViewModel = ViewModelProvider(
            this,
            DecisionViewModel.provideFactory(
                repository = appContainer.wishRepository,
                decisionEngine = appContainer.decisionEngine,
                environmentRepository = appContainer.environmentRepository,
                recommendationFeedbackStore = appContainer.recommendationFeedbackStore,
                recommendationTopicProvider = appContainer.recommendationTopicProvider,
                cityKnowledge = appContainer.cityKnowledge
            )
        )[DecisionViewModel::class.java]
        val wishViewModel = ViewModelProvider(
            this,
            WishViewModel.provideFactory(
                repository = appContainer.wishRepository
            )
        )[WishViewModel::class.java]
        val timelineViewModel = ViewModelProvider(
            this,
            TimelineViewModel.provideFactory(
                routePlanningRepository = appContainer.routePlanningRepository
            )
        )[TimelineViewModel::class.java]

        val planner = ViewModelProvider(this)[PlannerViewModel::class.java]
        setContent {
            DateAppTheme {
                val dark = androidx.compose.foundation.isSystemInDarkTheme()
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                val wishUiState by wishViewModel.uiState.collectAsStateWithLifecycle()
                val decisionUiState by decisionViewModel.uiState.collectAsStateWithLifecycle()
                val timelineUiState by timelineViewModel.uiState.collectAsStateWithLifecycle()
                val navController = rememberNavController()
                val composeContext = LocalContext.current
                val coroutineScope = rememberCoroutineScope()

                fun showCards(nearby: Boolean) {
                    decisionViewModel.nearbyEnabled = nearby
                    decisionViewModel.drawAnotherWish()
                    navController.navigate("decision")
                }
                var askLocation by remember { mutableStateOf(false) }
                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) { showCards(hasLocationPermission(composeContext)) }
                val requestOrOpenDecision: () -> Unit = {
                    if (BuildConfig.AMAP_API_KEY.isBlank()) showCards(false)
                    else askLocation = true
                }
                if (askLocation) {
                    AlertDialog(
                        onDismissRequest = { askLocation = false },
                        title = { Text("使用附近推荐？") },
                        text = {
                            androidx.compose.foundation.layout.Column {
                                Text("高德定位和搜索 SDK 将处理设备、网络与位置信息，用于寻找附近地点和计算路线。你也可以只抽本地心愿。")
                                TextButton(onClick = {
                                    copyText(composeContext, "https://lbs.amap.com/pages/privacy/")
                                }) { Text("复制高德隐私政策链接") }
                            }
                        },
                        dismissButton = { TextButton(onClick = {
                            askLocation = false
                            showCards(false)
                        }) { Text("仅本地") } },
                        confirmButton = { TextButton(onClick = {
                            askLocation = false
                            if (hasLocationPermission(composeContext)) showCards(true)
                            else permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION))
                        }) { Text("同意并继续") } }
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = "planner"
                    ) {
                        composable("planner") {
                            PlannerScreen(planner, wishUiState.wishItems) {
                                navController.navigate("wish") { launchSingleTop = true }
                            }
                        }
                        composable("wish") {
                            WishListScreen(
                                uiState = wishUiState,
                                onAddWishFromRawText = wishViewModel::addWishFromRawText,
                                onDeleteWish = wishViewModel::deleteWish,
                                onToggleWishVisitedState = wishViewModel::toggleWishVisitedState,
                                onOpenDecision = requestOrOpenDecision,
                                onPlanner = { navController.popBackStack() },
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        composable("decision") {
                            DecisionScreen(
                                uiState = decisionUiState,
                                onDrawAnotherWish = decisionViewModel::drawAnotherWish,
                                onDecisionModeSelected = decisionViewModel::setDecisionMode,
                                onInsertDemoWishes = decisionViewModel::insertDemoWishes,
                                onSwipeToWishPool = decisionViewModel::saveDecisionCardToWishPool,
                                onSwipeNotInterested = decisionViewModel::markDecisionNotInterested,
                                onExternalSearch = decisionViewModel::markDecisionExternalSearch,
                                onAddToRoute = { selectedCard ->
                                    if (!decisionViewModel.nearbyEnabled || selectedCard.id.startsWith("ai_fallback_")) {
                                        openVenue(composeContext, selectedCard.routeKeyword ?: selectedCard.title)
                                        return@DecisionScreen
                                    }
                                    decisionViewModel.markDecisionNavigation(selectedCard)
                                    coroutineScope.launch {
                                        Toast.makeText(composeContext, "正在打开高德地图", Toast.LENGTH_SHORT).show()
                                        runCatching {
                                            appContainer.routePlanningRepository.planRoute(
                                                RouteTargetRequest(
                                                    title = selectedCard.title,
                                                    category = selectedCard.category,
                                                    displayLocation = selectedCard.locationLabel,
                                                    searchKeyword = selectedCard.routeKeyword,
                                                    latitude = selectedCard.latitude,
                                                    longitude = selectedCard.longitude,
                                                    sourceLabel = selectedCard.sourceLabel,
                                                    tag = selectedCard.tag
                                                )
                                            )
                                        }.onSuccess { routePlan ->
                                            openAmapRouteCompat(composeContext, routePlan)
                                        }.onFailure {
                                            Toast.makeText(composeContext, "暂时无法生成导航路线", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                },
                                onBackToWish = { decisionViewModel.nearbyEnabled = false; navController.popBackStack() },
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        composable("timeline") {
                            TimelineScreen(
                                uiState = timelineUiState,
                                onBack = {
                                    timelineViewModel.clearRoute()
                                    navController.popBackStack()
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun hasLocationPermission(context: Context): Boolean {
    return ContextCompat.checkSelfPermission(
        context, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
}
