package SigaCT.siga_ct

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Planta de fundo de um andar (PNG em app/src/main/assets/).
 *
 * Calibração: o ponto (x, y) em metros do JSON cai no pixel
 *   px = x0Px + escalaPxPorM * x
 *   py = y0Px + escalaPxPorM * y
 * da imagem ORIGINAL (larguraPx x alturaPx).
 *
 * Se as bolinhas das salas aparecerem deslocadas em relação à planta:
 *   - bolinhas à DIREITA da sala  -> diminua x0Px   (à esquerda -> aumente)
 *   - bolinhas ABAIXO da sala     -> diminua y0Px   (acima -> aumente)
 *   - o erro cresce da esquerda para a direita -> ajuste escalaPxPorM
 */
data class Planta(
    val arquivo: String,
    val andar: String,
    val larguraPx: Float,
    val alturaPx: Float,
    val escalaPxPorM: Float,
    val x0Px: Float,
    val y0Px: Float,
    /** 2 = lê com metade da resolução (imagens com mais de 4096 px de largura). */
    val reducao: Int = 2
)

/**
 * 2º pavimento: valores medidos nos centros das salas 236, 235 e 203 e nas cotas do desenho
 * (1310 cm = 460 px).
 * Térreo, 3º e 4º: exportados do PDF das plantas já na escala do JSON, então a calibração sai
 * direto da conta. O 4º tem o dobro da escala porque o bloco é pequeno e ficava borrado no zoom.
 */
val PLANTAS = listOf(
    Planta("planta_terreo_ct.png", "T", 4518f, 905f, 35.3f, 90f, 170f),
    Planta("planta_segundo_pavimento_ct.png", "P2", 4518f, 905f, 35.3f, 90f, 171f),
    Planta("planta_terceiro_pavimento_ct.png", "P3", 4518f, 810f, 35.3f, 90f, 79f),
    Planta("planta_quarto_pavimento_ct.png", "P4", 1830f, 960f, 70.6f, -4941f, -185f, reducao = 1)
)

/** Planta do andar. Os mezaninos não têm planta própria e usam a do andar "pai". */
fun plantaDoAndar(grafo: Grafo, andarId: String): Planta? {
    val pai = grafo.andares.firstOrNull { it.id == andarId }?.pai
    return PLANTAS.firstOrNull { it.andar == andarId }
        ?: PLANTAS.firstOrNull { it.andar == pai }
}

/**
 * Lê a planta. Com reducao = 2 fica com metade da resolução, para não estourar o limite de
 * textura de 4096 px de alguns aparelhos e emuladores. Retorna null se o arquivo não existir.
 */
fun carregarPlanta(contexto: Context, planta: Planta): ImageBitmap? =
    try {
        val opcoes = BitmapFactory.Options().apply { inSampleSize = planta.reducao }
        contexto.assets.open(planta.arquivo).use { entrada ->
            BitmapFactory.decodeStream(entrada, null, opcoes)
        }?.asImageBitmap()
    } catch (e: Exception) {
        null
    }
