package com.airlink.share.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.airlink.share.model.NearbyDevice
import com.airlink.share.ui.theme.CyanPulse
import com.airlink.share.ui.theme.EmeraldGlow
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun RadarView(
    devices: List<NearbyDevice>,
    hoveredDeviceId: String?,
    onDeviceBoundsUpdated: (String, Rect) -> Unit,
    onDeviceClick: (NearbyDevice) -> Unit,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "radar")
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep"
    )
    val pulseRadius by infiniteTransition.animateFloat(
        initialValue = 0.2f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse"
    )

    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(290.dp),
        contentAlignment = Alignment.Center
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val center = Offset(widthPx / 2f, heightPx / 2f)
        val maxRadius = (minOf(widthPx, heightPx) / 2f) * 0.88f

        Canvas(modifier = Modifier.fillMaxSize()) {
            val ringRadii = listOf(0.32f, 0.62f, 0.92f)
            ringRadii.forEach { factor ->
                drawCircle(
                    color = primary.copy(alpha = 0.18f),
                    radius = maxRadius * factor,
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }

            drawCircle(
                color = primary.copy(alpha = (1f - pulseRadius) * 0.35f),
                radius = maxRadius * pulseRadius,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            drawArc(
                brush = Brush.sweepGradient(
                    0.0f to Color.Transparent,
                    0.75f to Color.Transparent,
                    1.0f to primary.copy(alpha = 0.28f),
                    center = center
                ),
                startAngle = sweepAngle,
                sweepAngle = 70f,
                useCenter = true,
                topLeft = Offset(center.x - maxRadius, center.y - maxRadius),
                size = androidx.compose.ui.geometry.Size(maxRadius * 2, maxRadius * 2)
            )
        }

        Surface(
            shape = CircleShape,
            color = primary.copy(alpha = 0.16f),
            border = BorderStroke(1.5.dp, primary),
            modifier = Modifier.size(56.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.WifiTethering,
                    contentDescription = "Local Radar",
                    tint = primary,
                    modifier = Modifier.size(28.dp)
                )
            }
        }

        if (devices.isEmpty()) {
            Text(
                text = "Scanning via BLE & Local Wi-Fi...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
            )
        } else {
            devices.take(6).forEachIndexed { index, device ->
                val angleDeg = -90.0 + (index * (360.0 / devices.take(6).size))
                val angleRad = Math.toRadians(angleDeg)
                val distFactor = 1.05f - (device.signalStrengthNormalized * 0.45f)
                val r = maxRadius * distFactor.coerceIn(0.45f, 0.88f)
                val dx = (cos(angleRad) * r).roundToInt()
                val dy = (sin(angleRad) * r).roundToInt()

                val isHovered = hoveredDeviceId == device.id
                val scale by animateFloatAsState(if (isHovered) 1.12f else 1f, label = "cardScale")
                val borderColor by animateColorAsState(
                    if (isHovered) EmeraldGlow else if (device.canTransferDirectly) primary else secondary.copy(alpha = 0.6f),
                    label = "cardBorder"
                )

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    tonalElevation = 6.dp,
                    shadowElevation = if (isHovered) 14.dp else 4.dp,
                    border = BorderStroke(if (isHovered) 2.5.dp else 1.dp, borderColor),
                    modifier = Modifier
                        .offset { IntOffset(dx, dy) }
                        .scale(scale)
                        .onGloballyPositioned { coords ->
                            onDeviceBoundsUpdated(device.id, coords.boundsInRoot())
                        }
                        .clickable { onDeviceClick(device) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PhoneAndroid,
                            contentDescription = null,
                            tint = if (device.canTransferDirectly) CyanPulse else secondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Column(modifier = Modifier.width(105.dp)) {
                            Text(
                                text = device.name,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = EmeraldGlow,
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = "${device.brand.displayLabel} · ${device.status.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
