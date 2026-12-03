package SigaCT.siga_ct
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val grafo = CarregadorGrafo.deAssets(this)
        val viewModel = ViewModelProvider(
            this,
            NavegacaoViewModelFabrica(grafo, PreferenciasVazias)
        )[NavegacaoViewModel::class.java]

        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = CorPrincipal)) {
                Surface(Modifier.fillMaxSize()) { Tela(viewModel) }
            }
        }
    }
}

private fun diferencaAngularGraus(a: Float, b: Float): Float {
    val diff = ((a - b + 540f) % 360f) - 180f
    return abs(diff)
}

/** Direção em graus (0 = Norte/+Y tela, 90 = Leste/+X tela) do segmento da rota. */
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
            // No plano do mapa: +X = Leste (90°), +Y = Sul/baixo (180°)
            val ang = Math.toDegrees(atan2(dx, dy)).toFloat()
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
    var autoRecalcularDesvio by remember { mutableStateOf(false) }
    var passosForaRumo by remember { mutableIntStateOf(0) }

    val r = estado.rota
    val progresso = estado.progressoM
    val passoAtual = estado.passoAtual
    val navegando = estado.navegando

    val sensorDisponivel = remember {
        val sm = contexto.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
    }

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
        viewModel.registrarPasso()
        val rotaAtual = viewModel.estado.value.rota ?: return
        val progAtual = viewModel.estado.value.progressoM
        val rumoAtual = azimuteGraus
        val rumoEsperado = rumoSegmentoAtualGraus(rotaAtual, progAtual)

        if (rumoAtual != null && rumoEsperado != null) {
            val delta = diferencaAngularGraus(rumoAtual, rumoEsperado)
            if (delta > 105f) {
                passosForaRumo += 1
                if (passosForaRumo >= 3) {
                    passosForaRumo = 0
                    if (autoRecalcularDesvio) {
                        viewModel.recalcularDaPosicaoAtual("Desvio detectado: rota recalculada")
                    } else {
                        viewModel.mostrarMensagem(
                            "Direção diferente da rota (${delta.roundToInt()}°). Toque em \"Recalcular daqui\" se virou errado."
                        )
                    }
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

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(CorPrincipal)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Text(
                "Mapa do CT - UFSM",
                color = Color.White,
                style = MaterialTheme.typography.titleLarge
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Encontre um ambiente",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            SeletorDeLocal("De (onde você está)", grafo, estado.origem) {
                viewModel.definirOrigem(it)
            }
            SeletorDeLocal("Para (sala procurada)", grafo, estado.destino) {
                viewModel.definirDestino(it)
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = estado.config.evitarEscadas,
                        onCheckedChange = { viewModel.definirEvitarEscadas(it) }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Evitar escadas")
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = estado.config.debug,
                        onCheckedChange = { viewModel.definirDebug(it) }
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Debug")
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

            estado.aviso?.let { avisoTexto ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            avisoTexto,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { viewModel.limparAviso() }) {
                            Text("OK")
                        }
                    }
                }
            }

            estado.mensagem?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }

            if (r != null) {
                val metros = r.distanciaM
                val minutos = maxOf(1L, Math.round(metros / 70.0))
                Text(
                    "${Math.round(metros)} m · ~$minutos min",
                    style = MaterialTheme.typography.titleSmall
                )

                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (estado.modo == Modo.PARADO) {
                        Button(onClick = { viewModel.iniciarSimulacao() }) {
                            Text("▶ Simular caminhada")
                        }
                        OutlinedButton(onClick = { iniciarPassos() }) {
                            Text("Usar passos do celular")
                        }
                    } else {
                        Button(onClick = { viewModel.pausar() }) { Text("Pausar") }
                        if (estado.modo == Modo.PASSOS) {
                            OutlinedButton(onClick = { aoDetectarPasso() }) {
                                Text("+1 passo")
                            }
                            OutlinedButton(onClick = { viewModel.registrarPassos(5) }) {
                                Text("+5 passos")
                            }
                        }
                    }
                    if (navegando) {
                        OutlinedButton(
                            onClick = {
                                passosForaRumo = 0
                                viewModel.mostrarMensagem(null)
                                viewModel.recalcularDaPosicaoAtual("Rota recalculada da posição atual")
                            }
                        ) {
                            Text("Recalcular daqui")
                        }
                    }
                    if (progresso > 0.0 || navegando) {
                        OutlinedButton(onClick = { viewModel.reiniciar() }) {
                            Text("Reiniciar")
                        }
                    }
                }

                if (navegando) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = autoRecalcularDesvio,
                            onCheckedChange = { autoRecalcularDesvio = it }
                        )
                        Text("Auto-recalcular se desviar na bússola", fontSize = 13.sp)
                    }
                }

                if (navegando) {
                    val total = r.distanciaM
                    val fracao = if (total > 0) (progresso / total).toFloat().coerceIn(0f, 1f) else 1f
                    Card(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                passoAtual?.texto ?: "",
                                style = MaterialTheme.typography.titleLarge
                            )
                            if (passoAtual != null && passoAtual.fimM > progresso + 0.5) {
                                Text("Faltam ${Math.round(passoAtual.fimM - progresso)} m neste passo")
                            }
                            Text("Restam ${Math.round(estado.restanteM)} m no total")
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .background(Color(0xFFE0E0E0))
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(fracao)
                                        .fillMaxHeight()
                                        .background(CorPartida)
                                )
                            }
                        }
                    }
                }

                estado.passos.forEachIndexed { i, p ->
                    Text(
                        "${i + 1}. ${p.texto}",
                        fontWeight = if (navegando && p == passoAtual) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }

            Text(
                grafo.nomeAndar(estado.andarVisivel),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                grafo.andares.forEach { a ->
                    if (a.id == estado.andarVisivel) {
                        Button(onClick = { viewModel.mostrarAndar(a.id) }) {
                            Text(a.nome, maxLines = 1)
                        }
                    } else {
                        OutlinedButton(onClick = { viewModel.mostrarAndar(a.id) }) {
                            Text(a.nome, maxLines = 1)
                        }
                    }
                }
            }

            if (!navegando) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Tocar no mapa define:")
                    if (escolhendo == Escolha.PARTIDA) {
                        Button(onClick = { escolhendo = Escolha.PARTIDA }) { Text("Partida") }
                        OutlinedButton(onClick = { escolhendo = Escolha.CHEGADA }) { Text("Chegada") }
                    } else {
                        OutlinedButton(onClick = { escolhendo = Escolha.PARTIDA }) { Text("Partida") }
                        Button(onClick = { escolhendo = Escolha.CHEGADA }) { Text("Chegada") }
                    }
                }
            }

            MapaAndar(
                grafo = grafo,
                rota = r,
                andarId = estado.andarVisivel,
                posicao = if (navegando) estado.posicao else null,
                seguir = navegando,
                origemSel = estado.origem,
                destinoSel = estado.destino,
                azimuteGraus = if (navegando) azimuteGraus else null,
                debug = estado.config.debug,
                opcoesDebug = opcoesDebug,
                aoToque = if (navegando) null else tratarToque
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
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
                color = Color.Gray
            )
        }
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
        modifier = Modifier.clickable { onCheckedChange(!marcado) }
    ) {
        Checkbox(checked = marcado, onCheckedChange = onCheckedChange)
        Text(rotulo, fontSize = 13.sp)
    }
}

