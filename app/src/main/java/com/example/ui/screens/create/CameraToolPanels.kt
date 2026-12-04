package com.example.ui.screens.create

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.camera.ArEffectType
import com.example.core.camera.EffectDomain
import com.example.core.camera.EffectShaderCode
import com.example.ui.theme.BladeCrimson
import com.example.ui.theme.BladeCyan
import com.example.ui.theme.TextWhite
import com.example.ui.viewmodel.CameraToolPanel
import com.example.ui.viewmodel.CreateUiState
import com.example.ui.viewmodel.CreateViewModel

@Composable
fun ActiveCameraToolTray(
    uiState: CreateUiState,
    createViewModel: CreateViewModel,
    onPickGreenScreenVideo: () -> Unit,
    onOpenFilterLibrary: () -> Unit,
    onOpenBeautyStudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (uiState.activeToolPanel) {
        CameraToolPanel.NONE -> Unit
        CameraToolPanel.TIMER -> {
            ToolTrayContainer(title = "Countdown Timer", onClose = { createViewModel.closeToolPanel() }, modifier = modifier) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    createViewModel.timerOptions.forEach { sec ->
                        val selected = uiState.timerSeconds == sec
                        Surface(
                            onClick = { createViewModel.setTimerSeconds(sec) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) TextWhite else Color.White.copy(alpha = 0.14f),
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("timer_option_$sec")
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 10.dp)) {
                                Text(
                                    text = if (sec == 0) "Off" else "${sec}s",
                                    color = if (selected) Color.Black else TextWhite,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                        }
                    }
                }
            }
        }
        CameraToolPanel.SPEED -> {
            ToolTrayContainer(title = "Recording Speed", onClose = { createViewModel.closeToolPanel() }, modifier = modifier) {
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.55f)).padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    createViewModel.speedOptions.forEach { spd ->
                        val selected = uiState.speedMultiplier == spd
                        val label = if (spd == 1f) "1x" else "${spd}x"
                        Surface(
                            onClick = { createViewModel.setSpeedMultiplier(spd) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) TextWhite else Color.Transparent,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("speed_option_$label")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = label,
                                    color = if (selected) Color.Black else TextWhite.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                        }
                    }
                }
            }
        }
        CameraToolPanel.FILTERS -> {
            val labelShadow = remember { Shadow(Color.Black.copy(alpha = 0.82f), Offset(0f, 1.5f), 5f) }
            val isNonOriginal = !uiState.selectedFilter.equals("Original", ignoreCase = true)

            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (isNonOriginal) {
                        Slider(
                            value = uiState.filterIntensity,
                            onValueChange = { createViewModel.updateFilterIntensity(it) },
                            colors = SliderDefaults.colors(
                                thumbColor = TextWhite,
                                activeTrackColor = BladeCrimson,
                                inactiveTrackColor = Color.White.copy(alpha = 0.30f)
                            ),
                            modifier = Modifier.weight(1f).height(28.dp).testTag("camera_filter_intensity_slider")
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }

                    IconButton(
                        onClick = onOpenFilterLibrary,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.24f))
                            .testTag("open_filter_library")
                    ) {
                        Icon(
                            Icons.Filled.Tune,
                            contentDescription = "All filters",
                            tint = TextWhite,
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    IconButton(
                        onClick = { createViewModel.closeToolPanel() },
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.24f))
                            .testTag("close_filters_tray")
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Close filters",
                            tint = TextWhite,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    modifier = Modifier.fillMaxWidth().testTag("filters_horizontal_list")
                ) {
                    items(createViewModel.filterPresets, key = { it.id }) { preset ->
                        val selected = uiState.selectedFilter.equals(preset.name, ignoreCase = true)
                        val scale by animateFloatAsState(
                            targetValue = if (selected) 1.08f else 1f,
                            animationSpec = tween(160),
                            label = "filterScale"
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(62.dp)
                                .clickable { createViewModel.updateFilter(preset.name) }
                                .testTag("filter_option_${preset.id}")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .clip(CircleShape)
                                    .border(
                                        width = if (selected) 2.2.dp else 1.2.dp,
                                        color = if (selected) TextWhite else Color.White.copy(alpha = 0.55f),
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                FilterPreviewThumbnail(
                                    preset = preset,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = preset.name,
                                color = if (selected) TextWhite else TextWhite.copy(alpha = 0.88f),
                                fontSize = 10.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                style = MaterialTheme.typography.labelSmall.copy(shadow = labelShadow),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
        CameraToolPanel.EFFECTS -> {
            val labelShadow = remember { Shadow(Color.Black.copy(alpha = 0.82f), Offset(0f, 1.5f), 5f) }
            val activeDomain = uiState.selectedEffectDomain
            val domainEffects = remember(activeDomain, createViewModel.effectsCatalog) {
                createViewModel.effectsCatalog.filter { it.domain == activeDomain }
            }
            val selectedEffect = uiState.selectedEffect
            val showIntensity = selectedEffect != null && selectedEffect.shaderCode != EffectShaderCode.NONE

            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Transparent header row: Motion / Visual / Face AR tabs + close (no effect count text)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EffectDomain.entries.forEach { domain ->
                            val selectedTab = activeDomain == domain
                            Surface(
                                onClick = { createViewModel.setEffectDomain(domain) },
                                shape = RoundedCornerShape(50),
                                color = if (selectedTab) TextWhite else Color.Black.copy(alpha = 0.26f),
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (selectedTab) TextWhite else Color.White.copy(alpha = 0.32f)
                                ),
                                modifier = Modifier.testTag("effect_domain_${domain.name.lowercase()}")
                            ) {
                                Text(
                                    text = domain.label,
                                    color = if (selectedTab) Color.Black else TextWhite,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selectedTab) FontWeight.Bold else FontWeight.Medium
                                    ),
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = { createViewModel.closeToolPanel() },
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.24f))
                            .testTag("close_effects_tray")
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Close effects",
                            tint = TextWhite,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }

                if (showIntensity) {
                    Slider(
                        value = uiState.effectIntensity,
                        onValueChange = { createViewModel.updateEffectIntensity(it) },
                        colors = SliderDefaults.colors(
                            thumbColor = TextWhite,
                            activeTrackColor = BladeCyan,
                            inactiveTrackColor = Color.White.copy(alpha = 0.30f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp)
                            .height(26.dp)
                            .testTag("camera_effect_intensity_slider")
                    )
                }

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    modifier = Modifier.fillMaxWidth().testTag("effects_horizontal_list")
                ) {
                    item(key = "effect_none") {
                        val noneSelected = uiState.selectedEffect == null
                        val noneScale by animateFloatAsState(
                            targetValue = if (noneSelected) 1.06f else 1f,
                            animationSpec = tween(160),
                            label = "noneEffectScale"
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(62.dp)
                                .clickable { createViewModel.selectEffect(null) }
                                .testTag("effect_option_none")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .graphicsLayer {
                                        scaleX = noneScale
                                        scaleY = noneScale
                                    }
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.16f))
                                    .border(
                                        width = if (noneSelected) 2.2.dp else 1.2.dp,
                                        color = if (noneSelected) TextWhite else Color.White.copy(alpha = 0.55f),
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Block,
                                    contentDescription = "No effect",
                                    tint = TextWhite,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = "None",
                                color = if (noneSelected) TextWhite else TextWhite.copy(alpha = 0.88f),
                                fontSize = 10.5.sp,
                                fontWeight = if (noneSelected) FontWeight.Bold else FontWeight.Medium,
                                style = MaterialTheme.typography.labelSmall.copy(shadow = labelShadow),
                                maxLines = 1,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    items(domainEffects, key = { it.id }) { effect ->
                        val selected = uiState.selectedEffect?.id == effect.id
                        val scale by animateFloatAsState(
                            targetValue = if (selected) 1.08f else 1f,
                            animationSpec = tween(160),
                            label = "effectScale"
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(64.dp)
                                .clickable {
                                    createViewModel.selectEffect(if (selected) null else effect)
                                }
                                .testTag("effect_option_${effect.id}")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .graphicsLayer {
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                    .clip(CircleShape)
                                    .border(
                                        width = if (selected) 2.2.dp else 1.2.dp,
                                        color = if (selected) BladeCyan else Color.White.copy(alpha = 0.55f),
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                EffectPreviewThumbnail(
                                    effect = effect,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = effect.name,
                                color = if (selected) BladeCyan else TextWhite.copy(alpha = 0.90f),
                                fontSize = 10.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                style = MaterialTheme.typography.labelSmall.copy(shadow = labelShadow),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
        CameraToolPanel.BEAUTIFY -> {
            ToolTrayContainer(
                title = "Beautify & Bright",
                onClose = { createViewModel.closeToolPanel() },
                trailingAction = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onOpenBeautyStudio, modifier = Modifier.testTag("open_beauty_studio")) {
                            Text("Studio", color = BladeCyan, fontWeight = FontWeight.Bold)
                        }
                        Switch(
                            checked = uiState.beauty.enabled,
                            onCheckedChange = { on -> createViewModel.updateBeauty { it.copy(enabled = on) } },
                            colors = SwitchDefaults.colors(checkedThumbColor = TextWhite, checkedTrackColor = BladeCrimson)
                        )
                    }
                },
                modifier = modifier
            ) {
                Text(
                    "Natural Smoothing: ${(uiState.beauty.skinSmoothing * 100).toInt()}%",
                    color = TextWhite.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = uiState.beauty.skinSmoothing,
                    enabled = uiState.beauty.enabled,
                    onValueChange = { v -> createViewModel.updateBeauty { it.copy(skinSmoothing = v) } },
                    colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCyan)
                )
                Text(
                    "Front Brightness Boost: ${(uiState.beauty.brightnessBoost * 100).toInt()}%",
                    color = TextWhite.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = uiState.beauty.brightnessBoost,
                    onValueChange = { v -> createViewModel.updateBeauty { it.copy(brightnessBoost = v) } },
                    colors = SliderDefaults.colors(thumbColor = TextWhite, activeTrackColor = BladeCrimson)
                )
            }
        }
        CameraToolPanel.AR_FACE -> {
            ToolTrayContainer(title = "AR Face Masks & Stickers", onClose = { createViewModel.closeToolPanel() }, modifier = modifier) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(ArEffectType.entries, key = { it.name }) { ar ->
                        val selected = uiState.arEffect == ar
                        Surface(
                            onClick = { createViewModel.setArEffect(ar) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) BladeCrimson else Color.White.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, if (selected) TextWhite else Color.White.copy(alpha = 0.2f)),
                            modifier = Modifier.testTag("ar_option_${ar.id}")
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Text(ar.badge, fontSize = 20.sp)
                                Spacer(Modifier.height(2.dp))
                                Text(ar.label, color = TextWhite, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        CameraToolPanel.GREEN_SCREEN -> {
            ToolTrayContainer(title = "Green Screen Studio Backdrop", onClose = { createViewModel.closeToolPanel() }, modifier = modifier) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Surface(
                            onClick = { createViewModel.clearGreenScreen() },
                            shape = RoundedCornerShape(12.dp),
                            color = if (!uiState.greenScreenEnabled) TextWhite else Color.White.copy(alpha = 0.14f),
                            modifier = Modifier.size(width = 74.dp, height = 64.dp).testTag("green_screen_none")
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Icon(Icons.Filled.Block, contentDescription = "No backdrop", tint = if (!uiState.greenScreenEnabled) Color.Black else TextWhite, modifier = Modifier.size(20.dp))
                                Text("None", color = if (!uiState.greenScreenEnabled) Color.Black else TextWhite, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    item {
                        Surface(
                            onClick = onPickGreenScreenVideo,
                            shape = RoundedCornerShape(12.dp),
                            color = BladeCrimson.copy(alpha = 0.85f),
                            modifier = Modifier.size(width = 86.dp, height = 64.dp).testTag("green_screen_pick_video")
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Icon(Icons.Filled.VideoLibrary, contentDescription = "Pick video backdrop", tint = TextWhite, modifier = Modifier.size(20.dp))
                                Text("Video Clip", color = TextWhite, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    items(createViewModel.greenScreenPresets, key = { it.id }) { preset ->
                        val selected = uiState.greenScreenPreset?.id == preset.id
                        Box(
                            modifier = Modifier
                                .size(width = 82.dp, height = 64.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Brush.linearGradient(listOf(Color(preset.startArgb), Color(preset.endArgb))))
                                .border(if (selected) 2.5.dp else 1.dp, if (selected) TextWhite else Color.White.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .clickable { createViewModel.setGreenScreenPreset(preset) }
                                .padding(6.dp),
                            contentAlignment = Alignment.BottomStart
                        ) {
                            Text(preset.name, color = TextWhite, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolTrayContainer(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color.Black.copy(alpha = 0.76f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        modifier = modifier.fillMaxWidth().padding(horizontal = 14.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, color = TextWhite, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    trailingAction?.invoke()
                    IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Close panel", tint = TextWhite, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}

