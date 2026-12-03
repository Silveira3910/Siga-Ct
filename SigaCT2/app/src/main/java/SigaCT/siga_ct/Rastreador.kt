package SigaCT.siga_ct

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Quantos palpites de posição o rastreador mantém. */
const val NUM_PARTICULAS = 400

/** Quanto a direção medida pode errar em relação ao corredor (a bússola dentro do prédio erra bastante). */
const val SIGMA_RUMO_GRAUS = 30.0

/** Abaixo disso (em metros) os palpites estão juntos e dá para confiar na posição. */
const val ESPALHAMENTO_CONFIAVEL_M = 6.0

/** Sem barômetro: passos que a pessoa dá para subir/descer um andar (28 degraus + patamar). */
const val PASSOS_POR_ANDAR = 30

/**
 * Acompanha a pessoa pelo prédio só com os sensores do celular, sem Wi-Fi e sem coleta.
 *
 * É um filtro de partículas preso ao grafo: cada partícula é um palpite de onde a pessoa está
 * (num corredor, porta ou sala) e de quanto a bússola está desviada ali. A cada passo detectado,
 * todas andam ~0,7 m na direção medida, mas só por onde o grafo deixa. Os palpites que não batem
 * com a direção (ex.: a pessoa virou para entrar numa porta e o palpite estava longe de qualquer
 * porta, ou chegou no fim do corredor) perdem peso e são trocados por cópias dos que batem.
 *
 * O norte da planta não é confiável, então 1 em cada 5 palpites começa com a bússola invertida
 * (180°). Se for o caso, esses sobrevivem e os outros somem nas primeiras curvas.
 */
