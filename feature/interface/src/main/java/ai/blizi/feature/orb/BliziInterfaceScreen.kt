package ai.blizi.feature.orb

import ai.blizi.core.common.BliziInfo
import ai.blizi.core.common.BliziMode
import ai.blizi.core.ui.theme.BliziPalette
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Phase 2 home screen: the photo-orb interface with animated states, a truthful status bubble,
 * a preview control to inspect all six states, and pinned disabled composer/footer placeholders.
 * Text chat (Phase 3) and voice (Phase 4) will replace the preview controls in later phases.
 */
@Composable
fun BliziInterfaceScreen(
    mode: BliziMode,
    timeState: State<Long>,
    audioLevel: () -> Float,
    setup: InterfaceSetup,
    addressName: String,
    hourOfDay: Int,
    onOrbTap: () -> Unit,
    onSelectMode: (BliziMode) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visuals = remember(mode) { modeVisuals(mode) }
    val message = remember(mode, setup, addressName, hourOfDay) {
        bubbleCopy(mode, setup, addressName, hourOfDay)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.00f to Color(0xFF050C14),
                        0.22f to Color(0xFF040A10),
                        0.34f to Color(0xFF03080D),
                        0.46f to Color(0xFF02070A),
                        0.60f to Color(0xFF010508),
                        1.00f to Color(0xFF010508),
                    ),
                ),
            ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            HomeHeader(
                onOpenSettings = onOpenSettings,
                onOpenLogs = onOpenLogs,
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                OrbHero(
                    mode = mode,
                    timeState = timeState,
                    audioLevel = audioLevel,
                    setup = setup,
                    onOrbTap = onOrbTap,
                )

                Text(
                    text = "INTERFACE PREVIEW · PHASE ${BliziInfo.PHASE}",
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 2.sp,
                    color = Color(0xFF6C8794),
                )
                Spacer(Modifier.height(9.dp))

                SpeechBubble(
                    text = message,
                    tag = visuals.bubbleTag,
                    accent = visuals.accent,
                )
                Spacer(Modifier.height(14.dp))

                PreviewPanel(
                    mode = mode,
                    visuals = visuals,
                    onSelectMode = onSelectMode,
                )
                Spacer(Modifier.height(12.dp))
            }

            ComposerBar()
        }
    }
}

@Composable
private fun HomeHeader(
    onOpenSettings: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "BLIZI",
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            letterSpacing = 5.sp,
            color = BliziPalette.Cyan,
        )
        Spacer(Modifier.weight(1f))
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(BliziPalette.Cyan),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "PHASE ${BliziInfo.PHASE}",
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.4.sp,
            color = BliziPalette.OnSurfaceVariant,
        )
        Spacer(Modifier.width(4.dp))
        HeaderIconButton(
            icon = Icons.Filled.Settings,
            contentDescription = "Open settings",
            onClick = onOpenSettings,
        )
        HeaderIconButton(
            icon = Icons.AutoMirrored.Filled.List,
            contentDescription = "Open logs",
            onClick = onOpenLogs,
        )
    }
}

@Composable
private fun HeaderIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = BliziPalette.OnSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SpeechBubble(
    text: String,
    tag: String,
    accent: Color,
) {
    val shape = RoundedCornerShape(2.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .background(Color(0xE6061118))
            .border(1.dp, Color(0xFF1D3745), shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(accent),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 13.dp, end = 14.dp, top = 11.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = tag,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.5.sp,
                    color = accent.copy(alpha = 0.92f),
                    maxLines = 1,
                )
                Text(
                    text = text,
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    color = Color(0xFFDCEBF2),
                )
            }
        }
    }
}

@Composable
private fun PreviewPanel(
    mode: BliziMode,
    visuals: ModeVisuals,
    onSelectMode: (BliziMode) -> Unit,
) {
    val shape = RoundedCornerShape(3.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .background(Color(0x99061118))
            .border(1.dp, Color(0xFF142C38), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "STATE PREVIEW",
                modifier = Modifier.weight(1f),
                fontFamily = FontFamily.Monospace,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.6.sp,
                color = Color(0xFF7FA0AE),
            )
            Text(
                text = "TAP ORB OR PICK ONE",
                fontFamily = FontFamily.Monospace,
                fontSize = 8.5.sp,
                letterSpacing = 1.1.sp,
                color = Color(0xFF4F6B78),
            )
        }

        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BliziMode.entries.chunked(3).forEach { rowModes ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    rowModes.forEach { candidate ->
                        ModeChip(
                            mode = candidate,
                            selected = candidate == mode,
                            visuals = modeVisuals(candidate),
                            onClick = { onSelectMode(candidate) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        Text(
            text = visuals.previewSummary,
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            color = Color(0xFF9DB4BF),
        )
        Text(
            text = visuals.previewFootnote,
            fontSize = 10.sp,
            lineHeight = 13.sp,
            color = Color(0xFF6C8794),
        )
    }
}

@Composable
private fun ModeChip(
    mode: BliziMode,
    selected: Boolean,
    visuals: ModeVisuals,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(2.dp)
    val borderColor = if (selected) visuals.accent.copy(alpha = 0.85f) else Color(0xFF1B3340)
    val background = if (selected) visuals.accent.copy(alpha = 0.15f) else Color(0xFF07131B)
    val textColor = if (selected) visuals.accent else Color(0xFF8AA3B0)
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { contentDescription = "${mode.label} preview" },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = mode.name,
            fontFamily = FontFamily.Monospace,
            fontSize = 9.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            letterSpacing = 1.sp,
            maxLines = 1,
            color = textColor,
        )
    }
}

@Composable
private fun ComposerBar() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF061119))
                    .border(1.dp, Color(0xFF1F3D4D), RoundedCornerShape(2.dp))
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = "Text chat arrives in Phase 3…",
                    fontSize = 14.sp,
                    maxLines = 1,
                    color = Color(0xFF587481),
                )
            }
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF061119))
                    .border(1.dp, Color(0xFF2A5A70), RoundedCornerShape(2.dp))
                    .semantics { contentDescription = "Send message, available in Phase 3" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = BliziPalette.Cyan.copy(alpha = 0.65f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = "PHASE ${BliziInfo.PHASE} · TEXT CHAT IN PHASE 3 · VOICE IN PHASE 4",
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            fontFamily = FontFamily.Monospace,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 1.sp,
            maxLines = 1,
            color = Color(0xFF4F6B78),
        )
        Spacer(Modifier.height(7.dp))
    }
}
