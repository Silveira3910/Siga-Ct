package SigaCT.siga_ct

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.hypot
import kotlin.math.sqrt

/** Sinal que conta para uma rede que não apareceu na leitura (dBm). */
const val SINAL_AUSENTE = -100.0

/** Redes mais fracas que isso são ignoradas na hora de localizar (oscilam demais). */
const val SINAL_MINIMO = -90

/** Impressão digital de um ponto: média do sinal de cada rede vista ali. */
data class Impressao(val noId: String, val amostras: Int, val redes: Map<String, Double>)

/**
 * Base de impressões digitais de Wi-Fi (fingerprinting), uma por ponto do corredor.
 *
 * Fica salva no celular em filesDir/impressoes_wifi.json, então o que for medido na coleta já
 * vale para a navegação sem precisar compilar de novo. Se o arquivo não existir, tenta
 * app/src/main/assets/impressoes_wifi.json (para distribuir uma coleta junto com o app).
 *
 * Formato: {"versao":1,"aparelho":"...","pontos":[{"no":"P2-C05","amostras":4,"redes":{"aa:bb:...":-61.5}}]}
 */
class BaseWifi(private val arquivo: File?) {

    val pontos = LinkedHashMap<String, Impressao>()
    var aparelho: String = Build.MODEL ?: "?"

    val temDados: Boolean get() = pontos.isNotEmpty()

    /** Guarda (ou substitui) a medição de um ponto e salva no celular. */
    fun salvar(impressao: Impressao) {
        pontos[impressao.noId] = impressao
        gravar()
    }

    /** Junta uma coleta exportada de outro celular. Retorna quantos pontos foram lidos. */
    fun importar(texto: String): Int {
        val lidos = ler(JSONObject(texto))
        gravar()
        return lidos
    }

    fun paraJson(): String {
        val arr = JSONArray()
        for (p in pontos.values) {
            val redes = JSONObject()
            for ((bssid, nivel) in p.redes) redes.put(bssid, Math.round(nivel * 10) / 10.0)
            arr.put(
                JSONObject()
                    .put("no", p.noId)
                    .put("amostras", p.amostras)
                    .put("redes", redes)
            )
        }
        return JSONObject()
            .put("versao", 1)
            .put("aparelho", aparelho)
            .put("pontos", arr)
            .toString(1)
    }

    private fun gravar() {
        arquivo?.writeText(paraJson())
    }

    private fun ler(raiz: JSONObject): Int {
        val arr = raiz.getJSONArray("pontos")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val redesJson = o.getJSONObject("redes")
            val redes = HashMap<String, Double>()
            for (bssid in redesJson.keys()) redes[bssid] = redesJson.getDouble(bssid)
            val impressao = Impressao(o.getString("no"), o.optInt("amostras", 1), redes)
            pontos[impressao.noId] = impressao
        }
        return arr.length()
    }

    /**
     * Onde a pessoa provavelmente está. Compara a leitura com cada ponto medido (distância
     * euclidiana entre os sinais, rede ausente = -100 dBm), pega os [k] mais parecidos, faz a média
     * da posição deles (pesando pelos mais parecidos) e devolve o ponto medido mais perto dessa média.
     * Retorna null se a leitura tiver redes de menos para comparar.
     */
    fun localizar(grafo: Grafo, leitura: LeituraWifi, k: Int = 3): No? {
        val fortes = leitura.filterValues { it >= SINAL_MINIMO }
        if (fortes.size < 3 || pontos.isEmpty()) return null

        val parecidos = pontos.values.mapNotNull { p ->
            val no = grafo.nos[p.noId] ?: return@mapNotNull null
            val todas = fortes.keys + p.redes.keys
            var soma = 0.0
            var comuns = 0
            for (bssid in todas) {
                val agora = fortes[bssid]?.toDouble()
                val antes = p.redes[bssid]
                if (agora != null && antes != null) comuns++
                val d = (agora ?: SINAL_AUSENTE) - (antes ?: SINAL_AUSENTE)
                soma += d * d
            }
            if (comuns < 3) null else no to sqrt(soma / todas.size)
        }.sortedBy { it.second }.take(k)
        if (parecidos.isEmpty()) return null

        // O andar é o do ponto mais parecido; os outros só contam se forem do mesmo andar.
        val andar = parecidos.first().first.andar
        var px = 0.0
        var py = 0.0
        var pesos = 0.0
        for ((no, d) in parecidos) {
            if (no.andar != andar) continue
            val peso = 1.0 / (d + 1.0)
            px += no.x * peso
            py += no.y * peso
            pesos += peso
        }
        px /= pesos
        py /= pesos

        return pontos.keys
            .mapNotNull { grafo.nos[it] }
            .filter { it.andar == andar }
            .minByOrNull { hypot(it.x - px, it.y - py) }
    }

    companion object {
        const val ARQUIVO = "impressoes_wifi.json"

        fun carregar(contexto: Context): BaseWifi {
            val base = BaseWifi(File(contexto.filesDir, ARQUIVO))
            try {
                val texto = if (base.arquivo?.exists() == true) {
                    base.arquivo.readText()
                } else {
                    contexto.assets.open(ARQUIVO).bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
                base.ler(JSONObject(texto))
            } catch (e: Exception) {
                // ainda não tem coleta
            }
            return base
        }
    }
}
