package SigaCT.siga_ct
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import SigaCT.siga_ct.ui.theme.SigaCTTheme
import SigaCT.siga_ct.ui.theme.Verde600
import SigaCT.siga_ct.ui.theme.Verde900
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

val CorPrincipal = Color(0xFF006B5B)
val CorPartida = Color(0xFF00865A)
val CorDestino = Color(0xFFD62828)
val CorVoce = Color(0xFFD81B60)

enum class Escolha { PARTIDA, CHEGADA }

data class OpcoesDebug(
    val grafo: Boolean = true,
    val rotulos: Boolean = false,
    val toque: Boolean = false,
    val calibrar: Boolean = false
)

/** Distância máxima de toque */
const val RAIO_TOQUE_M = 10.0

/** Tipos de ponto que dá para tocar no mapa: normal e quando a pessoa saiu da rota. */
val TOCAVEIS_NORMAL = setOf("room", "exit")
val TOCAVEIS_CORRECAO = setOf("room", "exit", "door", "stairs")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val grafo = CarregadorGrafo.deAssets(this)
        val viewModel = ViewModelProvider(
            this,
            NavegacaoViewModelFabrica(grafo, PreferenciasDoApp(this))
        )[NavegacaoViewModel::class.java]

        setContent {
            SigaCTTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Tela(viewModel)
                }
            }
        }
    }
}

private fun diferencaAngularGraus(a: Float, b: Float): Float {
    val diff = ((a - b + 540f) % 360f) - 180f
    return abs(diff)
}

/**
 * Azimute da bússola (graus a partir do norte magnético) -> direção no sistema do mapa
 * (graus; 0 = para a direita da planta, 90 = para baixo). Ver NORTE_NO_MAPA_GRAUS.
 */
private fun azimuteNoMapa(azimute: Float, declinacao: Float): Float {
    val graus = azimute + declinacao + NORTE_NO_MAPA_GRAUS.toFloat()
    return ((graus % 360f) + 360f) % 360f
}

/** Direção em graus do segmento da rota, no sistema do mapa (0 = direita da planta, 90 = para baixo). */
private fun rumoSegmentoAtualGraus(rota: Rota, progressoM: Double): Float? {
    if (rota.caminho.size < 2 || rota.pesos.isEmpty()) return null
    var restante = progressoM.coerceIn(0.0, rota.distanciaM)
    for (i in 1 until rota.caminho.size) {
        val a = rota.caminho[i - 1]
        val b = rota.caminho[i]
        val peso = rota.pesos[i - 1]
        if (restante <= peso || i == rota.caminho.lastIndex) {
            val dx = b.x - a.x
            val dy = b.y - a.y
            if (hypot(dx, dy) < 1e-4) return null
            // No plano do mapa: +X = direita da planta (0°), +Y = para baixo (90°)
            val ang = Math.toDegrees(atan2(dy, dx)).toFloat()
            return ((ang % 360f) + 360f) % 360f
        }
        restante -= peso
    }
    return null
}