@Composable
fun ItemLegenda(cor: Color, texto: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(12.dp)
                .background(cor, CircleShape)
        )
        Spacer(Modifier.width(6.dp))
        Text(texto, fontSize = 12.sp)
    }
}

@Composable
fun SeletorDeLocal(
    rotulo: String,
    grafo: Grafo,
    selecionado: No?,
    aoSelecionar: (No?) -> Unit
) {
    var texto by remember { mutableStateOf("") }
    val sugestoes =
        if (selecionado == null && texto.isNotBlank()) grafo.buscarLocais(texto, 6) else emptyList()

    LaunchedEffect(selecionado) {
        if (selecionado != null) texto = selecionado.rotulo
    }

    Column {
        OutlinedTextField(
            value = texto,
            onValueChange = {
                texto = it
                aoSelecionar(null)
            },
            label = { Text(rotulo) },
            placeholder = { Text("Número, sala ou laboratório...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (selecionado == null && texto.isNotBlank() && sugestoes.isEmpty()) {
            Text(
                "Nenhum ambiente encontrado. Confira o número ou o nome.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                modifier = Modifier.padding(8.dp)
            )
        }
        sugestoes.forEach { no ->
            val icone = if (no.rotulo.contains("LAB", ignoreCase = true)) "🔬" else "📍"
            Text(
                text = "$icone  ${no.rotulo}  ·  ${grafo.nomeAndar(no.andar)}",
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        texto = no.rotulo
                        aoSelecionar(no)
                    }
                    .padding(12.dp)
            )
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
    azimuteGraus: Float? = null,
    debug: Boolean = false,
    opcoesDebug: OpcoesDebug = OpcoesDebug(),
    aoToque: ((No) -> Unit)?
) {
    val contexto = LocalContext.current
    val densidade = LocalDensity.current.density
    val planta = remember { carregarPlanta(contexto) }
    val usaPlanta = planta != null && andarId == PLANTA_ANDAR

    var escalaPxPorM by remember { mutableFloatStateOf(PLANTA_ESCALA_PX_POR_M) }
    var x0Px by remember { mutableFloatStateOf(PLANTA_X0_PX) }
    var y0Px by remember { mutableFloatStateOf(PLANTA_Y0_PX) }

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

    val selecionaveis = remember(andarId) {
        nosDoAndar.filter { it.tipo == "room" || it.tipo == "exit" }
    }

    val limites = remember(andarId, usaPlanta, escalaPxPorM, x0Px, y0Px) {
        if (usaPlanta) {
            doubleArrayOf(
                (-x0Px / escalaPxPorM).toDouble(),
                (-y0Px / escalaPxPorM).toDouble(),
                ((PLANTA_LARGURA_PX - x0Px) / escalaPxPorM).toDouble(),
                ((PLANTA_ALTURA_PX - y0Px) / escalaPxPorM).toDouble()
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
        android.util.Log.d(
            "CalibracaoPlanta",
            "PLANTA_ESCALA_PX_POR_M = ${"%.2f".format(escalaPxPorM)}f, " +
                    "PLANTA_X0_PX = ${"%.1f".format(x0Px)}f, " +
                    "PLANTA_Y0_PX = ${"%.1f".format(y0Px)}f"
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
                .height(340.dp)
                .clipToBounds()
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
                .pointerInput(andarId, minX, minY, s, ox, oy) {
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
                    if (azimuteGraus != null) {
                        val rad = Math.toRadians(azimuteGraus.toDouble())
                        val dirX = sin(rad).toFloat()
                        val dirY = (-cos(rad)).toFloat()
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
                                    .background(Color.White.copy(alpha = 0.8f))
                                    .padding(horizontal = 3.dp, vertical = 1.dp)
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
                color = Color.White.copy(alpha = 0.92f),
                tonalElevation = 2.dp,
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
            Card(Modifier.fillMaxWidth()) {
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
                            escalaPxPorM = PLANTA_ESCALA_PX_POR_M
                            x0Px = PLANTA_X0_PX
                            y0Px = PLANTA_Y0_PX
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
            .background(Color.White.copy(alpha = 0.9f))
            .padding(horizontal = 4.dp, vertical = 1.dp)
    )
}