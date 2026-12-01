package SigaCT.siga_ct

import android.content.Context
import org.json.JSONObject

/**
 * Lê o grafo do prédio a partir de um ou mais JSON em app/src/main/assets/.
 *
 * Funciona com o arquivo completo OU com os arquivos separados por andar:
 *  - lê "edges" e também "connections" (onde os arquivos por andar guardam as escadas entre andares);
 *  - junta nós, andares e arestas de todos os arquivos;
 *  - ignora arestas repetidas (a mesma escada aparece em dois arquivos);
 *  - descarta arestas que apontam para um nó que não foi carregado.
 */
object CarregadorGrafo {

    const val ARQUIVO_PADRAO = "predio07_completo.json"

    /** Arquivos separados por andar, caso queira usar eles em vez do completo. */
    val ARQUIVOS_POR_ANDAR = listOf(
        "predio07_terreo.json",
        "predio07_2pavimento.json",
        "predio07_3pavimento.json",
        "predio07_4pavimento.json"
    )

    fun deAssets(context: Context, arquivos: List<String> = listOf(ARQUIVO_PADRAO)): Grafo {
        val textos = arquivos.map { nome ->
            context.assets.open(nome).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        return deTextos(textos)
    }

    fun deTexto(texto: String): Grafo = deTextos(listOf(texto))

    fun deTextos(textos: List<String>): Grafo {
        require(textos.isNotEmpty()) { "Nenhum arquivo de mapa informado." }
        val raizes = textos.map { JSONObject(it) }

        val andares = LinkedHashMap<String, Andar>()
        val nos = HashMap<String, No>()
        val chavesVistas = HashSet<String>()
        val arestasLidas = ArrayList<Aresta>()

        for (raiz in raizes) {
            val arrAndares = raiz.getJSONArray("floors")
            for (i in 0 until arrAndares.length()) {
                val o = arrAndares.getJSONObject(i)
                val andar = Andar(
                    id = o.getString("id"),
                    nome = o.getString("name"),
                    z = o.getDouble("z"),
                    pai = o.textoOuNulo("parent")
                )
                if (!andares.containsKey(andar.id)) andares[andar.id] = andar
            }

            val arrNos = raiz.getJSONArray("nodes")
            for (i in 0 until arrNos.length()) {
                val o = arrNos.getJSONObject(i)
                val no = No(
                    id = o.getString("id"),
                    andar = o.getString("floor"),
                    tipo = o.getString("type"),
                    nome = o.getString("name"),
                    numero = o.textoOuNulo("number"),
                    rotulo = o.getString("label"),
                    x = o.getDouble("x"),
                    y = o.getDouble("y"),
                    z = o.getDouble("z"),
                    nota = o.textoOuNulo("note")
                )
                if (!nos.containsKey(no.id)) nos[no.id] = no
            }

            for (campo in listOf("edges", "connections")) {
                val arr = raiz.optJSONArray(campo) ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val tipo = o.getString("type")
                    val aresta = Aresta(
                        de = o.getString("from"),
                        para = o.getString("to"),
                        peso = o.getDouble("weight"),
                        tipo = tipo,
                        escada = tipo == "stairs" || (o.has("stairs") && o.getBoolean("stairs"))
                    )
                    // O grafo não é direcionado: A-B e B-A são a mesma aresta.
                    val chave = if (aresta.de < aresta.para) {
                        "${aresta.de}|${aresta.para}"
                    } else {
                        "${aresta.para}|${aresta.de}"
                    }
                    if (chavesVistas.add(chave)) arestasLidas.add(aresta)
                }
            }
        }

        val arestas = arestasLidas.filter { nos.containsKey(it.de) && nos.containsKey(it.para) }

        return Grafo(
            predio = raizes.first().getJSONObject("building").getString("name"),
            andares = andares.values.sortedBy { it.z },
            nos = nos,
            arestas = arestas
        )
    }

    private fun JSONObject.textoOuNulo(chave: String): String? =
        if (has(chave) && !isNull(chave)) getString(chave) else null
}