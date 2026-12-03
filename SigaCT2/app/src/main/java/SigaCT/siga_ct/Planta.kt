package SigaCT.siga_ct

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Calibração: o ponto (x, y) em metros do JSON cai no pixel
 *   px = PLANTA_X0_PX + PLANTA_ESCALA_PX_POR_M * x
 *   py = PLANTA_Y0_PX + PLANTA_ESCALA_PX_POR_M * y
 *   - bolinhas à DIREITA da sala  -> diminua PLANTA_X0_PX   (à esquerda -> aumente)
 *   - bolinhas ABAIXO da sala     -> diminua PLANTA_Y0_PX   (acima -> aumente)
 *   - o erro cresce da esquerda para a direita -> ajuste PLANTA_ESCALA_PX_POR_M
 */
const val PLANTA_ARQUIVO = "planta_segundo_pavimento_ct.png"
const val PLANTA_ANDAR = "P2"
const val PLANTA_LARGURA_PX = 4518f
const val PLANTA_ALTURA_PX = 905f
const val PLANTA_ESCALA_PX_POR_M = 35.3f
const val PLANTA_X0_PX = 90f
const val PLANTA_Y0_PX = 171f

/**
 * Lê a planta com metade da resolução (2259 x 453) para não estourar o limite de textura de 4096 px
 */
fun carregarPlanta(contexto: Context): ImageBitmap? =
    try {
        val opcoes = BitmapFactory.Options().apply { inSampleSize = 2 }
        contexto.assets.open(PLANTA_ARQUIVO).use { entrada ->
            BitmapFactory.decodeStream(entrada, null, opcoes)
        }?.asImageBitmap()
    } catch (e: Exception) {
        null
    }