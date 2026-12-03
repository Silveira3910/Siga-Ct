package SigaCT.siga_ct

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update


interface Preferencias {
    fun lerComprimentoPasso(): Double
    fun salvarComprimentoPasso(valor: Double)
}

object PreferenciasVazias : Preferencias {
    override fun lerComprimentoPasso(): Double = COMPRIMENTO_PASSO_M
    override fun salvarComprimentoPasso(valor: Double) {}
}

/** Ajustes do app*/
data class Configuracoes(
    val evitarEscadas: Boolean = false,           // Acessibilidade
    val comprimentoPassoM: Double = COMPRIMENTO_PASSO_M, // Calibração do passo
    val debug: Boolean = false                    // Desenvolvedor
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
                aviso = null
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
        val total = r.distanciaM
        val antes = r.posicaoEm(e.progressoM)
        val novo = minOf(total, e.progressoM + metros)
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