@Composable
fun Tela(viewModel: NavegacaoViewModel) {
    val contexto = LocalContext.current
    val estado by viewModel.estado.collectAsState()
    val grafo = viewModel.grafo

    var escolhendo by remember { mutableStateOf(Escolha.PARTIDA) }
    var opcoesDebug by remember { mutableStateOf(OpcoesDebug()) }
    var azimuteGraus by remember { mutableStateOf<Float?>(null) }
    var passosForaRumo by remember { mutableIntStateOf(0) }

    // Wi-Fi: coleta das impressões (tela da equipe) e posição durante a navegação.
    val baseWifi = remember { BaseWifi.carregar(contexto) }
    var telaColeta by remember { mutableStateOf(false) }

    val r = estado.rota
    val progresso = estado.progressoM
    val passoAtual = estado.passoAtual
    val navegando = estado.navegando
    val corrigindo = estado.corrigindo
    val recalcularSozinho = estado.config.recalcularSozinho

    val sensorDisponivel = remember {
        val sm = contexto.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
    }
    val temBussola = remember {
        val sm = contexto.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null
    }
    val declinacao = remember {
        GeomagneticField(LATITUDE_CT, LONGITUDE_CT, ALTITUDE_CT, System.currentTimeMillis()).declination
    }
    // Para onde o celular aponta, no sistema do mapa (cone no mapa e aviso de direção).
    val rumoMapa = azimuteGraus?.let { azimuteNoMapa(it, declinacao) }

    LaunchedEffect(r, navegando) {
        passosForaRumo = 0
    }

    // Bússola
    ObservadorOrientacao(ativo = navegando) { graus ->
        azimuteGraus = graus
    }

    val tratarToque: (No) -> Unit = { no ->
        if (escolhendo == Escolha.PARTIDA) {
            viewModel.definirOrigem(no)
            if (estado.destino == null) escolhendo = Escolha.CHEGADA
        } else {
            viewModel.definirDestino(no)
        }
    }

    val pedirLocalizacao = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.definirRecalcularSozinho(true)
        if (!temPermissaoWifi(contexto)) {
            viewModel.mostrarMensagem(
                "Sem a localização o Wi-Fi fica de fora, mas os sensores continuam funcionando."
            )
        }
    }

    val pedirPermissao = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { concedida ->
        viewModel.iniciarContadorDePassos()
        if (!concedida) {
            viewModel.mostrarMensagem(
                "Sem a permissão de atividade física o celular não conta os passos. " +
                        "Use o botão \"+5 passos (teste)\"."
            )
        }
    }

    fun iniciarPassos() {
        val total = r?.distanciaM ?: return
        if (progresso >= total) viewModel.reiniciar()
        val precisaPermissao = Build.VERSION.SDK_INT >= 29 && sensorDisponivel &&
                ContextCompat.checkSelfPermission(
                    contexto, Manifest.permission.ACTIVITY_RECOGNITION
                ) != PackageManager.PERMISSION_GRANTED
        if (precisaPermissao) {
            pedirPermissao.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        } else {
            if (!sensorDisponivel) {
                viewModel.mostrarMensagem(
                    "Este aparelho não tem sensor de passos. Use o botão \"+5 passos (teste)\"."
                )
            }
            viewModel.iniciarContadorDePassos()
        }
    }

    fun aoDetectarPasso() {
        // Com "Recalcular sozinho" o rastreador do ViewModel cuida do desvio.
        viewModel.registrarPassoDoSensor()
        if (viewModel.estado.value.config.recalcularSozinho) return

        val rotaAtual = viewModel.estado.value.rota ?: return
        val progAtual = viewModel.estado.value.progressoM
        val rumoAtual = rumoMapa
        val rumoEsperado = rumoSegmentoAtualGraus(rotaAtual, progAtual)

        if (rumoAtual != null && rumoEsperado != null) {
            val delta = diferencaAngularGraus(rumoAtual, rumoEsperado)
            if (delta > 105f) {
                passosForaRumo += 1
                if (passosForaRumo >= 3) {
                    passosForaRumo = 0
                    viewModel.mostrarMensagem(
                        "Direção diferente da rota (${delta.roundToInt()}°). Se virou errado, toque em \"Saí da rota\"."
                    )
                }
            } else {
                passosForaRumo = 0
            }
        }
    }

    // Simulação
    LaunchedEffect(estado.modo, estado.rota) {
        if (estado.modo == Modo.SIMULACAO && estado.rota != null) {
            var anterior = withFrameMillis { it }
            while (viewModel.estado.value.modo == Modo.SIMULACAO) {
                val agora = withFrameMillis { it }
                val dtSegundos = ((agora - anterior).coerceAtLeast(0L)) / 1000.0
                viewModel.avancarSimulacao(dtSegundos)
                anterior = agora
            }
        }
    }

    // Sensor de passos (modo PASSOS).
    if (estado.modo == Modo.PASSOS) {
        ContadorDePassos {
            aoDetectarPasso()
        }
    }

    // Rastreador pelos sensores: liga junto com a navegação por passos e desliga quando ela para.
    LaunchedEffect(estado.modo, recalcularSozinho) {
        viewModel.atualizarRastreador()
    }

    // Bússola e barômetro do rastreador.
    if (estado.modo == Modo.PASSOS && recalcularSozinho) {
        LeitorSensores(viewModel.sensores)
    }

    // Wi-Fi: compara a leitura com a coleta para saber onde a pessoa está.
    if (estado.modo == Modo.PASSOS && recalcularSozinho && baseWifi.temDados) {
        LeitorWifi { leitura ->
            baseWifi.localizar(grafo, leitura)?.let { viewModel.posicaoPeloWifi(it) }
        }
    }

    if (telaColeta) {
        TelaColeta(grafo, baseWifi, aoVoltar = { telaColeta = false })
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        CabecalhoApp()

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ---------- Busca ----------
            CartaoSecao(titulo = "Encontre um ambiente") {
                SeletorDeLocal("De (onde você está)", grafo, estado.origem, CorPartida) {
                    viewModel.definirOrigem(it)
                }
                SeletorDeLocal("Para (sala procurada)", grafo, estado.destino, CorDestino) {
                    viewModel.definirDestino(it)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OpcaoComSwitch(
                        texto = "Evitar escadas",
                        marcado = estado.config.evitarEscadas,
                        modifier = Modifier.weight(1f),
                        aoMudar = { viewModel.definirEvitarEscadas(it) }
                    )
                    OpcaoComSwitch(
                        texto = "Debug",
                        marcado = estado.config.debug,
                        modifier = Modifier.weight(1f),
                        aoMudar = { viewModel.definirDebug(it) }
                    )
                }

                OpcaoComSwitch(
                    texto = "Recalcular sozinho se eu sair da rota",
                    marcado = recalcularSozinho,
                    modifier = Modifier.fillMaxWidth(),
                    aoMudar = { ligar ->
                        if (ligar && baseWifi.temDados && !temPermissaoWifi(contexto)) {
                            pedirLocalizacao.launch(PERMISSOES_WIFI)
                        } else {
                            viewModel.definirRecalcularSozinho(ligar)
                        }
                    }
                )
                if (recalcularSozinho) {
                    Text(
                        "Funciona com \"Usar passos do celular\": usa os passos, a bússola e o barômetro" +
                                (if (baseWifi.temDados) ", mais o Wi-Fi da coleta." else ".") +
                                " Segure o celular na frente do corpo, apontando para onde você anda.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (baseWifi.temDados && !localizacaoLigada(contexto)) {
                        Text(
                            "Ligue a localização do celular para o app conseguir ler o Wi-Fi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                if (estado.config.debug) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CheckboxDebug("Grafo", opcoesDebug.grafo) {
                            opcoesDebug = opcoesDebug.copy(grafo = it)
                        }
                        CheckboxDebug("Rótulos", opcoesDebug.rotulos) {
                            opcoesDebug = opcoesDebug.copy(rotulos = it)
                        }
                        CheckboxDebug("Toque", opcoesDebug.toque) {
                            opcoesDebug = opcoesDebug.copy(toque = it)
                        }
                        CheckboxDebug("Calibrar", opcoesDebug.calibrar) {
                            opcoesDebug = opcoesDebug.copy(calibrar = it)
                        }
                    }
                }
            }

            // ---------- Avisos ----------
            estado.aviso?.let { avisoTexto ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = Color(0xFFFFF4D6),
                    border = BorderStroke(1.dp, Color(0xFFF2D58A)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("ℹ️", fontSize = 16.sp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            avisoTexto,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFF4A3B00),
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.limparAviso() }) {
                            Text("OK")
                        }
                    }
                }
            }

            estado.mensagem?.let {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = Color(0xFFFDECEA),
                    border = BorderStroke(1.dp, Color(0xFFF3C4BF)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            // ---------- Rota ----------
            if (r != null) {
                val metros = r.distanciaM
                val minutos = maxOf(1L, Math.round(metros / 70.0))

                CartaoSecao(titulo = "Sua rota") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "${Math.round(metros)} m",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                "~$minutos min",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (corrigindo) {
                        // Saiu da rota: pergunta onde a pessoa está
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Onde você está agora?",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    "Digite o número da porta mais perto de você " +
                                            "ou toque no mapa onde você está.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                SeletorDeLocal("Estou perto de", grafo, null, CorVoce) { no ->
                                    if (no != null) viewModel.estouEm(no)
                                }
                                BotaoSecundario("Cancelar") { viewModel.cancelarCorrecao() }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (estado.modo == Modo.PARADO) {
                                BotaoPrincipal("▶ Simular caminhada") { viewModel.iniciarSimulacao() }
                                BotaoSecundario("Usar passos do celular") { iniciarPassos() }
                            } else {
                                BotaoPrincipal("Pausar") { viewModel.pausar() }
                                if (estado.modo == Modo.PASSOS) {
                                    BotaoSecundario("+1 passo") { aoDetectarPasso() }
                                    BotaoSecundario("+5 passos") { viewModel.registrarPassos(5) }
                                }
                            }
                            if (navegando) {
                                BotaoSecundario("Saí da rota") {
                                    passosForaRumo = 0
                                    viewModel.sairDaRota()
                                }
                                BotaoSecundario("Recalcular daqui") {
                                    passosForaRumo = 0
                                    viewModel.mostrarMensagem(null)
                                    viewModel.recalcularDaPosicaoAtual("Rota recalculada da posição atual")
                                }
                            }
                            if (progresso > 0.0 || navegando) {
                                BotaoSecundario("Reiniciar") { viewModel.reiniciar() }
                            }
                        }
                    }
                }

                if (navegando && !corrigindo) {
                    val total = r.distanciaM
                    val fracao = if (total > 0) (progresso / total).toFloat().coerceIn(0f, 1f) else 1f
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.primary,
                        shadowElevation = 3.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "AGORA",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.7f),
                                letterSpacing = 1.5.sp
                            )
                            Text(
                                passoAtual?.texto ?: "",
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White
                            )
                            if (passoAtual != null && passoAtual.fimM > progresso + 0.5) {
                                Text(
                                    "Faltam ${Math.round(passoAtual.fimM - progresso)} m neste passo",
                                    color = Color.White.copy(alpha = 0.9f)
                                )
                            }
                            Text(
                                "Restam ${Math.round(estado.restanteM)} m no total",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.85f)
                            )
                            if (recalcularSozinho && estado.modo == Modo.PASSOS) {
                                val local = estado.localSensores
                                val sensoresTexto = when {
                                    !temBussola -> "Sem bússola neste celular: só os passos."
                                    local == null -> "Sensores: comece a andar."
                                    else -> "Sensores: $local" +
                                            if (viewModel.sensores.temBarometro) " · barômetro" else " · sem barômetro"
                                }
                                Text(
                                    sensoresTexto,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.White.copy(alpha = 0.75f)
                                )
                                estado.estimativaWifi?.let { pelaRede ->
                                    Text(
                                        "Wi-Fi: ${grafo.descreverLocal(pelaRede)} (${grafo.nomeAndar(pelaRede.andar)})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.75f)
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.25f))
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(fracao)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(Color.White)
                                )
                            }
                        }
                    }
                }

                if (estado.passos.isNotEmpty()) {
                    CartaoSecao(titulo = "Passo a passo") {
                        estado.passos.forEachIndexed { i, p ->
                            val atual = navegando && p == passoAtual
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .background(
                                        if (atual) MaterialTheme.colorScheme.primaryContainer
                                        else Color.Transparent
                                    )
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .background(
                                            if (atual) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.surfaceVariant,
                                            CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "${i + 1}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (atual) Color.White
                                        else MaterialTheme.colorScheme.primary
                                    )
                                }
                                Text(
                                    p.texto,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (atual) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(top = 3.dp)
                                )
                            }
                        }
                    }
                }
            }

            // ---------- Mapa ----------
            CartaoSecao(titulo = grafo.nomeAndar(estado.andarVisivel)) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    grafo.andares.forEach { a ->
                        ChipOpcao(a.nome, a.id == estado.andarVisivel) {
                            viewModel.mostrarAndar(a.id)
                        }
                    }
                }

                if (corrigindo) {
                    Text(
                        "Toque no mapa onde você está (salas, portas ou escadas).",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else if (!navegando) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Tocar no mapa define:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        ChipOpcao("Partida", escolhendo == Escolha.PARTIDA) {
                            escolhendo = Escolha.PARTIDA
                        }
                        ChipOpcao("Chegada", escolhendo == Escolha.CHEGADA) {
                            escolhendo = Escolha.CHEGADA
                        }
                    }
                }

                MapaAndar(
                    grafo = grafo,
                    rota = r,
                    andarId = estado.andarVisivel,
                    posicao = if (navegando) estado.posicao else null,
                    seguir = navegando && !corrigindo,
                    origemSel = estado.origem,
                    destinoSel = estado.destino,
                    rumoGraus = if (navegando) rumoMapa else null,
                    debug = estado.config.debug,
                    opcoesDebug = opcoesDebug,
                    aoToque = when {
                        corrigindo -> { no: No -> viewModel.estouEm(no) }
                        navegando -> null
                        else -> tratarToque
                    },
                    tiposTocaveis = if (corrigindo) TOCAVEIS_CORRECAO else TOCAVEIS_NORMAL
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ItemLegenda(CorPartida, "Partida")
                    ItemLegenda(CorDestino, "Destino")
                    ItemLegenda(CorVoce, "Você")
                }
                Text(
                    "Use dois dedos para dar zoom e um dedo para mover o mapa. " +
                            "Para rolar a página, deslize fora do mapa.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            TextButton(onClick = {
                viewModel.pausar()
                telaColeta = true
            }) {
                Text("Coleta de Wi-Fi (equipe) · ${baseWifi.pontos.size} pontos medidos")
            }

            Spacer(Modifier.navigationBarsPadding())
        }
    }
}

