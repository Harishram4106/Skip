package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp

// The look: white cards on a faint wash of blue, and frosted glass only for what floats
// above moving content (the tab bar, the action bar and the controls on the map).

val CardShape = RoundedCornerShape(20.dp)
val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

/** Catches light along the top edge and settles into a faint outline at the bottom. */
val GlassEdge = BorderStroke(1.dp, Brush.verticalGradient(listOf(Color.White, Color(0x1F0B3A75))))
val HeaderText = Color(0xFFD9E8FF)

/** The blue panel shared by the four main tabs. */
fun Modifier.tabHeader() = clip(RoundedCornerShape(28.dp))
  .background(Brush.horizontalGradient(listOf(Color(0xFF10284F), Color(0xFF164EA4))))
  .drawBehind {
    val center = Offset(size.width - 18.dp.toPx(), 18.dp.toPx())
    for (radius in listOf(44.dp, 70.dp, 96.dp)) {
      drawCircle(Color.White.copy(alpha = 0.11f), radius.toPx(), center, style = Stroke(1.dp.toPx()))
    }
  }

/** A translucent control over the blue panel, with a highlight along the edge. */
@Composable
fun HeaderGlass(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  Surface(modifier, color = Color.White.copy(alpha = 0.91f), shape = CardShape, border = GlassEdge, content = content)
}

/** A hint of blue from the top corners, fading out before the content gets going. */
fun Modifier.wash() = drawBehind {
  drawRect(WashBase)
  glow(WashBlue, Offset(0f, 0f))
  glow(WashAqua, Offset(size.width, size.height * 0.12f))
}

private fun DrawScope.glow(color: Color, center: Offset) {
  val radius = size.width * 0.9f
  drawCircle(Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, radius), radius, center)
}

@Composable
fun Card(
  modifier: Modifier = Modifier,
  color: Color = Color.White,
  padding: PaddingValues = PaddingValues(16.dp),
  content: @Composable ColumnScope.() -> Unit
) = Surface(modifier = modifier.fillMaxWidth(), color = color, shape = CardShape, border = BorderStroke(1.dp, Hairline)) {
  Column(modifier = Modifier.padding(padding), content = content)
}

/** Glass for a control that sits on the map. The map moves too much to blur behind it smoothly. */
@Composable
fun FloatingGlass(modifier: Modifier = Modifier, shape: Shape, color: Color = GlassFill, content: @Composable () -> Unit) =
  Surface(
    modifier = modifier.shadow(6.dp, shape, ambientColor = BarShadow, spotColor = BarShadow),
    color = color, shape = shape, border = GlassEdge, content = content
  )

/** A picture of the page, kept up to date as it draws, for the bars above it to blur. */
class Backdrop(val layer: GraphicsLayer) {
  var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberBackdrop(): Backdrop {
  val layer = rememberGraphicsLayer()
  return remember(layer) { Backdrop(layer) }
}

/** Marks the page. It must paint its own background, or sharp content shows through the blur. */
fun Modifier.backdrop(backdrop: Backdrop) = this
  .onGloballyPositioned { backdrop.origin = it.positionInRoot() }
  .drawWithContent {
    backdrop.layer.record { this@drawWithContent.drawContent() }
    drawLayer(backdrop.layer)
  }

/** A bar of frosted glass over [backdrop]. Android 11 and older can't blur, so there it is nearly solid. */
@Composable
fun Modifier.frosted(backdrop: Backdrop, shape: Shape): Modifier {
  // The shadow only shows around the bar: what is drawn below covers the rest.
  val lifted = shadow(10.dp, shape, ambientColor = BarShadow, spotColor = BarShadow)
  val edge = Modifier.border(GlassEdge, shape)
  if (Build.VERSION.SDK_INT < 31) return lifted.clip(shape).background(Color.White.copy(alpha = 0.95f)).then(edge)
  val blurred = rememberGraphicsLayer()
  var position by remember { mutableStateOf(Offset.Zero) }
  return lifted
    .onGloballyPositioned { position = it.positionInRoot() }
    .clip(shape)
    .drawBehind {
      val radius = 20.dp.toPx()
      blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
      val offset = backdrop.origin - position
      blurred.record { translate(offset.x, offset.y) { drawLayer(backdrop.layer) } }
      drawLayer(blurred)
      drawRect(BarFill)
    }
    .then(edge)
}
