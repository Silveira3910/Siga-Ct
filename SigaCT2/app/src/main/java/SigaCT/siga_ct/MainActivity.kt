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
import kotlin.math.hypot
import kotlin.math.roundToInt

val CorPrincipal = Color(0xFF006B5B)
val CorPartida = Color(0xFF00865A)
val CorDestino = Color(0xFFD62828)
val CorVoce = Color(0xFFD81B60)
enum class Escolha { PARTIDA, CHEGADA }

/** Distância máxima entre pontos escolhidos */
const val RAIO_TOQUE_M = 5.0

/** Tipos de ponto que dá para tocar no mapa: normal e quando a pessoa saiu da rota. */
val TOCAVEIS_NORMAL = setOf("room", "exit")
val TOCAVEIS_CORRECAO = setOf("room", "exit", "door", "stairs")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val grafo = CarregadorGrafo.deAssets(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = CorPrincipal)) {
                Surface(Modifier.fillMaxSize()) { Tela(grafo) }
            }
        }
    }
}

@Composable
fun Tela(grafo: Grafo) {
    val contexto = LocalContext.current

    var origem by remember { mutableStateOf<No?>(null) }
    var destino by remember { mutableStateOf<No?>(null) }
    var evitarEscadas by remember { mutableStateOf(false) }
    var rota by remember { mutableStateOf<Rota?>(null) }
    var mensagem by remember { mutableStateOf<String?>(null) }
    var andar by remember { mutableStateOf(grafo.andares.first().id) }
    var escolhendo by remember { mutableStateOf(Escolha.PARTIDA) }

    //  quantos metros já foram "percorridos" na rota.
    var modo by remember { mutableStateOf(Modo.PARADO) }
    var progresso by remember { mutableStateOf(0.0) }

    // "Saí da rota": a navegação pausa até a pessoa dizer onde está; daí a rota é refeita.
    var corrigindo by remember { mutableStateOf(false) }
    var modoAntes by remember { mutableStateOf(Modo.PARADO) }

    // Wi-Fi: coleta das impressões e recálculo automático durante a navegação.
    val baseWifi = remember { BaseWifi.carregar(contexto) }
    var telaColeta by remember { mutableStateOf(false) }
    var recalcularSozinho by remember { mutableStateOf(false) }
    var estimativaWifi by remember { mutableStateOf<No?>(null) }
    var leiturasFora by remember { mutableStateOf(0) }

    // Rastreamento pelos sensores (passos + bússola + barômetro), sem precisar de coleta.
    val sensores = remember { EstadoSensores() }
    var rastreador by remember { mutableStateOf<Rastreador?>(null) }
    var passosFora by remember { mutableStateOf(0) }
    var localSensores by remember { mutableStateOf<String?>(null) }

    val r = rota
    val listaPassos = remember(r) { if (r != null) grafo.gerarPassos(r) else emptyList() }
    val posicao = r?.posicaoEm(progresso)
    val passoAtual = listaPassos.lastOrNull { it.inicioM <= progresso + 1e-6 }
    val navegando = r != null && (modo != Modo.PARADO || progresso > 0.0 || corrigindo)

    val sensorDisponivel = remember {
        val sm = contexto.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
    }
    val temBussola = remember {
        val sm = contexto.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null
    }


    fun limparRota() {
        rota = null
        progresso = 0.0
        modo = Modo.PARADO
        mensagem = null
        corrigindo = false
        rastreador = null
    }

    fun definirOrigem(no: No?) {
        origem = no
        limparRota()
    }

    fun definirDestino(no: No?) {
        destino = no
        limparRota()
    }

    val tratarToque: (No) -> Unit = { no ->
        if (escolhendo == Escolha.PARTIDA) {
            definirOrigem(no)
            if (destino == null) escolhendo = Escolha.CHEGADA
        } else {
            definirDestino(no)
        }
    }

    // Refaz a rota a partir de onde a pessoa está, mantendo o mesmo destino.
    // Retorna false se não achou caminho.
    fun recalcularDe(no: No): Boolean {
        val d = destino ?: return false
        val partida = grafo.pontoPerto(no)
        val nova = grafo.rota(partida.id, d.id, evitarEscadas)
        corrigindo = false
        if (nova == null) {
            mensagem = if (evitarEscadas) {
                "Não há caminho sem escadas a partir daí."
            } else {
                "Não encontrei um caminho a partir daí."
            }
            modo = modoAntes
            return false
        }
        // Ponto do corredor aparece como "Corredor, perto da porta 215" no campo "De".
        origem = if (partida.tipo == "corridor") {
            val texto = grafo.descreverLocal(partida)
            partida.copy(nome = texto, rotulo = texto)
        } else {
            partida
        }
        rota = nova
        progresso = 0.0
        mensagem = null
        andar = partida.andar
        modo = modoAntes
        return true
    }

    val tocarOndeEstou: (No) -> Unit = { no -> recalcularDe(no) }

    val pedirLocalizacao = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        recalcularSozinho = true
        if (!temPermissaoWifi(contexto)) {
            mensagem = "Sem a localização o Wi-Fi fica de fora, mas os sensores continuam funcionando."
        }
    }

    // Sem barômetro: quando o rastreador chega na escada em que a rota troca de andar,
    // assume que a pessoa subiu/desceu como a rota manda.
    fun seguirEscadaDaRota(rr: Rota, rs: Rastreador) {
        val c = rr.caminho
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

    // Um passo com o rastreador ligado: anda no mapa e vê se a pessoa saiu da rota.
    fun passoComSensores(rr: Rota, rs: Rastreador, rumo: Double) {
        if (sensores.temBarometro) {
            val andarPeloAr = sensores.andarAtual(grafo) ?: return // entre andares: está na escada
            if (andarPeloAr != rs.andar) rs.trocarAndar(andarPeloAr)
        } else if (!rs.naEscada) {
            seguirEscadaDaRota(rr, rs)
        }
        rs.passo(rumo)

        val pos = rs.posicao()
        val espalhamento = rs.espalhamento()
        localSensores = "${grafo.descreverLocal(rs.estimativa())} (±${Math.round(espalhamento)} m)"
        if (espalhamento >= ESPALHAMENTO_CONFIAVEL_M) return
        if (rs.desvioFirme()) salvarDesvio(contexto, rs.desvioMedio())

        if (rr.distanciaAte(pos) > LIMITE_FORA_DA_ROTA_SENSORES_M) {
            passosFora++
            if (passosFora >= PASSOS_FORA_PARA_RECALCULAR) {
                passosFora = 0
                modoAntes = Modo.PASSOS
                if (recalcularDe(rs.estimativa())) mensagem = "Você saiu do caminho. Rota recalculada."
            }
        } else {
            passosFora = 0
            rr.metrosAte(pos)?.let { progresso = minOf(rr.distanciaM, it) }
        }
    }

    // Liga o rastreador junto com a navegação por passos (e desliga quando ela para).
    LaunchedEffect(modo, recalcularSozinho) {
        val rr = rota
        if (modo == Modo.PASSOS && recalcularSozinho && rr != null) {
            if (rastreador == null) {
                val p = rr.posicaoEm(progresso)
                val inicio = grafo.nos.values
                    .filter { andarBase(it.andar) == andarBase(p.andar) }
                    .minBy { hypot(it.x - p.x, it.y - p.y) }
                rastreador = Rastreador(grafo, inicio, desvioSalvo(contexto))
                sensores.zerarAltura(grafo.andares.firstOrNull { it.id == andarBase(inicio.andar) }?.z ?: 0.0)
                passosFora = 0
            }
        } else {
            rastreador = null
            localSensores = null
        }
    }

    val pedirPermissao = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { concedida ->
        modo = Modo.PASSOS
        if (!concedida) {
            mensagem = "Sem a permissão de atividade física o celular não conta os passos. " +
                    "Use o botão \"+5 passos (teste)\"."
        }
    }

    fun iniciarPassos() {
        val total = r?.distanciaM ?: return
        if (progresso >= total) progresso = 0.0
        val precisaPermissao = Build.VERSION.SDK_INT >= 29 && sensorDisponivel &&
                ContextCompat.checkSelfPermission(
                    contexto, Manifest.permission.ACTIVITY_RECOGNITION
                ) != PackageManager.PERMISSION_GRANTED
        if (precisaPermissao) {
            pedirPermissao.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        } else {
            if (!sensorDisponivel) {
                mensagem = "Este aparelho não tem sensor de passos. Use o botão \"+5 passos (teste)\"."
            }
            modo = Modo.PASSOS
        }
    }

    // Simulação: avança a posição pela rota na velocidade configurada.
    LaunchedEffect(modo, rota) {
        val rr = rota
        if (modo == Modo.SIMULACAO && rr != null) {
            val total = rr.distanciaM
            var anterior = withFrameMillis { it }
            while (progresso < total) {
                val agora = withFrameMillis { it }
                progresso = minOf(
                    total,
                    progresso + (agora - anterior) / 1000.0 * VELOCIDADE_SIMULACAO_M_S
                )
                anterior = agora
            }
            modo = Modo.PARADO
        }
    }

    // Quando o contador de passos chega ao fim da rota, para sozinho.
    LaunchedEffect(progresso, modo) {
        val rr = rota
        if (modo == Modo.PASSOS && rr != null && progresso >= rr.distanciaM) {
            modo = Modo.PARADO
        }
    }

    // Troca o andar do mapa automaticamente enquanto navega.
    LaunchedEffect(posicao?.andar, modo) {
        if (modo != Modo.PARADO) posicao?.andar?.let { andar = it }
    }

    // Sensor de passos (só escuta enquanto o modo PASSOS estiver ativo).
    // Com o rastreador ligado, cada passo anda no mapa na direção da bússola; senão, só avança na rota.
    if (modo == Modo.PASSOS) {
        ContadorDePassos {
            val rr = rota
            val rs = rastreador
            val rumo = sensores.rumo
            if (rr != null && rs != null && rumo != null) {
                passoComSensores(rr, rs, rumo)
            } else {
                val total = rota?.distanciaM ?: 0.0
                progresso = minOf(total, progresso + COMPRIMENTO_PASSO_M)
            }
        }
    }

    // Bússola e barômetro (só enquanto o rastreador estiver ligado).
    if (modo == Modo.PASSOS && recalcularSozinho) {
        LeitorSensores(sensores)
    }

    // Recálculo automático: compara o Wi-Fi com a coleta para ver onde a pessoa está.
    // Fora da rota em 2 leituras seguidas -> refaz a rota dali. Na rota -> corrige os passos.
    if (modo == Modo.PASSOS && recalcularSozinho && baseWifi.temDados) {
        LeitorWifi { leitura ->
            val no = baseWifi.localizar(grafo, leitura) ?: return@LeitorWifi
            estimativaWifi = no
            // Com o rastreador ligado, o Wi-Fi só corrige a posição dele quando discorda muito.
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
                return@LeitorWifi
            }
            val rr = rota ?: return@LeitorWifi
            if (rr.distanciaAte(no) > LIMITE_FORA_DA_ROTA_M) {
                leiturasFora++
                if (leiturasFora >= 2) {
                    leiturasFora = 0
                    modoAntes = Modo.PASSOS
                    if (recalcularDe(no)) mensagem = "Você saiu do caminho. Rota recalculada."
                }
            } else {
                leiturasFora = 0
                val m = rr.metrosAte(no)
                if (m != null && m - progresso > ADIANTAR_PROGRESSO_M) {
                    progresso = minOf(rr.distanciaM, m)
                }
            }
        }
    }

    if (telaColeta) {
        TelaColeta(grafo, baseWifi, aoVoltar = { telaColeta = false })
        return
    }

    Column(Modifier.fillMaxSize()) {
        // Cabeçalho no estilo do projeto Flutter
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

            SeletorDeLocal("De (onde você está)", grafo, origem) { definirOrigem(it) }
            SeletorDeLocal("Para (sala procurada)", grafo, destino) { definirDestino(it) }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = evitarEscadas, onCheckedChange = { evitarEscadas = it })
                Spacer(Modifier.width(8.dp))
                Text("Evitar escadas")
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = recalcularSozinho, onCheckedChange = { ligar ->
                    if (ligar && baseWifi.temDados && !temPermissaoWifi(contexto)) {
                        pedirLocalizacao.launch(PERMISSOES_WIFI)
                    } else {
                        recalcularSozinho = ligar
                    }
                })
                Spacer(Modifier.width(8.dp))
                Text("Recalcular sozinho")
            }
            if (recalcularSozinho) {
                Text(
                    "Usa os passos, a bússola e o barômetro do celular" +
                            (if (baseWifi.temDados) ", mais o Wi-Fi da coleta." else ".") +
                            " Segure o celular na frente do corpo, apontando para onde você anda.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.Gray
                )
                if (baseWifi.temDados && !localizacaoLigada(contexto)) {
                    Text(
                        "Ligue a localização do celular para o app conseguir ler o Wi-Fi.",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Button(
                enabled = origem != null && destino != null,
                onClick = {
                    val o = origem
                    val d = destino
                    if (o != null && d != null) {
                        val nova = grafo.rota(o.id, d.id, evitarEscadas)
                        rota = nova
                        progresso = 0.0
                        modo = Modo.PARADO
                        mensagem = when {
                            nova != null -> null
                            evitarEscadas -> "Não há caminho sem escadas até esse destino."
                            else -> "Não encontrei um caminho."
                        }
                        if (nova != null) andar = nova.caminho.first().andar
                    }
                }
            ) { Text("Traçar rota") }

            mensagem?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (r != null) {
                val metros = r.distanciaM
                val minutos = maxOf(1L, Math.round(metros / 70.0))
                Text(
                    "${Math.round(metros)} m · ~$minutos min",
                    style = MaterialTheme.typography.titleSmall
                )

                if (corrigindo) {
                    // Saiu da rota: pergunta onde a pessoa está
                    Card(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "Onde você está agora?",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "Digite o número da porta mais perto de você " +
                                        "ou toque no mapa onde você está.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                            SeletorDeLocal("Estou perto de", grafo, null) { no ->
                                if (no != null) recalcularDe(no)
                            }
                            OutlinedButton(onClick = {
                                corrigindo = false
                                modo = modoAntes
                            }) { Text("Cancelar") }
                        }
                    }
                } else {
                    // Controles da navegação ao vivo
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (modo == Modo.PARADO) {
                            Button(onClick = {
                                if (progresso >= r.distanciaM) progresso = 0.0
                                modo = Modo.SIMULACAO
                            }) { Text("▶ Simular caminhada") }
                            OutlinedButton(onClick = { iniciarPassos() }) {
                                Text("Usar passos do celular")
                            }
                        } else {
                            Button(onClick = { modo = Modo.PARADO }) { Text("Pausar") }
                            if (modo == Modo.PASSOS) {
                                OutlinedButton(onClick = {
                                    progresso = minOf(r.distanciaM, progresso + 5 * COMPRIMENTO_PASSO_M)
                                }) { Text("+5 passos (teste)") }
                            }
                        }
                        if (navegando) {
                            OutlinedButton(onClick = {
                                modoAntes = modo
                                modo = Modo.PARADO
                                corrigindo = true
                            }) { Text("Saí da rota") }
                        }
                        if (progresso > 0.0) {
                            OutlinedButton(onClick = {
                                progresso = 0.0
                                modo = Modo.PARADO
                            }) { Text("Reiniciar") }
                        }
                    }
                }

                // Cartão do passo atual
                if (navegando && !corrigindo) {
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
                            Text("Restam ${Math.round(total - progresso)} m no total")
                            if (recalcularSozinho && modo == Modo.PASSOS) {
                                val sensoresTexto = when {
                                    !temBussola -> "Sem bússola neste celular: só os passos."
                                    localSensores == null -> "Sensores: comece a andar."
                                    else -> "Sensores: $localSensores" +
                                            if (sensores.temBarometro) " · barômetro" else " · sem barômetro"
                                }
                                Text(sensoresTexto, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                            }
                            val estimativa = estimativaWifi
                            if (recalcularSozinho && modo == Modo.PASSOS && estimativa != null) {
                                Text(
                                    "Wi-Fi: ${grafo.descreverLocal(estimativa)} " +
                                            "(${grafo.nomeAndar(estimativa.andar)})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.Gray
                                )
                            }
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

                // Lista completa dos passos (o atual em negrito durante a navegação)
                listaPassos.forEachIndexed { i, p ->
                    Text(
                        "${i + 1}. ${p.texto}",
                        fontWeight = if (navegando && p == passoAtual) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }

            // Seletor de andar
            Text(
                grafo.nomeAndar(andar),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                grafo.andares.forEach { a ->
                    if (a.id == andar) {
                        Button(onClick = { andar = a.id }) { Text(a.nome, maxLines = 1) }
                    } else {
                        OutlinedButton(onClick = { andar = a.id }) { Text(a.nome, maxLines = 1) }
                    }
                }
            }

            // Escolha de pontos tocando no mapa
            if (corrigindo) {
                Text(
                    "Toque no mapa onde você está (salas, portas ou escadas).",
                    fontWeight = FontWeight.SemiBold
                )
            } else if (!navegando) {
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
                andarId = andar,
                posicao = if (navegando) posicao else null,
                seguir = navegando && !corrigindo,
                origemSel = origem,
                destinoSel = destino,
                aoToque = when {
                    corrigindo -> tocarOndeEstou
                    navegando -> null
                    else -> tratarToque
                },
                tiposTocaveis = if (corrigindo) TOCAVEIS_CORRECAO else TOCAVEIS_NORMAL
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

            TextButton(onClick = {
                limparRota()
                telaColeta = true
            }) {
                Text("Coleta de Wi-Fi (equipe) · ${baseWifi.pontos.size} pontos medidos")
            }
        }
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

    // Quando o ponto é escolhido pelo mapa, o campo de texto acompanha.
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

/**
 * Mapa de um andar, com zoom (pinça) e arrastar.
 * - Usa a planta do andar como fundo (mezaninos usam a do andar de baixo); sem planta,
 *   desenha os corredores do grafo.
 * - Sem navegação: mostra os pontos tocáveis (salas e entradas) e centraliza no início da rota.
 * - Durante a navegação: acompanha o marcador de posição.
 * - [tiposTocaveis]: tipos de ponto que podem ser tocados (quando a pessoa saiu da rota entram
 *   portas e escadas). Os pontos de [marcados] também podem, e são desenhados com a cor dada
 *   (usado na coleta de Wi-Fi).
 *
 * Transformação mundo -> tela: tela = origem + (metros - minimo) * s   (s em pixels por metro).
 */
@Composable
fun MapaAndar(
    grafo: Grafo,
    rota: Rota?,
    andarId: String,
    posicao: Posicao?,
    seguir: Boolean,
    origemSel: No?,
    destinoSel: No?,
    aoToque: ((No) -> Unit)?,
    tiposTocaveis: Set<String> = TOCAVEIS_NORMAL,
    marcados: Map<String, Color> = emptyMap()
) {
    val contexto = LocalContext.current
    val densidade = LocalDensity.current.density
    val infoPlanta = remember(andarId) { plantaDoAndar(grafo, andarId) }
    val planta = remember(infoPlanta) { infoPlanta?.let { carregarPlanta(contexto, it) } }
    val usaPlanta = infoPlanta != null && planta != null

    // Estado da "câmera" do mapa
    var s by remember { mutableStateOf(1f) }
    var ox by remember { mutableStateOf(0f) }
    var oy by remember { mutableStateOf(0f) }
    var tamanho by remember { mutableStateOf(IntSize.Zero) }
    val aoToqueAtual by rememberUpdatedState(aoToque)

    val nosDoAndar = remember(andarId) { grafo.nos.values.filter { it.andar == andarId } }
    if (nosDoAndar.isEmpty()) return

    val arestasDoAndar = remember(andarId) {
        grafo.arestas.filter {
            grafo.nos[it.de]?.andar == andarId && grafo.nos[it.para]?.andar == andarId
        }
    }

    // Pontos que o usuário pode escolher (normalmente salas e entradas/saídas).
    val idsMarcados = marcados.keys
    val selecionaveis = remember(andarId, tiposTocaveis, idsMarcados) {
        nosDoAndar.filter { it.tipo in tiposTocaveis || it.id in idsMarcados }
    }

    // Limites do mapa em metros: [minX, minY, maxX, maxY]
    val limites = remember(andarId, usaPlanta) {
        val p = infoPlanta
        if (usaPlanta && p != null) {
            doubleArrayOf(
                (-p.x0Px / p.escalaPxPorM).toDouble(),
                (-p.y0Px / p.escalaPxPorM).toDouble(),
                ((p.larguraPx - p.x0Px) / p.escalaPxPorM).toDouble(),
                ((p.alturaPx - p.y0Px) / p.escalaPxPorM).toDouble()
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

    // Fora da navegação: centraliza no início da rota neste andar (ou mostra o andar inteiro).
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

    // Durante a navegação: mantém o marcador no centro da tela.
    LaunchedEffect(posicao, seguir) {
        if (seguir && posicao != null && posicao.andar == andarId) {
            centralizar(posicao.x, posicao.y, maxOf(s, 8f * densidade))
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(320.dp)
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
            .pointerInput(andarId, selecionaveis) {
                detectTapGestures { toque ->
                    // Converte o toque (pixels) para metros no mapa do prédio.
                    val xm = minX + ((toque.x - ox) / s).toDouble()
                    val ym = minY + ((toque.y - oy) / s).toDouble()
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

            // Planta de fundo (a imagem ocupa exatamente os limites do mapa)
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
                // Sem planta: corredores, portas e conexões do andar
                for (a in arestasDoAndar) {
                    val n1 = grafo.nos.getValue(a.de)
                    val n2 = grafo.nos.getValue(a.para)
                    drawLine(Color(0xFFBDBDBD), ponto(n1), ponto(n2), strokeWidth = 2.dp.toPx())
                }
            }

            // Escadas
            for (n in nosDoAndar) {
                if (n.tipo == "stairs") drawCircle(Color(0xFFFB8C00), 5.dp.toPx(), ponto(n))
            }

            // Pontos tocáveis (salas e entradas)
            if (aoToque != null) {
                for (n in selecionaveis) {
                    drawCircle(Color(0xCC00838F), 4.dp.toPx(), ponto(n))
                }
            }

            // Pontos marcados com cor própria (coleta de Wi-Fi)
            for ((id, cor) in marcados) {
                val n = grafo.nos[id] ?: continue
                if (n.andar != andarId) continue
                drawCircle(Color.White, 7.dp.toPx(), ponto(n))
                drawCircle(cor, 5.dp.toPx(), ponto(n))
            }

            // Rota tracejada (com contorno branco para aparecer sobre a planta)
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

            // Partida (verde) e chegada (vermelho) escolhidas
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

            // Marcador da posição atual (navegação ao vivo)
            if (posicao != null && posicao.andar == andarId) {
                val centro = Offset(
                    ox + ((posicao.x - minX) * s).toFloat(),
                    oy + ((posicao.y - minY) * s).toFloat()
                )
                drawCircle(Color.White, 12.dp.toPx(), centro)
                drawCircle(CorVoce, 9.dp.toPx(), centro)
            }
        }

        // Rótulos dos marcadores ("205 • Partida")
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