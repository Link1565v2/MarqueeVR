package app.stormlight.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.stormlight.TestBuild

// StormLight's logo, drawn from the path data in BrandArt.kt (which tools/MakeBrand.java writes).
// The cinema screen and STORM take the text colour; the bolt and LIGHT take the menu colour.

private fun path(data: String) = PathParser().parsePathString(data).toPath()

/** The mark alone: StormAmp's S and bolt on a cinema screen over a row of seats. */
@Composable
internal fun BrandMark(size: Dp, modifier: Modifier = Modifier, ink: Color = Palette.Text, bolt: Color = Palette.Bulb) {
  val body = remember { path(BrandArt.MARK) }
  val flash = remember { path(BrandArt.BOLT) }
  Canvas(modifier.size(size)) {
    scale(this.size.width / 1024f, pivot = Offset.Zero) {
      drawPath(body, ink)
      drawPath(flash, bolt)
    }
  }
}

/** The name alone, [height] tall. */
@Composable
internal fun BrandName(height: Dp, modifier: Modifier = Modifier, ink: Color = Palette.Text, accent: Color = Palette.Bulb) {
  val storm = remember { path(BrandArt.STORM) }
  val light = remember { path(BrandArt.LIGHT) }
  Canvas(modifier.size(height * (BrandArt.NAME_WIDTH / 100f), height)) {
    scale(size.height / 100f, pivot = Offset.Zero) {
      drawPath(storm, ink)
      drawPath(light, accent)
    }
  }
}

/** Mark and name side by side, as the top of the sidebar and the sign-in page show them. */
@Composable
internal fun BrandLogo(height: Dp, modifier: Modifier = Modifier) {
  Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(height * 0.28f)) {
    BrandMark(height)
    BrandName(height * 0.56f)
    if (TestBuild.on) Label("TEST", size = 14, color = Palette.Bulb, weight = FontWeight.Bold)
  }
}