class Rastreador(
    private val grafo: Grafo,
    inicio: No,
    desvioConhecido: Double? = null,
    private val rnd: Random = Random.Default
) {
    private class Particula(
        var de: No,
        var para: No,
        var t: Double,          // posição: fração (0..1) do trecho de -> para
        var escala: Double,     // tamanho do passo desta pessoa (multiplica os 0,7 m)
        var desvio: Double,     // erro da bússola (radianos)
        var peso: Double
    )

    // Vizinhos sem as escadas: troca de andar é tratada à parte (barômetro ou rota).
    private val vizinhos: Map<String, List<No>> = run {
        val m = HashMap<String, MutableList<No>>()
        for (a in grafo.arestas) {
            if (a.escada) continue
            val n1 = grafo.nos[a.de] ?: continue
            val n2 = grafo.nos[a.para] ?: continue
            m.getOrPut(n1.id) { mutableListOf() }.add(n2)
            m.getOrPut(n2.id) { mutableListOf() }.add(n1)
        }
        m
    }

    private var particulas: MutableList<Particula> = espalhar(inicio, desvioConhecido)

    var andar: String = andarBase(inicio.andar)
        private set

    private var passosNaEscada = 0
    private var destinoEscada: No? = null

    /** Subindo/descendo uma escada (sem barômetro): os passos não andam no mapa. */
    val naEscada: Boolean get() = passosNaEscada > 0

    val confiante: Boolean get() = espalhamento() < ESPALHAMENTO_CONFIAVEL_M

    // ---------------------------------------------------------------- passos

    /** Um passo detectado, com a direção medida (radianos, no sistema do mapa). */
    fun passo(rumoMedido: Double, comprimento: Double = COMPRIMENTO_PASSO_M) {
        if (passosNaEscada > 0) {
            passosNaEscada--
            if (passosNaEscada == 0) destinoEscada?.let { reposicionar(it) }
            return
        }
        val sigma = rad(SIGMA_RUMO_GRAUS)
        var soma = 0.0
        for (p in particulas) {
            val rumo = rumoMedido - p.desvio + gauss() * rad(5.0)
            mover(p, rumo, comprimento * p.escala)
            val d = if (p.de.id == p.para.id) PI / 2 else dif(angulo(p.de, p.para), rumo)
            p.peso *= exp(-d * d / (2 * sigma * sigma)) + 1e-3
            soma += p.peso
        }
        if (soma <= 0.0 || soma.isNaN()) {
            particulas.forEach { it.peso = 1.0 / particulas.size }
            return
        }
        particulas.forEach { it.peso /= soma }
        val efetivas = 1.0 / particulas.sumOf { it.peso * it.peso }
        if (efetivas < particulas.size / 2) reamostrar()
    }

    /** Anda [metros] pelo grafo, escolhendo nos cruzamentos o caminho que bate com o rumo. */
    private fun mover(p: Particula, rumo: Double, metros: Double) {
        // Vira para o lado do trecho que bate com a direção (dá para voltar pelo corredor).
        if (p.de.id != p.para.id && abs(dif(angulo(p.de, p.para), rumo)) > PI / 2) {
            val tmp = p.de
            p.de = p.para
            p.para = tmp
            p.t = 1 - p.t
        }
        var resta = metros
        var voltas = 0
        while (resta > 1e-6 && voltas++ < 30) {
            if (p.de.id == p.para.id) {
                p.para = escolher(p.de, rumo) ?: return
                p.t = 0.0
                continue
            }
            val comp = distancia(p.de, p.para)
            val falta = (1 - p.t) * comp
            if (resta < falta) {
                p.t += resta / comp
                resta = 0.0
            } else {
                resta -= falta
                val chegou = p.para
                val proximo = escolher(chegou, rumo)
                if (proximo == null) {
                    p.t = 1.0
                    return
                }
                p.de = chegou
                p.para = proximo
                p.t = 0.0
            }
        }
    }

    /** Sorteia o próximo trecho a partir de [no], dando mais chance ao que aponta para o [rumo]. */
    private fun escolher(no: No, rumo: Double): No? {
        val viz = vizinhos[no.id]
        if (viz.isNullOrEmpty()) return null
        val sigma = rad(SIGMA_RUMO_GRAUS)
        val pesos = DoubleArray(viz.size) { i ->
            val n = viz[i]
            if (distancia(no, n) < 0.05) {
                0.3 // trecho sem comprimento: a direção não importa
            } else {
                val d = dif(angulo(no, n), rumo)
                exp(-d * d / (2 * sigma * sigma))
            }
        }
        val total = pesos.sum()
        if (total <= 0) return viz[rnd.nextInt(viz.size)]
        var r = rnd.nextDouble() * total
        for (i in viz.indices) {
            r -= pesos[i]
            if (r <= 0) return viz[i]
        }
        return viz.last()
    }

    private fun reamostrar() {
        val n = particulas.size
        val novas = ArrayList<Particula>(n)
        val passo = 1.0 / n
        var u = rnd.nextDouble() * passo
        var acumulado = particulas[0].peso
        var i = 0
        repeat(n) {
            while (u > acumulado && i < n - 1) {
                i++
                acumulado += particulas[i].peso
            }
            val p = particulas[i]
            val comp = distancia(p.de, p.para)
            val t = if (comp > 0) (p.t + gauss() * 0.3 / comp).coerceIn(0.0, 1.0) else p.t
            novas += Particula(
                p.de, p.para, t,
                escala = (p.escala + gauss() * 0.02).coerceIn(0.7, 1.35),
                desvio = p.desvio + gauss() * rad(1.5),
                peso = passo
            )
            u += passo
        }
        particulas = novas
    }

    // ---------------------------------------------------------------- andares

    /** O barômetro disse que a pessoa chegou em outro andar: os palpites vão para a escada de lá. */
    fun trocarAndar(novo: String) {
        if (novo == andar) return
        val escada = Regex("-E\\d$")
        val pos = posicao()
        val alvo = grafo.nos.values
            .filter { andarBase(it.andar) == novo && it.tipo == "stairs" && escada.containsMatchIn(it.id) }
            .minByOrNull { hypot(it.x - pos.x, it.y - pos.y) }
            ?: return
        reposicionar(alvo)
    }

    /** Sem barômetro: a pessoa entrou na escada da rota; depois de [passos] passos, aparece em [destino]. */
    fun subirEscada(destino: No, passos: Int) {
        destinoEscada = destino
        passosNaEscada = passos
    }

    /** Recomeça em volta de [no], mantendo o que já aprendeu da bússola e do tamanho do passo. */
    fun reposicionar(no: No) {
        val antigas = particulas
        val viz = vizinhos[no.id].orEmpty()
        particulas = MutableList(NUM_PARTICULAS) {
            val modelo = sortearPorPeso(antigas)
            novaParticula(no, viz, modelo.desvio + gauss() * rad(3.0), modelo.escala)
        }
        andar = andarBase(no.andar)
        passosNaEscada = 0
    }

    // ---------------------------------------------------------------- resultado

    /** Posição média dos palpites. */
    fun posicao(): Posicao {
        var x = 0.0
        var y = 0.0
        var w = 0.0
        for (p in particulas) {
            x += xDe(p) * p.peso
            y += yDe(p) * p.peso
            w += p.peso
        }
        return Posicao(x / w, y / w, andar)
    }

    /** Quão espalhados estão os palpites (m). Pequeno = o rastreador tem certeza de onde a pessoa está. */
    fun espalhamento(): Double {
        val m = posicao()
        var s = 0.0
        var w = 0.0
        for (p in particulas) {
            val dx = xDe(p) - m.x
            val dy = yDe(p) - m.y
            s += (dx * dx + dy * dy) * p.peso
            w += p.peso
        }
        return sqrt(s / w)
    }

    /** Nó do grafo mais votado: cada palpite vota no nó mais perto dele. */
    fun estimativa(): No {
        val votos = HashMap<String, Double>()
        for (p in particulas) {
            val no = if (p.t < 0.5) p.de else p.para
            votos[no.id] = (votos[no.id] ?: 0.0) + p.peso
        }
        return grafo.nos.getValue(votos.maxByOrNull { it.value }!!.key)
    }

    /** Erro médio da bússola aprendido até agora (radianos), para guardar e usar da próxima vez. */
    fun desvioMedio(): Double {
        var s = 0.0
        var c = 0.0
        for (p in particulas) {
            s += sin(p.desvio) * p.peso
            c += cos(p.desvio) * p.peso
        }
        return atan2(s, c)
    }

    /** Se os palpites concordam sobre o erro da bússola (espalhamento menor que ~10°). */
    fun desvioFirme(): Boolean {
        var s = 0.0
        var c = 0.0
        var w = 0.0
        for (p in particulas) {
            s += sin(p.desvio) * p.peso
            c += cos(p.desvio) * p.peso
            w += p.peso
        }
        return hypot(s, c) / w > 0.985
    }

    // ---------------------------------------------------------------- auxiliares

    private fun espalhar(no: No, desvioConhecido: Double?): MutableList<Particula> {
        val viz = vizinhos[no.id].orEmpty()
        return MutableList(NUM_PARTICULAS) { i ->
            val desvio = if (desvioConhecido != null) {
                desvioConhecido + gauss() * rad(8.0)
            } else {
                (if (i % 5 == 0) PI else 0.0) + gauss() * rad(20.0)
            }
            novaParticula(no, viz, desvio, (1.0 + gauss() * 0.1).coerceIn(0.7, 1.35))
        }
    }

    private fun novaParticula(no: No, viz: List<No>, desvio: Double, escala: Double): Particula {
        if (viz.isEmpty()) return Particula(no, no, 0.0, escala, desvio, 1.0 / NUM_PARTICULAS)
        val para = viz[rnd.nextInt(viz.size)]
        val comp = distancia(no, para)
        val t = if (comp > 0) min(1.0, rnd.nextDouble() * 1.5 / comp) else 0.0
        return Particula(no, para, t, escala, desvio, 1.0 / NUM_PARTICULAS)
    }

    private fun sortearPorPeso(lista: List<Particula>): Particula {
        var r = rnd.nextDouble() * lista.sumOf { it.peso }
        for (p in lista) {
            r -= p.peso
            if (r <= 0) return p
        }
        return lista.last()
    }

    private fun xDe(p: Particula) = p.de.x + (p.para.x - p.de.x) * p.t
    private fun yDe(p: Particula) = p.de.y + (p.para.y - p.de.y) * p.t

    private fun gauss(): Double {
        val u = 1.0 - rnd.nextDouble()
        val v = rnd.nextDouble()
        return sqrt(-2.0 * ln(u)) * cos(2 * PI * v)
    }
}

private fun rad(graus: Double) = graus * PI / 180.0

private fun distancia(a: No, b: No) = hypot(b.x - a.x, b.y - a.y)

/** Ângulo do trecho a -> b no mapa (radianos, atan2 com y para baixo, como na planta). */
private fun angulo(a: No, b: No) = atan2(b.y - a.y, b.x - a.x)

/** Diferença entre dois ângulos, entre -PI e PI. */
fun dif(a: Double, b: Double): Double {
    var d = (a - b) % (2 * PI)
    if (d > PI) d -= 2 * PI
    if (d < -PI) d += 2 * PI
    return d
}
