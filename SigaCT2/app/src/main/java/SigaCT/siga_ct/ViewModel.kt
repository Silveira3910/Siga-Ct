package SigaCT.siga_ct

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.hypot


interface Preferencias {
    fun lerComprimentoPasso(): Double
    fun salvarComprimentoPasso(valor: Double)
    /** Erro da bússola aprendido pelo rastreador numa navegação anterior (radianos). */
    fun lerDesvioBussola(): Double? = null
    fun salvarDesvioBussola(valor: Double) {}
}

object PreferenciasVazias : Preferencias {
    override fun lerComprimentoPasso(): Double = COMPRIMENTO_PASSO_M
    override fun salvarComprimentoPasso(valor: Double) {}
}

/** Ajustes do app*/
data class Configuracoes(
    val evitarEscadas: Boolean = false,           // Acessibilidade
    val comprimentoPassoM: Double = COMPRIMENTO_PASSO_M, // Calibração do passo
    val debug: Boolean = false,                   // Desenvolvedor
    val recalcularSozinho: Boolean = false        // Rastreador pelos sensores (+ Wi-Fi, se tiver coleta)
)

/** Tudo o que a tela mostra e chama funções do ViewModel. */
data class EstadoTela(
    val origem: No? = null,
    val destino: No? = null,
    val rota: Rota? = null,
    val passos: List<Passo> = emptyList(),
    val mensagem: String? = null,       // erro ou observação
    val aviso: String? = null,          // aviso temporário
    val andarVisivel: String = "",
    val modo: Modo = Modo.PARADO,
    val navegacaoAtiva: Boolean = false,
    val progressoM: Double = 0.0,        // metros já percorridos na rota
    val passosContados: Int = 0,
    val noSelecionado: No? = null,       // ponto tocado "Definir origem aqui"
    val corrigindo: Boolean = false,     // "Saí da rota": esperando a pessoa dizer onde está
    val localSensores: String? = null,   // onde o rastreador acha que a pessoa está
    val estimativaWifi: No? = null,      // onde o Wi-Fi acha que a pessoa está
    val config: Configuracoes = Configuracoes()
) {
    val navegando: Boolean get() = rota != null && navegacaoAtiva
    val posicao: Posicao? get() = rota?.posicaoEm(progressoM)
    val restanteM: Double get() = ((rota?.distanciaM ?: 0.0) - progressoM).coerceAtLeast(0.0)
    val passoAtual: Passo? get() = passos.lastOrNull { it.inicioM <= progressoM + 1e-6 }
}

