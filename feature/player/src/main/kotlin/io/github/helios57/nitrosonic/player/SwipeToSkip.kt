package io.github.helios57.nitrosonic.player

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What letting go of the artwork does. */
internal enum class Swipe { NEXT, PREVIOUS, NONE }

/**
 * Where a drag of [offset] over artwork [width] wide leads: a quarter of the way, or a flick that is
 * still going the same way. A flick back is somebody changing their mind.
 */
internal fun swipeOf(offset: Float, velocity: Float, width: Int, flick: Float): Swipe {
  val far = abs(offset) >= width / 4f
  val flicked = abs(velocity) >= flick && velocity * offset > 0f
  val back = abs(velocity) >= flick && velocity * offset < 0f
  return when {
    width <= 0 || back || !(far || flicked) -> Swipe.NONE
    offset < 0f -> Swipe.NEXT
    else -> Swipe.PREVIOUS
  }
}

/**
 * The artwork swiped aside is the next song, and the other way the previous one: what the two
 * buttons under it do, and they are still there for whoever cannot swipe. It follows the finger half
 * as far, and stays where it is towards an end of the queue.
 */
@Composable
internal fun Modifier.swipeToSkip(hasNext: Boolean, onNext: () -> Unit, onPrevious: () -> Unit): Modifier {
  val scope = rememberCoroutineScope()
  var offset by remember { mutableFloatStateOf(0f) }
  var goingBack by remember { mutableStateOf<Job?>(null) }
  var width by remember { mutableIntStateOf(0) }
  val drag = rememberDraggableState { delta ->
    val target = offset + delta
    offset = if (hasNext) target else target.coerceAtLeast(0f)
  }
  return this
    .onSizeChanged { width = it.width }
    .draggable(
      state = drag,
      orientation = Orientation.Horizontal,
      onDragStarted = { goingBack?.cancel() },
      onDragStopped = { velocity ->
        when (swipeOf(offset, velocity, width, FLICK_PX_PER_SECOND)) {
          Swipe.NEXT -> onNext()
          Swipe.PREVIOUS -> onPrevious()
          Swipe.NONE -> Unit
        }
        goingBack = scope.launch { animate(offset, 0f) { value, _ -> offset = value } }
      },
    )
    .graphicsLayer {
      translationX = offset / 2f
      alpha = if (width == 0) 1f else 1f - (abs(offset) / width / 2f).coerceAtMost(0.5f)
    }
}

private const val FLICK_PX_PER_SECOND = 1_500f
