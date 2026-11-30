package io.github.chinmay28.thoughtmesh.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The web client's design tokens (apps/web/src/styles.css `:root` and its
 * `prefers-color-scheme: dark` block), named as they are there, so the
 * phone's screens use the same colours for the same things.
 */
@Immutable
data class Tokens(
    val bg: Color,
    val surface: Color,
    val text: Color,
    val muted: Color,
    val border: Color,
    val primary: Color,
    val primaryInk: Color,
    val danger: Color,
    val warnBg: Color,
    val warnInk: Color,
    val codeBg: Color,
    val dark: Boolean,
) {
    /** `color-mix(in srgb, var(--primary) N%, var(--surface))`. */
    fun primaryTint(fraction: Float) = lerp(surface, primary, fraction)

    /** On a tint, the dark theme reads the accent itself (styles.css `.chip--add`). */
    val onTint: Color get() = if (dark) primary else primaryInk
}

val LightTokens = Tokens(
    bg = Color(0xFFFAF9FC), surface = Color(0xFFFFFFFF), text = Color(0xFF1B1926), muted = Color(0xFF6B6880),
    border = Color(0xFFE6E3EF), primary = Color(0xFF9F8BFA), primaryInk = Color(0xFF251258), danger = Color(0xFFEF4444),
    warnBg = Color(0xFFFEF3C7), warnInk = Color(0xFF92400E), codeBg = Color(0xFFF1EFF8), dark = false,
)

val DarkTokens = LightTokens.copy(
    bg = Color(0xFF17151F), surface = Color(0xFF211E2D), text = Color(0xFFF2F1F7), muted = Color(0xFF9D99B3),
    border = Color(0xFF3B3750), warnBg = Color(0xFF422006), warnInk = Color(0xFFFCD34D), codeBg = Color(0xFF2A2739), dark = true,
)

val LocalTokens = staticCompositionLocalOf { LightTokens }

/** --radius: 12px. */
val Radius = RoundedCornerShape(12.dp)

@Composable
fun ThoughtMeshTheme(content: @Composable () -> Unit) {
    val t = if (isSystemInDarkTheme()) DarkTokens else LightTokens
    val scheme = if (t.dark) {
        darkColorScheme(
            primary = t.primary, onPrimary = t.primaryInk, background = t.bg, onBackground = t.text,
            surface = t.surface, onSurface = t.text, surfaceVariant = t.surface, onSurfaceVariant = t.muted,
            outline = t.border, error = t.danger, secondary = t.primary, onSecondary = t.primaryInk,
            surfaceContainer = t.surface, surfaceContainerHigh = t.surface, surfaceContainerLow = t.bg,
        )
    } else {
        lightColorScheme(
            primary = t.primary, onPrimary = t.primaryInk, background = t.bg, onBackground = t.text,
            surface = t.surface, onSurface = t.text, surfaceVariant = t.surface, onSurfaceVariant = t.muted,
            outline = t.border, error = t.danger, secondary = t.primary, onSecondary = t.primaryInk,
            surfaceContainer = t.surface, surfaceContainerHigh = t.surface, surfaceContainerLow = t.bg,
        )
    }
    CompositionLocalProvider(LocalTokens provides t) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

val Mono = FontFamily.Monospace

// --- the web client's small shared pieces ---

/** `.section-title`: small, uppercase, spaced, muted. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier = modifier.padding(top = 20.dp, bottom = 8.dp),
        color = LocalTokens.current.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.9.sp,
    )
}

/** `.page-title`. */
@Composable
fun PageTitle(text: String, trailing: String? = null) {
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(bottom = 12.dp)) {
        Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = LocalTokens.current.text)
        if (trailing != null) {
            Text("  $trailing", fontSize = 13.sp, color = LocalTokens.current.muted, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

/** `.banner` / `.banner--warn`. */
@Composable
fun Banner(text: String, warn: Boolean = false, modifier: Modifier = Modifier, actions: (@Composable () -> Unit)? = null) {
    val t = LocalTokens.current
    Column(
        modifier.fillMaxWidth().padding(top = 10.dp).clip(Radius)
            .background(if (warn) t.warnBg else t.primaryTint(0.12f)).padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(text, color = if (warn) t.warnInk else t.text, fontSize = 14.sp)
        if (actions != null) {
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
        }
    }
}

/** `.note-card`: a surface with a hairline border, radius and a soft shadow. */
@Composable
fun CardBox(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val t = LocalTokens.current
    Box(
        modifier.fillMaxWidth().shadow(1.dp, Radius).clip(Radius).background(t.surface).border(1.dp, t.border, Radius)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) { content() }
}

/** `.chip`, `.chip--active`. */
@Composable
fun Chip(text: String, active: Boolean = false, count: Int? = null, sub: String? = null, onClick: () -> Unit) {
    val t = LocalTokens.current
    Row(
        Modifier.clip(RoundedCornerShape(999.dp))
            .background(if (active) t.primaryTint(0.14f) else t.surface)
            .border(1.dp, if (active) t.primary else t.border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick).padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text, fontSize = 13.sp, color = t.text)
        if (sub != null) Text(sub, fontSize = 11.sp, color = t.muted)
        if (count != null) Text(count.toString(), fontSize = 11.sp, color = t.muted)
    }
}

/** `.btn--primary`: the accent fill with the deep ink on it. */
@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = LocalTokens.current
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier, shape = Radius,
        colors = ButtonDefaults.buttonColors(containerColor = t.primary, contentColor = t.primaryInk),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

/** `.btn`: surface, hairline border. */
@Composable
fun PlainButton(text: String, enabled: Boolean = true, danger: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val t = LocalTokens.current
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier, shape = Radius,
        border = BorderStroke(1.dp, t.border),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = t.surface, contentColor = if (danger) t.danger else t.text),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(text) }
}
