package SigaCT.siga_ct

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/** Tamanho médio de um passo, em metros. */
const val COMPRIMENTO_PASSO_M = 0.7

/** Velocidade da simulação em m/s. Caminhada real ≈ 1,4; 3,0 deixa a demonstração mais ágil. */
const val VELOCIDADE_SIMULACAO_M_S = 3.0

enum class Modo { PARADO, SIMULACAO, PASSOS }

/** Um passo da instrução, com o trecho da rota (em metros desde a origem) que ele cobre. */
data class Passo(val texto: String, val inicioM: Double, val fimM: Double)

/** Ponto sobre a rota. */
data class Posicao(val x: Double, val y: Double, val andar: String)

/** Igual ao descrever(), mas guardando em que metro da rota cada passo começa e termina. */
fun Grafo.gerarPassos(rota: Rota): List<Passo> {
    val c = rota.caminho
    if (c.size < 2) return listOf(Passo("Você já está no destino.", 0.0, 0.0))

    val lista = mutableListOf<Passo>()
    var dist = 0.0          // metros percorridos até o nó atual
    var inicioTrecho = 0.0  // onde começou a caminhada no andar atual
    var acumulado = 0.0     // metros caminhados no andar atual

    for (i in 1 until c.size) {
        val a = c[i - 1]
        val b = c[i]
        val peso = rota.pesos[i - 1]
        if (a.andar != b.andar) {
            if (acumulado > 0.5) {
                lista += Passo(
                    "Caminhe ${Math.round(acumulado)} m (${nomeAndar(a.andar)})",
                    inicioTrecho, dist
                )
            }
            val verbo = if (b.z > a.z) "Suba" else "Desça"
            lista += Passo("$verbo a escada até ${nomeAndar(b.andar)}", dist, dist + peso)
            dist += peso
            inicioTrecho = dist
            acumulado = 0.0
        } else {
            acumulado += peso
            dist += peso
        }
    }
    if (acumulado > 0.5) {
        lista += Passo(
            "Caminhe ${Math.round(acumulado)} m (${nomeAndar(c.last().andar)})",
            inicioTrecho, dist
        )
    }
    lista += Passo("Você chegou: ${c.last().rotulo}", dist, dist)
    return lista
}

/** Posição (x, y, andar) a [metros] de distância da origem, andando ao longo da rota. */
fun Rota.posicaoEm(metros: Double): Posicao {
    var restante = metros.coerceIn(0.0, distanciaM)
    for (i in 1 until caminho.size) {
        val a = caminho[i - 1]
        val b = caminho[i]
        val peso = pesos[i - 1]
        if (restante <= peso || i == caminho.size - 1) {
            val t = if (peso > 0) (restante / peso).coerceIn(0.0, 1.0) else 1.0
            return Posicao(
                x = a.x + (b.x - a.x) * t,
                y = a.y + (b.y - a.y) * t,
                andar = if (t < 0.5) a.andar else b.andar
            )
        }
        restante -= peso
    }
    val u = caminho.last()
    return Posicao(u.x, u.y, u.andar)
}

/**
 * Escuta o sensor de passos do celular enquanto estiver na composição.
 * Chama [aoPasso] uma vez a cada passo detectado.
 */
@Composable
fun ContadorDePassos(aoPasso: () -> Unit) {
    val contexto = LocalContext.current
    val aoPassoAtual by rememberUpdatedState(aoPasso)

    DisposableEffect(Unit) {
        val sm = contexto.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val ouvinte = object : SensorEventListener {
            override fun onSensorChanged(evento: SensorEvent) {
                aoPassoAtual()
            }

            override fun onAccuracyChanged(sensor: Sensor?, precisao: Int) {}
        }
        if (sensor != null) {
            sm.registerListener(ouvinte, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        onDispose { sm.unregisterListener(ouvinte) }
    }
}