package SigaCT.siga_ct

import java.text.Normalizer
import java.util.PriorityQueue
import kotlin.math.hypot
import kotlin.math.sqrt

data class Andar(val id: String, val nome: String, val z: Double, val pai: String?)

data class No(
    val id: String,
    val andar: String,
    val tipo: String, // room, exit, etc.
    val x: Double,
    val y: Double,
    val z: Double,
    val nota: String?,
    val nome: String = nota?.takeIf { it.isNotBlank() } ?: id,
    val numero: String? = null,
    val rotulo: String = if (!numero.isNullOrBlank()) "$numero - $nome" else nome
)

data class Aresta(
    val de: String,
    val para: String,
    val peso: Double, // metros
    val tipo: String,
    val escada: Boolean
)

data class DiagnosticoGrafo(
    val orfaos: List<No>
)

/** pesos[i] é a distância entre caminho[i] e caminho[i + 1]. */
data class Rota(val caminho: List<No>, val pesos: List<Double>) {
    val distanciaM: Double get() = pesos.sum()
    fun noMaisProximo(progressoM: Double): No {
        if (caminho.isEmpty()) error("Rota vazia")
        if (caminho.size == 1) return caminho.first()
        val pos = posicaoEm(progressoM)
        return caminho.minByOrNull { no ->
            val dx = no.x - pos.x
            val dy = no.y - pos.y
            dx * dx + dy * dy
        } ?: caminho.first()
    }
}
private fun normalizar(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase()
        .trim()

class Grafo(
    val predio: String,
    val andares: List<Andar>,
    val nos: Map<String, No>,
    val arestas: List<Aresta>
) {
    private class Vizinho(val id: String, val peso: Double, val escada: Boolean)

    private val vizinhos: Map<String, List<Vizinho>> = run {
        val m = HashMap<String, MutableList<Vizinho>>()
        for (a in arestas) {
            m.getOrPut(a.de) { mutableListOf() }.add(Vizinho(a.para, a.peso, a.escada))
            m.getOrPut(a.para) { mutableListOf() }.add(Vizinho(a.de, a.peso, a.escada))
        }
        m
    }

    private val locais: List<Pair<No, String>> =
        nos.values
            .filter { it.tipo == "room" || it.tipo == "exit" }
            .map { it to normalizar(it.rotulo) }

    fun nomeAndar(id: String): String = andares.firstOrNull { it.id == id }?.nome ?: id

    fun buscarLocais(consulta: String, limite: Int = 8): List<No> {
        val q = normalizar(consulta)
        if (q.isEmpty()) return emptyList()
        return locais
            .mapNotNull { (no, texto) ->
                val numero = no.numero?.let { normalizar(it) }
                val pontos = when {
                    numero == q -> 0
                    texto.startsWith(q) -> 1
                    texto.contains(q) -> 2
                    else -> return@mapNotNull null
                }
                pontos to no
            }
            .sortedWith(compareBy({ it.first }, { it.second.rotulo }))
            .take(limite)
            .map { it.second }
    }

    /**
     * Para quem diz que está "perto da sala X": começa pela porta X no corredor (se existir),
     * porque a pessoa está do lado de fora, não no meio da sala.
     */
    fun pontoPerto(no: No): No {
        if (no.tipo != "room" || no.numero.isNullOrBlank()) return no
        return nos["${no.andar}-P${no.numero}"] ?: no
    }

    /** Nome legível de um ponto do corredor: "Corredor, perto da porta 215". */
    fun descreverLocal(no: No): String {
        if (no.tipo != "corridor" || no.nome != "CORREDOR") return no.rotulo
        val porta = nos.values
            .filter { it.tipo == "door" && it.andar == no.andar && !it.numero.isNullOrBlank() }
            .minByOrNull { hypot(it.x - no.x, it.y - no.y) }
            ?: return "Corredor"
        return "Corredor, perto da porta ${porta.numero}"
    }

    /**
     * Pontos onde medir o Wi-Fi: o eixo dos corredores (no mínimo [espacoM] metros entre um e
     * outro), as escadas principais e as entradas.
     */
    fun pontosDeColeta(espacoM: Double = 2.5): List<No> {
        val eixo = Regex("-C\\d+$")
        val escada = Regex("-E\\d$")
        val lista = mutableListOf<No>()
        for (andar in andares) {
            var ultimo: No? = null
            for (n in nos.values.filter { it.andar == andar.id && eixo.containsMatchIn(it.id) }.sortedBy { it.x }) {
                val u = ultimo
                if (u == null || hypot(n.x - u.x, n.y - u.y) >= espacoM) {
                    lista += n
                    ultimo = n
                }
            }
            lista += nos.values.filter {
                it.andar == andar.id && (it.tipo == "exit" || escada.containsMatchIn(it.id))
            }
        }
        return lista
    }

    fun diagnosticar(): DiagnosticoGrafo {
        val conectados = HashSet<String>(arestas.size * 2)
        for (a in arestas) {
            conectados.add(a.de)
            conectados.add(a.para)
        }
        val nosOrfaos = nos.values.filter { it.id !in conectados }
        return DiagnosticoGrafo(orfaos = nosOrfaos)
    }

    /**
     * A* (ou Dijkstra, com aEstrela = false). Retorna null se não tem.
     *
     * No A* a fila é ordenada por (distância andada + distância em linha reta até o destino).
     * Nenhuma aresta do JSON é menor que a reta entre as pontas, então a estimativa nunca passa
     * do valor real e a rota sai igual à do Dijkstra, só que visitando menos nós.
     */
    fun rota(
        origemId: String,
        destinoId: String,
        evitarEscadas: Boolean = false,
        aEstrela: Boolean = true
    ): Rota? {
        val origem = nos[origemId] ?: return null
        val destino = nos[destinoId] ?: return null
        if (origemId == destinoId) return Rota(listOf(origem), emptyList())

        // Linha reta (3D) até o destino. Com aEstrela = false fica 0 e vira o Dijkstra.
        fun estimativa(id: String): Double {
            if (!aEstrela) return 0.0
            val n = nos.getValue(id)
            val dx = n.x - destino.x
            val dy = n.y - destino.y
            val dz = n.z - destino.z
            return sqrt(dx * dx + dy * dy + dz * dz)
        }

        val dist = HashMap<String, Double>()
        val anterior = HashMap<String, String>()
        val pesoDaAresta = HashMap<String, Double>()
        // (id, prioridade). No Dijkstra a prioridade é a própria distância.
        val fila = PriorityQueue<Pair<String, Double>>(compareBy<Pair<String, Double>> { it.second })

        dist[origemId] = 0.0
        fila.add(origemId to estimativa(origemId))

        while (fila.isNotEmpty()) {
            val (u, prioridade) = fila.poll()!!
            val d = dist.getValue(u)
            if (prioridade > d + estimativa(u) + 1e-9) continue // entrada velha da fila
            if (u == destinoId) break
            for (v in vizinhos[u].orEmpty()) {
                if (evitarEscadas && v.escada) continue
                val nd = d + v.peso
                if (nd < (dist[v.id] ?: Double.MAX_VALUE)) {
                    dist[v.id] = nd
                    anterior[v.id] = u
                    pesoDaAresta[v.id] = v.peso
                    fila.add(v.id to nd + estimativa(v.id))
                }
            }
        }

        if (destinoId !in anterior) return null

        val ids = ArrayList<String>()
        val pesos = ArrayList<Double>()
        var atual = destinoId
        while (atual != origemId) {
            ids.add(atual)
            pesos.add(pesoDaAresta.getValue(atual))
            atual = anterior.getValue(atual)
        }
        ids.add(origemId)
        ids.reverse()
        pesos.reverse()
        return Rota(ids.map { nos.getValue(it) }, pesos)
    }

    fun descrever(rota: Rota): List<String> {
        val c = rota.caminho
        if (c.size < 2) return listOf("Você já está no destino.")

        val passos = mutableListOf<String>()
        var acumulado = 0.0
        for (i in 1 until c.size) {
            val a = c[i - 1]
            val b = c[i]
            if (a.andar != b.andar) {
                if (acumulado > 0.5) {
                    passos += "Caminhe ${Math.round(acumulado)} m (${nomeAndar(a.andar)})"
                }
                acumulado = 0.0
                val verbo = if (b.z > a.z) "Suba" else "Desça"
                passos += "$verbo a escada até ${nomeAndar(b.andar)}"
            } else {
                acumulado += rota.pesos[i - 1]
            }
        }
        if (acumulado > 0.5) {
            passos += "Caminhe ${Math.round(acumulado)} m (${nomeAndar(c.last().andar)})"
        }
        passos += "Você chegou: ${c.last().rotulo}"
        return passos
    }
}