class NavegacaoViewModel(
    val grafo: Grafo,
    private val preferencias: Preferencias = PreferenciasVazias
) : ViewModel() {

    /** Checagem do mapa feita uma vez quando nascer . Se houver orfãs,avias */
    val diagnostico: DiagnosticoGrafo = grafo.diagnosticar()
    private val orfaosIds: Set<String> = diagnostico.orfaos.map { it.id }.toSet()

    private val _estado = MutableStateFlow(
        EstadoTela(
            andarVisivel = grafo.andares.first().id,
            config = Configuracoes(
                comprimentoPassoM = preferencias.lerComprimentoPasso().coerceIn(PASSO_MIN_M, PASSO_MAX_M)
            )
        )
    )
    val estado: StateFlow<EstadoTela> = _estado.asStateFlow()

    /** Bússola e barômetro: o LeitorSensores da tela vai preenchendo enquanto o rastreador está ligado. */
    val sensores = EstadoSensores()
    private var rastreador: Rastreador? = null
    private var passosFora = 0
    private var leiturasFora = 0
    private var modoAntes = Modo.PARADO


    /**
     * Define a partida. É uma correção de posição se estiver recalculo :
     */
    fun definirOrigem(no: No?) {
        val e = _estado.value
        if (no != null && e.navegacaoAtiva && e.destino != null) {
            aplicarRota(no, e.destino, "Posição corrigida: partindo de ${no.rotulo}", manterNavegacao = true)
            return
        }
        _estado.update { it.copy(origem = no, noSelecionado = null) }
        recalcularEntrePontos()
    }

    /**
     * Define o destino e Recalcula a rota a partir do ponto
     */
    fun definirDestino(no: No?) {
        val e = _estado.value
        if (no != null && e.navegacaoAtiva && e.rota != null) {
            val aqui = e.rota.noMaisProximo(e.progressoM)
            aplicarRota(aqui, no, "Novo destino: ${no.rotulo}", manterNavegacao = true)
            return
        }
        _estado.update { it.copy(destino = no, noSelecionado = null) }
        recalcularEntrePontos()
    }

    fun selecionarNoNoMapa(no: No?) {
        _estado.update { it.copy(noSelecionado = no) }
    }

    fun definirOrigemAqui() {
        val no = _estado.value.noSelecionado ?: return
        definirOrigem(no)
    }

    fun definirDestinoAqui() {
        val no = _estado.value.noSelecionado ?: return
        definirDestino(no)
    }

    // ---------- Recálculo ----------

    /** Recalcula a rota a partir do ponto da rota mais próximo de onde a pessoa está. */
    fun recalcularDaPosicaoAtual(textoAviso: String = "Rota recalculada a partir da sua posição"): Boolean {
        val e = _estado.value
        val r = e.rota ?: return false
        val d = e.destino ?: return false
        val aqui = r.noMaisProximo(e.progressoM)
        return aplicarRota(aqui, d, textoAviso, manterNavegacao = true)
    }

    /** "Saí da rota": pausa até a pessoa dizer onde está (número da porta ou toque no mapa). */
    fun sairDaRota() {
        val e = _estado.value
        if (!e.navegando || e.corrigindo) return
        modoAntes = e.modo
        _estado.update { it.copy(modo = Modo.PARADO, corrigindo = true, mensagem = null) }
    }

    fun cancelarCorrecao() {
        _estado.update { it.copy(corrigindo = false, modo = modoAntes) }
    }

    /** Resposta do "Saí da rota". */
    fun estouEm(no: No) {
        recalcularDe(no, "Rota recalculada a partir de onde você está")
    }

    /**
     * Refaz a rota a partir de [no], mantendo o destino, e continua como estava (simulação ou passos).
     * Se [no] é uma sala, começa pela porta dela no corredor.
     */
    private fun recalcularDe(no: No, textoAviso: String): Boolean {
        val e = _estado.value
        val d = e.destino ?: return false
        val voltar = if (e.corrigindo) modoAntes else e.modo
        val partida = grafo.pontoPerto(no)
        // Ponto do corredor aparece como "Corredor, perto da porta 215" no campo "De".
        val origem = if (partida.tipo == "corridor") {
            val texto = grafo.descreverLocal(partida)
            partida.copy(nome = texto, rotulo = texto)
        } else {
            partida
        }
        _estado.update { it.copy(corrigindo = false) }
        val ok = aplicarRota(origem, d, textoAviso, manterNavegacao = true)
        _estado.update { it.copy(modo = voltar) }
        passosFora = 0
        leiturasFora = 0
        return ok
    }

    private fun recalcularEntrePontos() {
        val e = _estado.value
        val o = e.origem
        val d = e.destino
        if (o == null || d == null) {
            limparRota()
            return
        }
        aplicarRota(o, d, null, manterNavegacao = false)
    }

    private fun limparRota() {
        _estado.update {
            it.copy(
                rota = null,
                passos = emptyList(),
                progressoM = 0.0,
                modo = Modo.PARADO,
                navegacaoAtiva = false,
                passosContados = 0,
                mensagem = null,
                aviso = null,
                corrigindo = false
            )
        }
    }

    /**
     * Calcula e aplica uma rota. Com [manterNavegacao] continua navegando.
     */
    private fun aplicarRota(o: No, d: No, aviso: String?, manterNavegacao: Boolean): Boolean {
        val evitar = _estado.value.config.evitarEscadas
        val orfao = listOf(o, d).firstOrNull { it.id in orfaosIds }
        val nova = if (orfao == null) grafo.rota(o.id, d.id, evitar) else null

        if (nova == null) {
            val texto = when {
                orfao != null -> "O ponto \"${orfao.rotulo}\" está desconectado do mapa (nó órfão)."
                evitar -> "Não há caminho sem escadas até esse destino."
                else -> "Não encontrei um caminho."
            }
            if (manterNavegacao) {
                _estado.update { it.copy(mensagem = texto) }
            } else {
                _estado.update {
                    it.copy(
                        origem = o,
                        destino = d,
                        rota = null,
                        passos = emptyList(),
                        progressoM = 0.0,
                        modo = Modo.PARADO,
                        navegacaoAtiva = false,
                        passosContados = 0,
                        aviso = null,
                        mensagem = texto
                    )
                }
            }
            return false
        }

        val passos = grafo.gerarPassos(nova)
        _estado.update {
            it.copy(
                origem = o,
                destino = d,
                rota = nova,
                passos = passos,
                progressoM = 0.0,
                modo = if (manterNavegacao) it.modo else Modo.PARADO,
                navegacaoAtiva = manterNavegacao && it.navegacaoAtiva,
                passosContados = if (manterNavegacao) it.passosContados else 0,
                aviso = aviso,
                mensagem = null,
                noSelecionado = null,
                corrigindo = false,
                andarVisivel = o.andar
            )
        }
        return true
    }

    // ---------- Navegação ao vivo ----------

    fun iniciarSimulacao() = iniciar(Modo.SIMULACAO)

    fun iniciarContadorDePassos() = iniciar(Modo.PASSOS)

    private fun iniciar(novoModo: Modo) {
        val r = _estado.value.rota ?: return
        _estado.update {
            val progresso = if (it.progressoM >= r.distanciaM) 0.0 else it.progressoM
            it.copy(
                modo = novoModo,
                navegacaoAtiva = true,
                progressoM = progresso,
                mensagem = null,
                andarVisivel = r.posicaoEm(progresso).andar
            )
        }
    }

    fun pausar() {
        _estado.update { it.copy(modo = Modo.PARADO) }
    }

    fun reiniciar() {
        _estado.update {
            it.copy(
                modo = Modo.PARADO,
                navegacaoAtiva = false,
                progressoM = 0.0,
                passosContados = 0,
                aviso = null,
                corrigindo = false,
                andarVisivel = it.rota?.caminho?.first()?.andar ?: it.andarVisivel
            )
        }
    }

    fun avancarSimulacao(segundos: Double) {
        if (_estado.value.modo == Modo.SIMULACAO) {
            avancarMetros(segundos * VELOCIDADE_SIMULACAO_M_S)
        }
    }

    fun registrarPasso() = registrarPassos(1)

    /** Cada passo detectado avança a posição pelo tamanho do passo. */
    fun registrarPassos(quantidade: Int) {
        val e = _estado.value
        if (e.modo != Modo.PASSOS || quantidade <= 0) return
        _estado.update { it.copy(passosContados = it.passosContados + quantidade) }
        avancarMetros(quantidade * e.config.comprimentoPassoM)
    }

    private fun avancarMetros(metros: Double) {
        val e = _estado.value
        val r = e.rota ?: return
        moverPara(minOf(r.distanciaM, e.progressoM + metros))
    }

    /** Põe a posição em [novo] metros da rota (o rastreador e o Wi-Fi também podem voltar). */
    private fun moverPara(novo: Double) {
        val e = _estado.value
        val r = e.rota ?: return
        val total = r.distanciaM
        val antes = r.posicaoEm(e.progressoM)
        val depois = r.posicaoEm(novo)
        val chegou = novo >= total
        val mudouAndar = depois.andar != antes.andar

        val avisoNovo = when {
            chegou -> "Você chegou ao destino"
            mudouAndar -> "Você mudou de andar: ${grafo.nomeAndar(depois.andar)}"
            else -> null
        }
        _estado.update {
            it.copy(
                progressoM = novo,
                modo = if (chegou) Modo.PARADO else it.modo,
                aviso = avisoNovo ?: it.aviso,
                andarVisivel = if (mudouAndar) depois.andar else it.andarVisivel
            )
        }
    }

    // ---------- Recálculo automático (rastreador pelos sensores + Wi-Fi) ----------

    /** Liga o rastreador junto com a navegação por passos e desliga quando ela para. */
    fun atualizarRastreador() {
        val e = _estado.value
        val r = e.rota
        if (e.modo == Modo.PASSOS && e.config.recalcularSozinho && r != null) {
            if (rastreador == null) {
                val p = r.posicaoEm(e.progressoM)
                val inicio = grafo.nos.values
                    .filter { andarBase(it.andar) == andarBase(p.andar) }
                    .minBy { hypot(it.x - p.x, it.y - p.y) }
                rastreador = Rastreador(grafo, inicio, preferencias.lerDesvioBussola())
                sensores.zerarAltura(grafo.andares.firstOrNull { it.id == andarBase(inicio.andar) }?.z ?: 0.0)
                passosFora = 0
            }
        } else if (rastreador != null) {
            rastreador = null
            sensores.esquecerAltura()
            _estado.update { it.copy(localSensores = null) }
        }
    }

    /**
     * Passo vindo do sensor do celular. Com o rastreador ligado, o passo anda no mapa na direção da
     * bússola e serve para ver se a pessoa saiu da rota; senão, só avança na rota.
     */
    fun registrarPassoDoSensor() {
        val e = _estado.value
        val r = e.rota
        val rs = rastreador
        val rumo = sensores.rumo
        if (e.modo != Modo.PASSOS || r == null || rs == null || rumo == null) {
            registrarPasso()
            return
        }
        _estado.update { it.copy(passosContados = it.passosContados + 1) }

        if (sensores.temBarometro) {
            val andarPeloAr = sensores.andarAtual(grafo) ?: return // entre andares: está na escada
            if (andarPeloAr != rs.andar) rs.trocarAndar(andarPeloAr)
        } else if (!rs.naEscada) {
            seguirEscadaDaRota(r, rs)
        }
        rs.passo(rumo, e.config.comprimentoPassoM)

        val pos = rs.posicao()
        val espalhamento = rs.espalhamento()
        _estado.update {
            it.copy(localSensores = "${grafo.descreverLocal(rs.estimativa())} (±${Math.round(espalhamento)} m)")
        }
        if (espalhamento >= ESPALHAMENTO_CONFIAVEL_M) {
            // Rastreador ainda sem certeza: segue a rota como sem ele, para a posição não travar.
            avancarMetros(e.config.comprimentoPassoM)
            return
        }
        if (rs.desvioFirme()) preferencias.salvarDesvioBussola(rs.desvioMedio())

        if (r.distanciaAte(pos) > LIMITE_FORA_DA_ROTA_SENSORES_M) {
            passosFora++
            if (passosFora >= PASSOS_FORA_PARA_RECALCULAR) {
                recalcularDe(rs.estimativa(), "Você saiu do caminho. Rota recalculada.")
            }
        } else {
            passosFora = 0
            r.metrosAte(pos)?.let { moverPara(minOf(r.distanciaM, it)) }
        }
    }

    /**
     * Sem barômetro: quando o rastreador chega na escada em que a rota troca de andar,
     * assume que a pessoa subiu/desceu como a rota manda.
     */
    private fun seguirEscadaDaRota(r: Rota, rs: Rastreador) {
        val c = r.caminho
        val pos = rs.posicao()
        for (i in 0 until c.size - 1) {
            val a = c[i]
            if (a.tipo != "stairs" || andarBase(a.andar) != rs.andar) continue
            if (andarBase(c[i + 1].andar) == andarBase(a.andar)) continue
            if (hypot(a.x - pos.x, a.y - pos.y) > 3.0) continue
            var j = i + 1
            while (j + 1 < c.size && andarBase(c[j + 1].andar) != andarBase(c[j].andar)) j++
            rs.subirEscada(c[j], PASSOS_POR_ANDAR * (j - i))
            return
        }
    }

    /**
     * Posição pelo Wi-Fi (comparando com a coleta). Com o rastreador ligado, só corrige a posição dele
     * quando discorda muito; sem ele, fora da rota em 2 leituras seguidas -> recalcula, e na rota
     * adianta o progresso se os passos ficaram para trás.
     */
    fun posicaoPeloWifi(no: No) {
        _estado.update { it.copy(estimativaWifi = no) }
        val e = _estado.value
        if (e.modo != Modo.PASSOS) return
        val rs = rastreador
        if (rs != null && sensores.rumo != null) {
            val pos = rs.posicao()
            if (andarBase(no.andar) != rs.andar || hypot(no.x - pos.x, no.y - pos.y) > 10.0) {
                leiturasFora++
                if (leiturasFora >= 2) {
                    leiturasFora = 0
                    rs.reposicionar(no)
                }
            } else {
                leiturasFora = 0
            }
            return
        }
        val r = e.rota ?: return
        if (r.distanciaAte(no) > LIMITE_FORA_DA_ROTA_M) {
            leiturasFora++
            if (leiturasFora >= 2) {
                recalcularDe(no, "Você saiu do caminho. Rota recalculada.")
            }
        } else {
            leiturasFora = 0
            val m = r.metrosAte(no)
            if (m != null && m - e.progressoM > ADIANTAR_PROGRESSO_M) {
                moverPara(minOf(r.distanciaM, m))
            }
        }
    }

    // ---------- Tela e ajustes ----------

    fun mostrarAndar(id: String) {
        _estado.update { it.copy(andarVisivel = id) }
    }

    fun limparAviso() {
        _estado.update { it.copy(aviso = null) }
    }

    fun mostrarMensagem(texto: String?) {
        _estado.update { it.copy(mensagem = texto) }
    }

    /** "Evitar escadas" (Acessibilidade). */
    fun definirEvitarEscadas(valor: Boolean) {
        val antes = _estado.value.config
        _estado.update { it.copy(config = it.config.copy(evitarEscadas = valor)) }
        val e = _estado.value
        when {
            e.navegando -> {
                val texto = if (valor) "Rota recalculada sem escadas" else "Rota recalculada: escadas liberadas"
                if (!recalcularDaPosicaoAtual(texto)) {
                    _estado.update { it.copy(config = antes) }
                }
            }
            e.origem != null && e.destino != null -> recalcularEntrePontos()
        }
    }

    /** Calibração do passo (médio do passo) */
    fun definirComprimentoPasso(metros: Double) {
        val valor = metros.coerceIn(PASSO_MIN_M, PASSO_MAX_M)
        preferencias.salvarComprimentoPasso(valor)
        _estado.update { it.copy(config = it.config.copy(comprimentoPassoM = valor)) }
    }

    fun definirDebug(valor: Boolean) {
        _estado.update { it.copy(config = it.config.copy(debug = valor)) }
    }

    fun definirRecalcularSozinho(valor: Boolean) {
        _estado.update { it.copy(config = it.config.copy(recalcularSozinho = valor)) }
        atualizarRastreador()
    }

    companion object {
        const val PASSO_MIN_M = 0.40
        const val PASSO_MAX_M = 1.00
    }
}

class NavegacaoViewModelFabrica(
    private val grafo: Grafo,
    private val preferencias: Preferencias
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T =
        NavegacaoViewModel(grafo, preferencias) as T
}