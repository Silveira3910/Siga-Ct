package SigaCT.siga_ct

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Uma leitura do Wi-Fi: BSSID (endereço do roteador) -> sinal em dBm. */
typealias LeituraWifi = Map<String, Int>

/** Quantas leituras são feitas em cada ponto da coleta. */
const val LEITURAS_POR_PONTO = 4

/**
 * Intervalo entre leituras durante a navegação.
 * Com a "Limitação de busca de Wi-Fi" ligada, o Android só deixa 4 buscas a cada 2 minutos.
 */
const val INTERVALO_LEITURA_MS = 4_000L

val PERMISSOES_WIFI = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION
)

/** O Android só entrega a lista de redes com a localização precisa liberada. */
fun temPermissaoWifi(contexto: Context): Boolean =
    ContextCompat.checkSelfPermission(contexto, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

/** Com a localização do celular desligada a lista de redes vem vazia. */
fun localizacaoLigada(contexto: Context): Boolean {
    val lm = contexto.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    return LocationManagerCompat.isLocationEnabled(lm)
}

/** Resultado de uma busca. [limitado] = o Android recusou o pedido (limitação de busca ligada). */
class Escaneamento(val redes: LeituraWifi, val limitado: Boolean)

/**
 * Pede uma busca de redes e espera o resultado (até [esperaMs]).
 * Só devolve redes vistas depois do pedido, para não misturar com leituras velhas de outro lugar.
 */
@SuppressLint("MissingPermission")
suspend fun escanearWifi(contexto: Context, esperaMs: Long = 10_000): Escaneamento {
    val app = contexto.applicationContext
    val wm = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    val pedidoEm = SystemClock.elapsedRealtime()
    var limitado = false

    withTimeoutOrNull(esperaMs) {
        suspendCancellableCoroutine<Unit> { cont ->
            val receptor = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    runCatching { app.unregisterReceiver(this) }
                    if (cont.isActive) cont.resume(Unit)
                }
            }
            ContextCompat.registerReceiver(
                app,
                receptor,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            cont.invokeOnCancellation { runCatching { app.unregisterReceiver(receptor) } }
            @Suppress("DEPRECATION")
            if (!wm.startScan()) limitado = true
        }
    }

    // O timestamp de cada rede é em microssegundos desde que o celular ligou.
    val desdeUs = (pedidoEm - 1_000) * 1_000
    val redes = try {
        wm.scanResults
            .filter { it.timestamp >= desdeUs }
            .associate { it.BSSID to it.level }
    } catch (e: SecurityException) {
        emptyMap()
    }
    return Escaneamento(redes, limitado)
}

/**
 * Mede um ponto da coleta: faz [vezes] leituras e guarda a média do sinal de cada rede.
 * Rede que apareceu em menos da metade das leituras é descartada (sinal instável).
 */
suspend fun medirPonto(
    contexto: Context,
    vezes: Int = LEITURAS_POR_PONTO,
    aoProgresso: (leitura: Int, redes: Int, limitado: Boolean) -> Unit
): Map<String, Double> {
    val somas = HashMap<String, Double>()
    val contagem = HashMap<String, Int>()
    var validas = 0
    for (i in 1..vezes) {
        val e = escanearWifi(contexto)
        if (e.redes.isNotEmpty()) {
            validas++
            for ((bssid, nivel) in e.redes) {
                somas[bssid] = (somas[bssid] ?: 0.0) + nivel
                contagem[bssid] = (contagem[bssid] ?: 0) + 1
            }
        }
        aoProgresso(i, e.redes.size, e.limitado)
    }
    if (validas == 0) return emptyMap()
    return somas
        .filter { (bssid, _) -> contagem.getValue(bssid) * 2 >= validas }
        .mapValues { (bssid, soma) -> soma / contagem.getValue(bssid) }
}

/**
 * Enquanto estiver na composição, lê o Wi-Fi a cada [intervaloMs] e chama [aoLer].
 * Mesmo esquema do ContadorDePassos.
 */
@Composable
fun LeitorWifi(intervaloMs: Long = INTERVALO_LEITURA_MS, aoLer: (LeituraWifi) -> Unit) {
    val contexto = LocalContext.current
    val aoLerAtual by rememberUpdatedState(aoLer)

    LaunchedEffect(Unit) {
        while (true) {
            val e = escanearWifi(contexto)
            if (e.redes.isNotEmpty()) aoLerAtual(e.redes)
            delay(intervaloMs)
        }
    }
}
