package SigaCT.siga_ct

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.hypot

val CorMedido = Color(0xFF2E7D32)
val CorFaltando = Color(0xFF9E9E9E)
val CorTeste = Color(0xFF1565C0)

/**
 * Coleta das impressões digitais de Wi-Fi.
 * A pessoa vai de ponto em ponto do corredor, fica parada e toca em "Medir". Cada medição já fica
 * salva no celular (ver BaseWifi), então dá para parar e continuar depois.
 */
@Composable
fun TelaColeta(grafo: Grafo, base: BaseWifi, aoVoltar: () -> Unit) {
    val contexto = LocalContext.current
    val escopo = rememberCoroutineScope()
    val pontos = remember { grafo.pontosDeColeta() }
    val andaresComPontos = remember { grafo.andares.filter { a -> pontos.any { it.andar == a.id } } }

    var medidos by remember { mutableStateOf(base.pontos.keys.toSet()) }
    var pulados by remember { mutableStateOf(setOf<String>()) }
    var andar by remember {
        mutableStateOf(andaresComPontos.firstOrNull { it.id == "P2" }?.id ?: andaresComPontos.first().id)
    }
    var atual by remember { mutableStateOf<No?>(null) }
    var medindo by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var teste by remember { mutableStateOf<No?>(null) }
    var permitido by remember { mutableStateOf(temPermissaoWifi(contexto)) }

    val pedirLocalizacao = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permitido = temPermissaoWifi(contexto) }

    val exportar = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            contexto.contentResolver.openOutputStream(uri)?.use { it.write(base.paraJson().toByteArray()) }
            status = "Coleta exportada (${base.pontos.size} pontos)."
        }
    }

    val importar = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            status = try {
                val texto = contexto.contentResolver.openInputStream(uri)!!
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                "Importados ${base.importar(texto)} pontos."
            } catch (e: Exception) {
                "Não consegui ler esse arquivo."
            }
            medidos = base.pontos.keys.toSet()
        }
    }

    // Próximo ponto: o que falta medir mais perto de onde a pessoa está, no mesmo andar.
    fun proximo(de: No?): No? {
        val doAndar = pontos.filter { it.andar == andar && it.id !in medidos && it.id != de?.id }
        val faltando = doAndar.filter { it.id !in pulados }.ifEmpty { doAndar }
        if (de == null) return faltando.minByOrNull { it.x }
        return faltando.minByOrNull { hypot(it.x - de.x, it.y - de.y) }
    }

    LaunchedEffect(andar) {
        if (atual?.andar != andar) atual = proximo(null)
    }

    fun medir() {
        val p = atual ?: return
        medindo = true
        teste = null
        escopo.launch {
            val redes = medirPonto(contexto) { i, n, limitado ->
                status = "Lendo $i de $LEITURAS_POR_PONTO... ($n redes)" +
                        if (limitado) {
                            "\nO Android está segurando as buscas: desligue a \"Limitação de busca " +
                                    "de Wi-Fi\" nas opções do desenvolvedor."
                        } else ""
            }
            medindo = false
            if (redes.size < 3) {
                status = "Quase nenhuma rede encontrada (${redes.size}). Confira se o Wi-Fi e a " +
                        "localização estão ligados e meça de novo."
            } else {
                base.salvar(Impressao(p.id, LEITURAS_POR_PONTO, redes))
                medidos = base.pontos.keys.toSet()
                status = "Salvo: ${grafo.descreverLocal(p)} (${redes.size} redes)."
                atual = proximo(p)
            }
        }
    }

    fun testar() {
        medindo = true
        escopo.launch {
            val e = escanearWifi(contexto)
            medindo = false
            val no = base.localizar(grafo, e.redes)
            teste = no
            status = if (no == null) {
                "Não consegui me localizar (${e.redes.size} redes)."
            } else {
                "Você parece estar em: ${grafo.descreverLocal(no)} (${grafo.nomeAndar(no.andar)})"
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(CorPrincipal)
                .statusBarsPadding()
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Coleta de Wi-Fi",
                color = Color.White,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = aoVoltar) { Text("Voltar", color = Color.White) }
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
                "Em cada ponto: fique parado com o celular na frente do peito, como se estivesse " +
                        "usando o app, e toque em Medir.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray
            )

            if (!permitido) {
                Button(onClick = { pedirLocalizacao.launch(PERMISSOES_WIFI) }) {
                    Text("Permitir localização (para ler o Wi-Fi)")
                }
            } else if (!localizacaoLigada(contexto)) {
                Text(
                    "Ligue a localização do celular: sem ela o Android não mostra as redes.",
                    color = MaterialTheme.colorScheme.error
                )
            }

            val doAndar = pontos.filter { it.andar == andar }
            Text(
                "${grafo.nomeAndar(andar)}: ${doAndar.count { it.id in medidos }} de ${doAndar.size} pontos" +
                        "  ·  prédio: ${pontos.count { it.id in medidos }} de ${pontos.size}",
                style = MaterialTheme.typography.titleSmall
            )

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                andaresComPontos.forEach { a ->
                    if (a.id == andar) {
                        Button(onClick = { andar = a.id }) { Text(a.nome, maxLines = 1) }
                    } else {
                        OutlinedButton(onClick = { andar = a.id }) { Text(a.nome, maxLines = 1) }
                    }
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val p = atual
                    if (p == null) {
                        Text(
                            "Todos os pontos deste andar foram medidos.",
                            style = MaterialTheme.typography.titleMedium
                        )
                    } else {
                        Text("Fique em:", style = MaterialTheme.typography.bodySmall)
                        Text(
                            grafo.descreverLocal(p),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        if (p.id in medidos) {
                            Text(
                                "Já medido. Medir de novo substitui.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.Gray
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !medindo && permitido, onClick = { medir() }) {
                                Text(if (medindo) "Medindo..." else "Medir")
                            }
                            OutlinedButton(enabled = !medindo, onClick = {
                                pulados = pulados + p.id
                                atual = proximo(p)
                            }) { Text("Pular") }
                        }
                    }
                    status?.let { Text(it) }
                }
            }

            Text("Toque num ponto do mapa para escolher outro.", style = MaterialTheme.typography.bodySmall)

            val marcados = buildMap<String, Color> {
                for (n in doAndar) put(n.id, if (n.id in medidos) CorMedido else CorFaltando)
                teste?.let { put(it.id, CorTeste) }
            }
            MapaAndar(
                grafo = grafo,
                rota = null,
                andarId = andar,
                posicao = atual?.let { Posicao(it.x, it.y, it.andar) },
                seguir = true,
                origemSel = null,
                destinoSel = null,
                aoToque = { no -> if (!medindo) atual = no },
                tiposTocaveis = emptySet(),
                marcados = marcados
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ItemLegenda(CorVoce, "Medir aqui")
                ItemLegenda(CorMedido, "Medido")
                ItemLegenda(CorFaltando, "Falta")
                ItemLegenda(CorTeste, "Teste")
            }

            OutlinedButton(enabled = !medindo && permitido && base.temDados, onClick = { testar() }) {
                Text("Testar: onde estou?")
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = base.temDados, onClick = { exportar.launch(BaseWifi.ARQUIVO) }) {
                    Text("Exportar coleta")
                }
                OutlinedButton(onClick = { importar.launch(arrayOf("application/json", "text/plain", "*/*")) }) {
                    Text("Importar")
                }
            }
        }
    }
}
