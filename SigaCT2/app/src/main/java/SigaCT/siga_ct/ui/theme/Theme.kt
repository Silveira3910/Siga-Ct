package SigaCT.siga_ct.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val EsquemaClaro = lightColorScheme(
    primary = Verde700,
    onPrimary = Color.White,
    primaryContainer = Verde100,
    onPrimaryContainer = Verde900,
    secondary = Verde600,
    onSecondary = Color.White,
    secondaryContainer = Verde50,
    onSecondaryContainer = Verde900,
    tertiary = Ambar,
    background = Fundo,
    onBackground = TextoPrincipal,
    surface = Superficie,
    onSurface = TextoPrincipal,
    surfaceVariant = Verde50,
    onSurfaceVariant = TextoSecundario,
    outline = Contorno,
    outlineVariant = Contorno,
    error = VermelhoErro
)

private val Formas = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

/**
 * Tema do app. Mantido sempre claro: as cores do mapa e da planta foram
 * desenhadas para fundo claro.
 */
@Composable
fun SigaCTTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EsquemaClaro,
        typography = Typography,
        shapes = Formas,
        content = content
    )
}
