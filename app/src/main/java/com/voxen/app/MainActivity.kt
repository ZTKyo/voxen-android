package com.voxen.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voxen.app.service.FloatingAssistantService
import com.voxen.app.ui.hyperos.HyperOsPermissionHelper
import com.voxen.app.ui.screens.HistoryScreen
import com.voxen.app.ui.screens.HomeScreen
import com.voxen.app.ui.screens.OnboardingScreen
import com.voxen.app.ui.screens.SettingsScreen
import com.voxen.app.ui.theme.VoxenIcons
import com.voxen.app.ui.theme.VoxenPalette
import com.voxen.app.ui.theme.VoxenTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { enableEdgeToEdge() }
        val container = (application as VoxenApp).container

        setContent {
            val settings by container.settingsRepository.settings.collectAsStateWithLifecycle()
            VoxenTheme(themeMode = settings.themeMode) {
                VoxenRootApp(container = container)
            }
        }
    }
}

@Composable
private fun VoxenRootApp(container: AppContainer) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = VoxenPalette.current

    val settings by container.settingsRepository.settings.collectAsStateWithLifecycle()
    val records by container.historyRepository.records.collectAsStateWithLifecycle()
    val serviceRunning by FloatingAssistantService.isRunning.collectAsStateWithLifecycle()

    var health by remember { mutableStateOf(HyperOsPermissionHelper.inspect(context)) }
    var currentTab by remember { mutableIntStateOf(0) }
    var forceOnboarding by remember { mutableStateOf(false) }

    val refreshPermissions = remember(context) {
        { health = HyperOsPermissionHelper.inspect(context) }
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshPermissions()
                container.localSenseVoiceEngine.refreshState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    if (!settings.onboardingCompleted || forceOnboarding) {
        OnboardingScreen(
            settings = settings,
            health = health,
            settingsRepository = container.settingsRepository,
            onRefreshPermissions = refreshPermissions,
            onFinish = { forceOnboarding = false },
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .statusBarsPadding(),
    ) {
        AnimatedContent(
            targetState = currentTab,
            transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(130)) },
            modifier = Modifier.fillMaxSize(),
            label = "tabTransition",
        ) { tab ->
            when (tab) {
                0 -> HomeScreen(
                    settings = settings,
                    health = health,
                    serviceRunning = serviceRunning,
                    todayChars = container.historyRepository.todayCharCount(records),
                    recentRecords = records,
                    settingsRepository = container.settingsRepository,
                    localSenseVoiceEngine = container.localSenseVoiceEngine,
                    onRefreshPermissions = refreshPermissions,
                    onNavigateToSettings = { currentTab = 2 },
                    onOpenOnboarding = { forceOnboarding = true },
                )
                1 -> HistoryScreen(
                    records = records,
                    settings = settings,
                    historyRepository = container.historyRepository,
                    llmPostProcessor = container.llmPostProcessor,
                )
                else -> SettingsScreen(
                    settings = settings,
                    settingsRepository = container.settingsRepository,
                    localSenseVoiceEngine = container.localSenseVoiceEngine,
                    onOpenOnboarding = { forceOnboarding = true },
                )
            }
        }

        FloatingCapsuleNavBar(
            selectedTab = currentTab,
            onSelect = { currentTab = it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 14.dp),
        )
    }
}

@Composable
private fun FloatingCapsuleNavBar(
    selectedTab: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = VoxenPalette.current
    Row(
        modifier = modifier
            .shadow(14.dp, CircleShape, ambientColor = Color.Black.copy(alpha = 0.14f), spotColor = Color.Black.copy(alpha = 0.14f))
            .clip(CircleShape)
            .background(palette.surface)
            .border(0.5.dp, palette.hairline, CircleShape)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavPillItem(
            label = "主页",
            selected = selectedTab == 0,
            icon = { color -> VoxenIcons.MicWave(color, Modifier.size(16.dp)) },
            onClick = { onSelect(0) },
        )
        NavPillItem(
            label = "记录",
            selected = selectedTab == 1,
            icon = { color -> VoxenIcons.HistoryClock(color, Modifier.size(16.dp)) },
            onClick = { onSelect(1) },
        )
        NavPillItem(
            label = "配置",
            selected = selectedTab == 2,
            icon = { color -> VoxenIcons.Sliders(color, Modifier.size(16.dp)) },
            onClick = { onSelect(2) },
        )
    }
}

@Composable
private fun NavPillItem(
    label: String,
    selected: Boolean,
    icon: @Composable (Color) -> Unit,
    onClick: () -> Unit,
) {
    val palette = VoxenPalette.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.95f else 1f,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = Spring.StiffnessMedium),
        label = "navPillScale",
    )
    val bg by animateColorAsState(
        targetValue = if (selected) palette.accentFill else Color.Transparent,
        animationSpec = tween(200),
        label = "navPillBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) palette.onAccentFill else palette.inkSecondary,
        animationSpec = tween(200),
        label = "navPillFg",
    )
    Row(
        modifier = Modifier
            .scale(scale)
            .clip(CircleShape)
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon(fg)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
        )
    }
}
