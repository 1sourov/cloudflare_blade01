package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import com.example.R
import com.example.core.i18n.bladeStrings
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(
    isInitialized: Boolean = true,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = bladeStrings()
    val latestOnFinished by rememberUpdatedState(onFinished)
    val entryAlpha = remember { Animatable(0.92f) }
    var minimumSettleComplete by remember { mutableStateOf(false) }
    var hasNavigated by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        entryAlpha.animateTo(1f, animationSpec = tween(220, easing = FastOutSlowInEasing))
        delay(300L)
        minimumSettleComplete = true
    }

    LaunchedEffect(isInitialized, minimumSettleComplete) {
        if (isInitialized && minimumSettleComplete && !hasNavigated) {
            hasNavigated = true
            latestOnFinished()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.White),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.splash_photo),
            contentDescription = strings.appName,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .alpha(entryAlpha.value)
                .testTag("splash_photo_image")
        )
    }
}