// ---------------------------------------------------------------------------
// Componentes visuais
// ---------------------------------------------------------------------------

@Composable
private fun CabecalhoApp() {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(Verde900, CorPrincipal, Verde600)
                )
            )
    ) {
        Column(
            Modifier
                .statusBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                "SIGA-CT",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.7f),
                letterSpacing = 2.sp
            )
            Text(
                "Mapa do CT - UFSM",
                color = Color.White,
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                "Encontre salas e laboratórios e siga o caminho",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun CartaoSecao(
    titulo: String,
    conteudo: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                titulo,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            conteudo()
        }
    }
}

@Composable
private fun OpcaoComSwitch(
    texto: String,
    marcado: Boolean,
    modifier: Modifier = Modifier,
    aoMudar: (Boolean) -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (marcado) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        onClick = { aoMudar(!marcado) },
        modifier = modifier
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                texto,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = marcado,
                onCheckedChange = aoMudar,
                modifier = Modifier.scale(0.8f)
            )
        }
    }
}

@Composable
private fun ChipOpcao(texto: String, selecionado: Boolean, aoClicar: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = if (selecionado) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surface,
        border = if (selecionado) null
        else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        onClick = aoClicar
    ) {
        Text(
            texto,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge,
            color = if (selecionado) Color.White else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun BotaoPrincipal(texto: String, aoClicar: () -> Unit) {
    Button(
        onClick = aoClicar,
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Text(texto, maxLines = 1)
    }
}

@Composable
private fun BotaoSecundario(texto: String, aoClicar: () -> Unit) {
    OutlinedButton(
        onClick = aoClicar,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(texto, maxLines = 1)
    }
}

@Composable
private fun CheckboxDebug(
    rotulo: String,
    marcado: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable { onCheckedChange(!marcado) }
            .padding(end = 8.dp)
    ) {
        Checkbox(checked = marcado, onCheckedChange = onCheckedChange)
        Text(
            rotulo,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun ItemLegenda(cor: Color, texto: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Box(
            Modifier
                .size(10.dp)
                .background(cor, CircleShape)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            texto,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun SeletorDeLocal(
    rotulo: String,
    grafo: Grafo,
    selecionado: No?,
    corMarcador: Color = CorPrincipal,
    aoSelecionar: (No?) -> Unit
) {
    var texto by remember { mutableStateOf("") }
    val sugestoes =
        if (selecionado == null && texto.isNotBlank()) grafo.buscarLocais(texto, 6) else emptyList()

    LaunchedEffect(selecionado) {
        if (selecionado != null) texto = selecionado.rotulo
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = texto,
            onValueChange = {
                texto = it
                aoSelecionar(null)
            },
            label = { Text(rotulo) },
            placeholder = { Text("Número, sala ou laboratório...") },
            leadingIcon = {
                Box(
                    Modifier
                        .size(12.dp)
                        .background(corMarcador, CircleShape)
                )
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = MaterialTheme.colorScheme.primary,
                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                focusedContainerColor = MaterialTheme.colorScheme.surface,
                unfocusedContainerColor = MaterialTheme.colorScheme.surface
            ),
            modifier = Modifier.fillMaxWidth()
        )
        if (selecionado == null && texto.isNotBlank() && sugestoes.isEmpty()) {
            Text(
                "Nenhum ambiente encontrado. Confira o número ou o nome.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }
        if (sugestoes.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                shadowElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    sugestoes.forEachIndexed { i, no ->
                        val icone = if (no.rotulo.contains("LAB", ignoreCase = true)) "🔬" else "📍"
                        if (i > 0) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    texto = no.rotulo
                                    aoSelecionar(no)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(icone, fontSize = 16.sp)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    no.rotulo,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    grafo.nomeAndar(no.andar),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MapaAndar(
    grafo: Grafo,
    rota: Rota?,
    andarId: String,
    posicao: Posicao?,
    seguir: Boolean,
    origemSel: No?,
    destinoSel: No?,
    /** Para onde o celular aponta, no sistema do mapa (graus; 0 = direita da planta, 90 = para baixo). */
    rumoGraus: Float? = null,
    debug: Boolean = false,
    opcoesDebug: OpcoesDebug = OpcoesDebug(),
    aoToque: ((No) -> Unit)?,
    /** Tipos de ponto que dá para tocar (quando a pessoa saiu da rota entram portas e escadas). */
    tiposTocaveis: Set<String> = TOCAVEIS_NORMAL,
    /** Pontos desenhados com cor própria e que também podem ser tocados (coleta de Wi-Fi). */
    marcados: Map<String, Color> = emptyMap()
) {
    val contexto = LocalContext.current
    val densidade = LocalDensity.current.density
    // Planta do andar (mezaninos usam a do andar de baixo); sem planta, desenha os corredores do grafo.
    val infoPlanta = remember(andarId) { plantaDoAndar(grafo, andarId) }
    val planta = remember(infoPlanta) { infoPlanta?.let { carregarPlanta(contexto, it) } }
    val usaPlanta = infoPlanta != null && planta != null

    var escalaPxPorM by remember(infoPlanta) { mutableFloatStateOf(infoPlanta?.escalaPxPorM ?: 1f) }
    var x0Px by remember(infoPlanta) { mutableFloatStateOf(infoPlanta?.x0Px ?: 0f) }
    var y0Px by remember(infoPlanta) { mutableFloatStateOf(infoPlanta?.y0Px ?: 0f) }

    var s by remember { mutableFloatStateOf(1f) }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    var tamanho by remember { mutableStateOf(IntSize.Zero) }
    var ultimoToqueMundo by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val aoToqueAtual by rememberUpdatedState(aoToque)

    val nosDoAndar = remember(andarId) { grafo.nos.values.filter { it.andar == andarId } }
    if (nosDoAndar.isEmpty()) return

    val arestasDoAndar = remember(andarId) {
        grafo.arestas.filter {
            grafo.nos[it.de]?.andar == andarId && grafo.nos[it.para]?.andar == andarId
        }
    }

    val idsMarcados = marcados.keys
    val selecionaveis = remember(andarId, tiposTocaveis, idsMarcados) {
        nosDoAndar.filter { it.tipo in tiposTocaveis || it.id in idsMarcados }
    }

    val limites = remember(andarId, usaPlanta, escalaPxPorM, x0Px, y0Px) {
        val p = infoPlanta
        if (usaPlanta && p != null) {
            doubleArrayOf(
                (-x0Px / escalaPxPorM).toDouble(),
                (-y0Px / escalaPxPorM).toDouble(),
                ((p.larguraPx - x0Px) / escalaPxPorM).toDouble(),
                ((p.alturaPx - y0Px) / escalaPxPorM).toDouble()
            )
        } else {
            doubleArrayOf(
                nosDoAndar.minOf { it.x } - 2,
                nosDoAndar.minOf { it.y } - 2,
                nosDoAndar.maxOf { it.x } + 2,
                nosDoAndar.maxOf { it.y } + 2
            )
        }
    }
    val minX = limites[0]
    val minY = limites[1]
    val maxX = limites[2]
    val maxY = limites[3]

    fun ajustar() {
        if (tamanho.width == 0 || tamanho.height == 0) return
        val largM = (maxX - minX).toFloat()
        val altM = (maxY - minY).toFloat()
        val novo = minOf(tamanho.width / largM, tamanho.height / altM) * 0.98f
        s = novo
        ox = (tamanho.width - largM * novo) / 2f
        oy = (tamanho.height - altM * novo) / 2f
    }

    fun centralizar(xm: Double, ym: Double, novoS: Float) {
        if (tamanho.width == 0 || tamanho.height == 0) return
        s = novoS
        ox = tamanho.width / 2f - ((xm - minX) * novoS).toFloat()
        oy = tamanho.height / 2f - ((ym - minY) * novoS).toFloat()
    }

    fun imprimirCalibracao() {
        // Linha pronta para colar em PLANTAS (Planta.kt)
        android.util.Log.d(
            "CalibracaoPlanta",
            "${infoPlanta?.arquivo} (${infoPlanta?.andar}): escala = ${"%.2f".format(escalaPxPorM)}f, " +
                    "x0 = ${"%.1f".format(x0Px)}f, " +
                    "y0 = ${"%.1f".format(y0Px)}f"
        )
    }

    LaunchedEffect(andarId, rota, tamanho) {
        if (!seguir) {
            val primeiro = rota?.caminho?.firstOrNull { it.andar == andarId }
            if (primeiro != null) {
                centralizar(primeiro.x, primeiro.y, 12f * densidade)
            } else {
                ajustar()
            }
        }
    }

    LaunchedEffect(posicao, seguir) {
        if (seguir && posicao != null && posicao.andar == andarId) {
            centralizar(posicao.x, posicao.y, maxOf(s, 8f * densidade))
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(360.dp)
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, Color(0xFFD5DEDB), RoundedCornerShape(16.dp))
                .background(Color(0xFFF2F2F2))
                .onSizeChanged { tamanho = it }
                .pointerInput(Unit) {
                    detectTransformGestures { centroide, pan, zoom, _ ->
                        val novoS = (s * zoom).coerceIn(2f, 60f * densidade)
                        val f = novoS / s
                        ox = centroide.x - (centroide.x - ox) * f + pan.x
                        oy = centroide.y - (centroide.y - oy) * f + pan.y
                        s = novoS
                    }
                }
                .pointerInput(andarId, minX, minY, s, ox, oy, selecionaveis) {
                    detectTapGestures { toque ->
                        val xm = minX + ((toque.x - ox) / s).toDouble()
                        val ym = minY + ((toque.y - oy) / s).toDouble()
                        ultimoToqueMundo = xm to ym
                        val maisPerto = selecionaveis.minByOrNull { hypot(it.x - xm, it.y - ym) }
                        if (maisPerto != null &&
                            hypot(maisPerto.x - xm, maisPerto.y - ym) <= RAIO_TOQUE_M
                        ) {
                            aoToqueAtual?.invoke(maisPerto)
                        }
                    }
                }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                fun ponto(n: No) = Offset(
                    ox + ((n.x - minX) * s).toFloat(),
                    oy + ((n.y - minY) * s).toFloat()
                )

                if (usaPlanta && planta != null) {
                    drawImage(
                        image = planta,
                        dstOffset = IntOffset(ox.roundToInt(), oy.roundToInt()),
                        dstSize = IntSize(
                            ((maxX - minX) * s).roundToInt(),
                            ((maxY - minY) * s).roundToInt()
                        ),
                        filterQuality = FilterQuality.Medium
                    )
                } else {
                    for (a in arestasDoAndar) {
                        val n1 = grafo.nos.getValue(a.de)
                        val n2 = grafo.nos.getValue(a.para)
                        drawLine(Color(0xFFBDBDBD), ponto(n1), ponto(n2), strokeWidth = 2.dp.toPx())
                    }
                }

                if (debug && opcoesDebug.grafo) {
                    for (a in arestasDoAndar) {
                        val n1 = grafo.nos.getValue(a.de)
                        val n2 = grafo.nos.getValue(a.para)
                        drawLine(Color(0x661565C0), ponto(n1), ponto(n2), strokeWidth = 1.5.dp.toPx())
                    }
                    for (n in nosDoAndar) {
                        drawCircle(Color(0x991565C0), 2.5.dp.toPx(), ponto(n))
                    }
                }

                if (debug && opcoesDebug.toque) {
                    ultimoToqueMundo?.let { (tx, ty) ->
                        val centroToque = Offset(
                            ox + ((tx - minX) * s).toFloat(),
                            oy + ((ty - minY) * s).toFloat()
                        )
                        drawCircle(
                            color = Color(0x3300838F),
                            radius = (RAIO_TOQUE_M * s).toFloat(),
                            center = centroToque
                        )
                    }
                }

                for (n in nosDoAndar) {
                    if (n.tipo == "stairs") {
                        drawCircle(Color(0xFFFB8C00), 4.5.dp.toPx(), ponto(n))
                    }
                }

                if (aoToque != null) {
                    val zoomAlto = s >= 10f * densidade
                    val raioPonto = if (zoomAlto) 4.5.dp.toPx() else 2.5.dp.toPx()
                    val corPonto = if (zoomAlto) Color(0xDD00838F) else Color(0x8800838F)
                    for (n in selecionaveis) {
                        if (n.id != origemSel?.id && n.id != destinoSel?.id) {
                            drawCircle(corPonto, raioPonto, ponto(n))
                        }
                    }
                }

                if (rota != null) {
                    val caminho = Path()
                    var continuando = false
                    for (i in 1 until rota.caminho.size) {
                        val a = rota.caminho[i - 1]
                        val b = rota.caminho[i]
                        if (a.andar == andarId && b.andar == andarId) {
                            if (!continuando) {
                                val pa = ponto(a)
                                caminho.moveTo(pa.x, pa.y)
                            }
                            val pb = ponto(b)
                            caminho.lineTo(pb.x, pb.y)
                            continuando = true
                        } else {
                            continuando = false
                        }
                    }
                    drawPath(
                        path = caminho,
                        color = Color.White,
                        style = Stroke(
                            width = 9.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                    drawPath(
                        path = caminho,
                        color = CorPartida,
                        style = Stroke(
                            width = 5.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                            pathEffect = PathEffect.dashPathEffect(
                                floatArrayOf(5.dp.toPx() * 4f, 5.dp.toPx() * 2.5f)
                            )
                        )
                    )
                }

                // Pontos marcados com cor própria (coleta de Wi-Fi)
                for ((id, cor) in marcados) {
                    val n = grafo.nos[id] ?: continue
                    if (n.andar != andarId) continue
                    drawCircle(Color.White, 7.dp.toPx(), ponto(n))
                    drawCircle(cor, 5.dp.toPx(), ponto(n))
                }

                if (origemSel != null && origemSel.andar == andarId) {
                    drawCircle(Color.White, 12.dp.toPx(), ponto(origemSel))
                    drawCircle(CorPartida, 9.dp.toPx(), ponto(origemSel))
                    drawCircle(Color.White, 3.dp.toPx(), ponto(origemSel))
                }
                if (destinoSel != null && destinoSel.andar == andarId) {
                    drawCircle(Color.White, 12.dp.toPx(), ponto(destinoSel))
                    drawCircle(CorDestino, 9.dp.toPx(), ponto(destinoSel))
                    drawCircle(Color.White, 3.dp.toPx(), ponto(destinoSel))
                }

                if (posicao != null && posicao.andar == andarId) {
                    val centro = Offset(
                        ox + ((posicao.x - minX) * s).toFloat(),
                        oy + ((posicao.y - minY) * s).toFloat()
                    )
                    if (rumoGraus != null) {
                        // Sistema do mapa: 0° aponta para a direita da tela, 90° para baixo.
                        val rad = Math.toRadians(rumoGraus.toDouble())
                        val dirX = cos(rad).toFloat()
                        val dirY = sin(rad).toFloat()
                        val perpX = -dirY
                        val perpY = dirX

                        val ponta = Offset(
                            centro.x + dirX * 18.dp.toPx(),
                            centro.y + dirY * 18.dp.toPx()
                        )
                        val baseEsq = Offset(
                            centro.x - dirX * 6.dp.toPx() + perpX * 8.dp.toPx(),
                            centro.y - dirY * 6.dp.toPx() + perpY * 8.dp.toPx()
                        )
                        val baseDir = Offset(
                            centro.x - dirX * 6.dp.toPx() - perpX * 8.dp.toPx(),
                            centro.y - dirY * 6.dp.toPx() - perpY * 8.dp.toPx()
                        )
                        val cone = Path().apply {
                            moveTo(ponta.x, ponta.y)
                            lineTo(baseEsq.x, baseEsq.y)
                            lineTo(baseDir.x, baseDir.y)
                            close()
                        }
                        drawPath(cone, color = CorVoce.copy(alpha = 0.75f))
                    }
                    drawCircle(Color.White, 12.dp.toPx(), centro)
                    drawCircle(CorVoce, 9.dp.toPx(), centro)
                }
            }

            if ((debug && opcoesDebug.rotulos) || s >= 14f * densidade) {
                selecionaveis.forEach { n ->
                    if (n.id != origemSel?.id && n.id != destinoSel?.id) {
                        val px = ox + ((n.x - minX) * s).toFloat()
                        val py = oy + ((n.y - minY) * s).toFloat()
                        if (px in -80f..(tamanho.width + 80f) && py in -40f..(tamanho.height + 40f)) {
                            Text(
                                text = n.numero ?: n.nome,
                                fontSize = 10.sp,
                                color = Color(0xFF222222),
                                maxLines = 1,
                                modifier = Modifier
                                    .offset {
                                        IntOffset(
                                            px.roundToInt() + 6.dp.roundToPx(),
                                            py.roundToInt() - 16.dp.roundToPx()
                                        )
                                    }
                                    .background(Color.White.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            }

            if (origemSel != null && origemSel.andar == andarId) {
                RotuloMarcador(
                    "${origemSel.numero ?: origemSel.nome} • Partida",
                    CorPartida,
                    Offset(
                        ox + ((origemSel.x - minX) * s).toFloat(),
                        oy + ((origemSel.y - minY) * s).toFloat()
                    )
                )
            }
            if (destinoSel != null && destinoSel.andar == andarId) {
                RotuloMarcador(
                    "${destinoSel.numero ?: destinoSel.nome} • Destino",
                    CorDestino,
                    Offset(
                        ox + ((destinoSel.x - minX) * s).toFloat(),
                        oy + ((destinoSel.y - minY) * s).toFloat()
                    )
                )
            }

            Surface(
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.95f),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(36.dp)
                    .clickable {
                        if (seguir && posicao != null && posicao.andar == andarId) {
                            centralizar(posicao.x, posicao.y, maxOf(s, 10f * densidade))
                        } else {
                            ajustar()
                        }
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = if (seguir && posicao != null && posicao.andar == andarId) "◎" else "⛶",
                        fontSize = 15.sp,
                        color = CorPrincipal
                    )
                }
            }
        }

        if (debug && opcoesDebug.calibrar && usaPlanta) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(
                    Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "Calibração planta: X0=${"%.1f".format(x0Px)} · Y0=${"%.1f".format(y0Px)} · Escala=${"%.2f".format(escalaPxPorM)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(onClick = { x0Px -= 5f; imprimirCalibracao() }) { Text("X0 -5") }
                        OutlinedButton(onClick = { x0Px += 5f; imprimirCalibracao() }) { Text("X0 +5") }
                        OutlinedButton(onClick = { y0Px -= 5f; imprimirCalibracao() }) { Text("Y0 -5") }
                        OutlinedButton(onClick = { y0Px += 5f; imprimirCalibracao() }) { Text("Y0 +5") }
                        OutlinedButton(onClick = { escalaPxPorM -= 0.2f; imprimirCalibracao() }) { Text("Esc -0.2") }
                        OutlinedButton(onClick = { escalaPxPorM += 0.2f; imprimirCalibracao() }) { Text("Esc +0.2") }
                        OutlinedButton(onClick = {
                            infoPlanta?.let {
                                escalaPxPorM = it.escalaPxPorM
                                x0Px = it.x0Px
                                y0Px = it.y0Px
                            }
                            imprimirCalibracao()
                        }) { Text("Reset") }
                    }
                }
            }
        }
    }
}

@Composable
private fun RotuloMarcador(texto: String, cor: Color, ponto: Offset) {
    Text(
        text = texto,
        color = cor,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .offset {
                IntOffset(
                    ponto.x.roundToInt() + 10.dp.roundToPx(),
                    ponto.y.roundToInt() - 34.dp.roundToPx()
                )
            }
            .background(Color.White.copy(alpha = 0.95f), RoundedCornerShape(6.dp))
            .border(1.dp, cor.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}