package app.yomu.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.yomu.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** The Y pops in with a little bounce and a turn, then everything fades into the app (~1 s). */
@Composable
fun Intro(onDone: () -> Unit) {
    val scale = remember { Animatable(0.4f) }
    val turn = remember { Animatable(-25f) }
    val logoAlpha = remember { Animatable(0f) }
    val screenAlpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        coroutineScope {
            launch { logoAlpha.animateTo(1f, tween(250)) }
            launch { scale.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow)) }
            launch { turn.animateTo(0f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessLow)) }
        }
        scale.animateTo(1.15f, tween(180, easing = FastOutSlowInEasing))
        coroutineScope {
            launch { scale.animateTo(2.6f, tween(320, easing = FastOutSlowInEasing)) }
            launch { screenAlpha.animateTo(0f, tween(320)) }
        }
        onDone()
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = screenAlpha.value }
            .background(Color(0xFFFDF9F9)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = "Yomu",
            modifier = Modifier
                .size(220.dp)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    rotationZ = turn.value
                    alpha = logoAlpha.value
                },
        )
    }
}
