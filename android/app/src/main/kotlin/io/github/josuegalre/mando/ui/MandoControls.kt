package io.github.josuegalre.mando.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.josuegalre.mando.R

@Composable
internal fun PrimaryAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val height = ButtonDefaults.MediumContainerHeight
    Button(
        onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = height),
        shapes = ButtonDefaults.shapesFor(height), contentPadding = ButtonDefaults.contentPaddingFor(height)
    ) {
        Text(label, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MandoCursor(
    modifier: Modifier,
    container: Color = MaterialTheme.colorScheme.primary,
    ink: Color = MaterialTheme.colorScheme.onPrimary
) {
    val shape = MaterialShapes.Cookie9Sided.toShape()
    Box(modifier.background(container, shape), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_tile_mando), null, Modifier.fillMaxSize(0.56f), tint = ink)
    }
}

@Composable
internal fun connectedKeyShape(index: Int, count: Int) = with(ButtonGroupDefaults) {
    when (index) {
        0 -> ButtonDefaults.shapes(connectedLeadingButtonShape, connectedLeadingButtonPressShape)
        count - 1 -> ButtonDefaults.shapes(connectedTrailingButtonShape, connectedTrailingButtonPressShape)
        else -> ButtonDefaults.shapes(MaterialTheme.shapes.small, connectedMiddleButtonPressShape)
    }
}
