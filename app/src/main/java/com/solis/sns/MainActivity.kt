package com.solis.sns

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.solis.sns.data.local.prefs.ThemeMode
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.navigation.SolisNavHost
import com.solis.sns.ui.onboarding.OnboardingScreen
import com.solis.sns.ui.splash.SplashOverlay
import com.solis.sns.ui.theme.SolisTheme

class MainActivity : ComponentActivity() {

    private val viewModel: SolisViewModel by viewModels {
        SolisViewModel.factory((application as SolisApplication).container)
    }

    override fun onResume() {
        super.onResume()
        // Re-check for an app update when returning to the foreground
        // (including Android 12+ launches after Back moved the task to the
        // background); AppUpdateAutoCheckGate throttles this.
        viewModel.maybeAutoCheckForAppUpdateOnForeground()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // System splash is minimised to its background; SplashOverlay draws the logo.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            // Cold start or warm start after the Activity was destroyed:
            // check with the shorter launch cooldown without waiting for
            // Compose's first frame.
            viewModel.maybeAutoCheckForAppUpdateOnLaunch()
        }
        setContent {
            val settings by viewModel.settings.collectAsState()
            val owner by viewModel.ownerAccount.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val isDarkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            // Keep system status/navigation bar icon contrast in sync with Solis's themeMode.
            DisposableEffect(isDarkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDarkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDarkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
                onDispose {}
            }

            LaunchedEffect(settings.onboardingCompleted) {
                if (settings.onboardingCompleted) {
                    viewModel.checkForegroundCatchUp()
                }
            }

            SolisTheme(themeMode = settings.themeMode, uiRefreshMode = settings.uiRefreshMode, adultImageBlurEnabled = settings.adultImageBlurEnabled) {
                if (!settings.onboardingCompleted || owner == null) {
                    OnboardingScreen(viewModel = viewModel)
                } else {
                    SolisNavHost(viewModel = viewModel)
                }
            }
            SplashOverlay()
        }
    }
}
