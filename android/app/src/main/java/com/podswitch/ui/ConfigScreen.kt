package com.podswitch.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.podswitch.core.*

@Composable
private fun Buds() {
    val ink = MaterialTheme.colorScheme.onSurface
    val paper = MaterialTheme.colorScheme.background
    Canvas(Modifier.size(116.dp, 84.dp)) {
        scale(size.width / 116f, pivot = Offset.Zero) {
            for (side in listOf(-1f, 1f)) {
                scale(side, 1f, Offset(58f, 42f)) {
                    rotate(-13f, Offset(32f, 36f)) {
                        drawRoundRect(ink, Offset(18f, 20f), Size(15f, 57f), CornerRadius(8f))
                        drawOval(ink, Offset(17f, 9f), Size(33f, 34f))
                        drawRoundRect(ink, Offset(42f, 16f), Size(14f, 22f), CornerRadius(6f))
                        drawRoundRect(paper, Offset(23f, 18f), Size(7f, 14f), CornerRadius(4f))
                        drawLine(paper, Offset(18f, 70f), Offset(33f, 70f), 1.6f)
                    }
                }
            }
        }
    }
}

@Composable
fun ConfigScreen(
    config: Config, title: String, status: String, running: Boolean, ready: Boolean, connected: Boolean,
    notifications: Boolean, onConnect: () -> Unit, onEnable: (Boolean) -> Unit,
    worn: Boolean?, guard: Boolean, warm: Boolean, ears: Boolean, guardInfo: String,
    onFeature: (String, Boolean) -> Unit,
    onMode: (Mode) -> Unit, onCategory: (Category, Boolean) -> Unit, onDetails: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()
        .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("PodSwitch", fontSize = 17.sp, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(18.dp))
        if (title.startsWith("AirPods Pro", true)) {
            Image(androidx.compose.ui.res.painterResource(com.podswitch.R.drawable.airpods_pro),
                contentDescription = null, modifier = Modifier.size(156.dp, 104.dp))
        } else Buds()
        Text(title, fontSize = 29.sp, letterSpacing = (-0.7).sp,
            color = colors.onSurface, fontWeight = FontWeight.Bold)
        Text(status, fontSize = 14.sp, color = colors.onSurfaceVariant)
        TextButton(onClick = onConnect, enabled = status != "Connecting…") {
            Text(if (!ready || connected || status == "Open Bluetooth settings") "Bluetooth settings"
                else if (config.enabled) "Connect" else "Enable and connect")
        }
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Toggle("Run in background", config.enabled, onEnable, config.targetDeviceId != null)
                Row(Modifier.padding(bottom = 6.dp).clip(RoundedCornerShape(13.dp))
                    .background(colors.surfaceVariant).padding(3.dp).selectableGroup()) {
                    for (mode in Mode.entries) {
                        val selected = mode == config.mode
                        Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (selected) colors.surface else Color.Transparent)
                            .selectable(selected, role = Role.RadioButton) { onMode(mode) },
                            contentAlignment = Alignment.Center) {
                            Text(if (mode == Mode.STEAL) "Automatic" else if (notifications) "Ask first" else "Manual",
                                fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
        if (config.enabled && !running) Text("Service stopped", color = colors.error)
        if (!notifications && config.mode == Mode.ASK)
            Text("Use Connect audio in Quick Settings.", color = colors.onSurfaceVariant)
        Surface(Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 3.dp)) {
                Toggle("Mute speaker media", guard, { onFeature("guard", it) }, config.enabled)
                if (config.enabled && guard && guardInfo.isNotEmpty())
                    Text(guardInfo, Modifier.padding(bottom = 10.dp), color = colors.onSurfaceVariant, fontSize = 13.sp)
                HorizontalDivider(thickness = 0.5.dp)
                Toggle("Connect on unlock", warm, { onFeature("warm", it) }, config.enabled && config.mode == Mode.STEAL)
                if (title.startsWith("AirPods Pro", true)) {
                    HorizontalDivider(thickness = 0.5.dp)
                    Toggle("Pause on removal", ears, { onFeature("ears", it) }, config.enabled)
                    val hint = when {
                        !ears -> "Experimental. Nearby AirPods can affect detection."
                        worn == true -> "In ear · estimated from nearby AirPods"
                        worn == false -> "Out of ear · estimated from nearby AirPods"
                        else -> "Waiting for a nearby AirPods signal"
                    }
                    Text(hint,
                        Modifier.padding(bottom = 10.dp), color = colors.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        }
        Text("Connect for", Modifier.align(Alignment.Start).padding(start = 15.dp, top = 20.dp, bottom = 6.dp),
            color = colors.onSurfaceVariant, fontSize = 14.sp)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 3.dp)) {
                Category.entries.forEachIndexed { index, category ->
                    if (index != 0) HorizontalDivider(thickness = 0.5.dp)
                    val label = when (category) {
                        Category.MEDIA -> "Music and video"
                        Category.CALL -> "Calls"
                        Category.NOTIFICATION -> "Notifications and alarms"
                    }
                    Toggle(label, category in config.enabledCategories, { onCategory(category, it) })
                }
            }
        }
        TextButton(onClick = onDetails) { Text("Battery settings  ›") }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).toggleable(checked, enabled, Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp)
        Switch(checked, null, enabled = enabled, colors = SwitchDefaults.colors(
            checkedTrackColor = Color(0xFF29BC61), checkedThumbColor = Color.White,
            uncheckedBorderColor = Color.Transparent, uncheckedThumbColor = Color.White,
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant))
    }
}
