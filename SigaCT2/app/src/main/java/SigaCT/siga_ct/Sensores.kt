package SigaCT.siga_ct

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Direção do norte no sistema do mapa (graus; x para a direita da planta, y para baixo).
 * A rosa dos ventos das plantas aponta para a esquerda (-170,5°), mas a planta de situação diz o
 * contrário (as passarelas para o prédio 09 e as rampas para a Av. Roraima só batem com o norte
 * para a direita). O Rastreador testa as duas hipóteses de qualquer jeito.
 */
const val NORTE_NO_MAPA_GRAUS = 9.5

/** Prédio 07 - CT/UFSM, para a declinação magnética (diferença entre o norte da bússola e o verdadeiro). */
const val LATITUDE_CT = -29.7197f
const val LONGITUDE_CT = -53.7166f
const val ALTITUDE_CT = 95f

/** Folga (m) para o barômetro dizer que a pessoa está num andar. Fora disso ela está na escada. */
const val FOLGA_ANDAR_M = 1.5

/**
 * Últimas leituras dos sensores de movimento. Não é estado do Compose de propósito: muda dezenas
 * de vezes por segundo e só é lida a cada passo.
 */
class EstadoSensores {
    /** Para onde o celular aponta, no sistema do mapa (radianos). null = ainda sem leitura ou sem bússola. */
    var rumo: Double? = null
    var temBussola = false
    var temBarometro = false

    private var altitude: Double? = null
    private var altitudeInicial: Double? = null
    private var zInicial = 0.0

    /** A altura de agora passa a ser a do andar de cota [z]. */
    fun zerarAltura(z: Double) {
        zInicial = z
        altitudeInicial = altitude
    }

    /** Descarta as leituras antigas do barômetro (a pessoa pode ter trocado de andar com ele desligado). */
    fun esquecerAltura() {
        altitude = null
        altitudeInicial = null
    }

    fun novaAltitude(h: Double) {
        val a = altitude
        altitude = if (a == null) h else a + 0.1 * (h - a) // tira o ruído do barômetro
        if (altitudeInicial == null) altitudeInicial = altitude
    }

    /** Andar pela pressão do ar. null = sem barômetro ou entre dois andares (na escada). */
    fun andarAtual(grafo: Grafo): String? {
        val h = altitude ?: return null
        val h0 = altitudeInicial ?: return null
        val z = zInicial + (h - h0)
        val perto = grafo.andares.filter { it.pai == null }.minByOrNull { abs(it.z - z) } ?: return null
        return if (abs(perto.z - z) <= FOLGA_ANDAR_M) perto.id else null
    }
}

/**
 * Escuta a bússola (vetor de rotação: giroscópio + acelerômetro + magnetômetro) e o barômetro
 * enquanto estiver na composição, e vai atualizando [estado].
 */
@Composable
fun LeitorSensores(estado: EstadoSensores) {
    val contexto = LocalContext.current

    DisposableEffect(Unit) {
        val sm = contexto.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotacao = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val pressao = sm.getDefaultSensor(Sensor.TYPE_PRESSURE)
        estado.temBussola = rotacao != null
        estado.temBarometro = pressao != null

        val campo = GeomagneticField(LATITUDE_CT, LONGITUDE_CT, ALTITUDE_CT, System.currentTimeMillis())
        val declinacao = Math.toRadians(campo.declination.toDouble())
        val norte = Math.toRadians(NORTE_NO_MAPA_GRAUS)
        val matriz = FloatArray(9)
        // média da direção em seno/cosseno, para não dar problema na volta de 180° para -180°
        var seno = 0.0
        var cosseno = 0.0

        val ouvinte = object : SensorEventListener {
            override fun onSensorChanged(evento: SensorEvent) {
                when (evento.sensor.type) {
                    Sensor.TYPE_ROTATION_VECTOR -> {
                        SensorManager.getRotationMatrixFromVector(matriz, evento.values)
                        // "Para frente" = topo do celular + para trás da tela: funciona com o
                        // celular deitado, inclinado ou em pé na mão.
                        val leste = (matriz[1] - matriz[2]).toDouble()
                        val paraNorte = (matriz[4] - matriz[5]).toDouble()
                        if (hypot(leste, paraNorte) < 0.2) return
                        val azimute = atan2(leste, paraNorte) + declinacao // horário, a partir do norte verdadeiro
                        val rumo = norte + azimute
                        seno = 0.8 * seno + 0.2 * sin(rumo)
                        cosseno = 0.8 * cosseno + 0.2 * cos(rumo)
                        estado.rumo = atan2(seno, cosseno)
                    }
                    Sensor.TYPE_PRESSURE -> {
                        val h = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, evento.values[0])
                        estado.novaAltitude(h.toDouble())
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, precisao: Int) {}
        }
        rotacao?.let { sm.registerListener(ouvinte, it, SensorManager.SENSOR_DELAY_GAME) }
        pressao?.let { sm.registerListener(ouvinte, it, SensorManager.SENSOR_DELAY_NORMAL) }
        onDispose { sm.unregisterListener(ouvinte) }
    }
}

private const val PREFERENCIAS = "siga_ct"
private const val CHAVE_PASSO = "comprimento_passo"
private const val CHAVE_DESVIO = "desvio_bussola"

/** Preferências guardadas no celular: tamanho do passo calibrado e erro da bússola aprendido. */
class PreferenciasDoApp(contexto: Context) : Preferencias {
    private val prefs = contexto.getSharedPreferences(PREFERENCIAS, Context.MODE_PRIVATE)

    override fun lerComprimentoPasso(): Double =
        prefs.getFloat(CHAVE_PASSO, COMPRIMENTO_PASSO_M.toFloat()).toDouble()

    override fun salvarComprimentoPasso(valor: Double) {
        prefs.edit().putFloat(CHAVE_PASSO, valor.toFloat()).apply()
    }

    override fun lerDesvioBussola(): Double? =
        if (prefs.contains(CHAVE_DESVIO)) prefs.getFloat(CHAVE_DESVIO, 0f).toDouble() else null

    override fun salvarDesvioBussola(valor: Double) {
        prefs.edit().putFloat(CHAVE_DESVIO, valor.toFloat()).apply()
    }
}
