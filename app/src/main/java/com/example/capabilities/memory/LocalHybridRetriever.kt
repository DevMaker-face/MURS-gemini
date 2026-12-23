package com.example.capabilities.memory

import java.text.Normalizer
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Interfaz opcional para proveedores de embeddings locales en dispositivo (p. ej. MiniLM / E5
 * cuantizado descargable bajo demanda) o embeddings cacheados en segundo plano.
 *
 * Mientras no haya un proveedor conectado, el sistema opera con 0 MB extra y < 2 ms usando
 * BM25 + n-gramas de caracteres + expansión de sinónimos en español.
 */
interface LocalEmbeddingProvider {
    val providerId: String
    val dimension: Int
    fun isReady(): Boolean
    fun embed(text: String): FloatArray?
}

/**
 * Caché LRU acotada de vectores en RAM para evitar recomputar embeddings en cada turno
 * y garantizar un techo estricto de memoria.
 */
class BoundedVectorCache(private val maxEntries: Int = 512) {
    private val lock = Any()
    private val map = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean =
            size > maxEntries.coerceAtLeast(16)
    }

    fun get(key: String): FloatArray? = synchronized(lock) { map[key] }

    fun put(key: String, vector: FloatArray) {
        if (vector.isEmpty()) return
        synchronized(lock) {
            map[key] = vector
        }
    }

    fun clear() = synchronized(lock) { map.clear() }

    fun size(): Int = synchronized(lock) { map.size }
}

/** Resultado rankeado del recuperador híbrido local. */
data class RankedItem<T>(
    val item: T,
    val score: Double,
    val lexicalScore: Double,
    val semanticScore: Double = 0.0,
)

/**
 * Motor de recuperación híbrida ultraligero (0 MB APK, < 2 ms por consulta, 100 % offline):
 * - Normaliza español (acentos, puntuación, stopwords cortas).
 * - Combina BM25 de palabras + solapamiento de trigramas/cuatrigramas de caracteres
 *   (tolera errores de tipeo, plurales y conjugaciones) + sinónimos cortos curados.
 * - Admite opcionalmente un [LocalEmbeddingProvider] para fusionar similitud coseno
 *   con el ranking léxico mediante Reciprocal Rank Fusion (RRF).
 */
object LocalHybridRetriever {

    private const val BM25_K1 = 1.2
    private const val BM25_B = 0.75
    private const val RRF_K = 60.0

    @Volatile
    var embeddingProvider: LocalEmbeddingProvider? = null

    private val vectorCache = BoundedVectorCache(maxEntries = 512)

    private val DIACRITICS_REGEX = Regex("[\\u0300-\\u036f]")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    private val STOPWORDS = setOf(
        "el", "la", "los", "las", "un", "una", "unos", "unas",
        "de", "del", "al", "a", "en", "por", "para", "con", "sin", "sobre",
        "y", "o", "u", "que", "es", "son", "fue", "era", "ser", "esta", "este",
        "esto", "ese", "esa", "eso", "mi", "tu", "su", "mis", "tus", "sus",
        "me", "te", "se", "nos", "le", "les", "lo", "no", "si", "ya", "mas",
        "muy", "como", "pero", "hay", "que", "cual", "quien", "cuando", "donde",
        "todo", "toda", "todos", "todas", "otro", "otra", "aqui", "alli", "ahi",
        "hola", "hey", "ok", "vale", "porfa", "favor", "puedes", "quiero", "dime",
    )

    private val SYNONYM_CLUSTERS: List<Set<String>> = listOf(
        setOf("plata", "dinero", "presupuesto", "gasto", "gastos", "pago", "pagos", "costo", "precio", "sueldo", "factura", "boleta"),
        setOf("trabajo", "chamba", "empleo", "pega", "oficina", "jefe", "supervisor", "cliente", "proyecto", "laboral"),
        setOf("mensaje", "mensajes", "whatsapp", "wsp", "wasap", "wpp", "chat", "telegram", "notificacion", "notificaciones", "aviso", "avisos", "dm", "sms"),
        setOf("correo", "correos", "mail", "email", "gmail", "outlook", "bandeja", "borrador"),
        setOf("musica", "cancion", "tema", "video", "youtube", "audio", "playlist", "lofi", "reproducir", "escuchar"),
        setOf("documento", "documentos", "pdf", "docx", "word", "informe", "reporte", "carta", "contrato", "redacta", "redaccion"),
        setOf("presentacion", "presentaciones", "diapositiva", "diapositivas", "slides", "ppt", "pptx", "exponer"),
        setOf("codigo", "script", "programa", "programar", "bug", "error", "debug", "depura", "python", "javascript", "node", "kotlin", "linux", "ssh", "termux", "bash"),
        setOf("busca", "buscar", "investiga", "investigar", "averigua", "noticias", "internet", "web", "google", "fuentes"),
        setOf("tarea", "tareas", "pendiente", "pendientes", "recordatorio", "agenda", "plan", "meta"),
        setOf("recuerda", "recordar", "memoria", "apunta", "anota", "guarda", "preferencia", "gusto"),
        setOf("auto", "carro", "coche", "vehiculo"),
        setOf("casa", "hogar", "depto", "departamento"),
        setOf("amigo", "amiga", "familia", "pareja", "mama", "papa", "hermano", "hermana", "contacto"),
        setOf("avatar", "cuerpo", "pose", "poses", "gesto", "expresion", "rostro", "brazos", "manos"),
        setOf("enjambre", "swarm", "par", "pares", "tablon", "circulo", "networking", "remoto"),
        setOf("bateria", "volumen", "brillo", "linterna", "pantalla", "captura", "manos", "ajustes", "lento", "calienta"),
    )

    private val SYNONYM_LOOKUP: Map<String, Set<String>> by lazy {
        val map = HashMap<String, Set<String>>()
        for (cluster in SYNONYM_CLUSTERS) {
            for (term in cluster) {
                map[term] = cluster
            }
        }
        map
    }

    fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(DIACRITICS_REGEX, "")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun tokenize(raw: String, includeSynonyms: Boolean = false): List<String> {
        val norm = normalize(raw)
        if (norm.isEmpty()) return emptyList()
        val base = norm.split(' ')
            .filter { it.length >= 2 && it !in STOPWORDS }
        if (!includeSynonyms || base.isEmpty()) return base
        val expanded = LinkedHashSet<String>(base.size * 2)
        for (tok in base) {
            expanded.add(tok)
            SYNONYM_LOOKUP[tok]?.let { cluster ->
                expanded.addAll(cluster)
            }
        }
        return expanded.toList()
    }

    fun charNgrams(raw: String, n: Int = 3): Set<String> {
        val norm = normalize(raw).replace(" ", "_")
        if (norm.length < n) return if (norm.isNotEmpty()) setOf(norm) else emptySet()
        val out = HashSet<String>(norm.length)
        for (i in 0..norm.length - n) {
            out.add(norm.substring(i, i + n))
        }
        return out
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-12) dot / denom else 0.0
    }

    /**
     * Rankea [items] respecto a [query] usando BM25 + solapamiento de trigramas.
     * Si hay un [embeddingProvider] listo, fusiona la similitud coseno con RRF.
     */
    fun <T> rank(
        query: String,
        items: List<T>,
        textOf: (T) -> String,
        limit: Int = items.size,
        minScore: Double = 0.15,
        keyOf: ((T) -> String)? = null,
    ): List<RankedItem<T>> {
        if (items.isEmpty() || limit <= 0) return emptyList()
        val qTokensExact = tokenize(query, includeSynonyms = false)
        if (qTokensExact.isEmpty()) return emptyList()
        val qTokensExpanded = tokenize(query, includeSynonyms = true)
        val qNgrams = charNgrams(qTokensExact.joinToString(" "), n = 3)

        val docs = items.map { textOf(it) }
        val docTokens = docs.map { tokenize(it, includeSynonyms = false) }
        val avgDocLen = docTokens.map { it.size }.average().takeIf { it > 0.0 } ?: 1.0
        val totalDocs = items.size.toDouble()

        val docFreq = HashMap<String, Int>()
        for (tokens in docTokens) {
            val seen = HashSet<String>(tokens.size)
            for (t in tokens) {
                if (seen.add(t)) {
                    docFreq[t] = (docFreq[t] ?: 0) + 1
                }
            }
        }

        val querySetExact = qTokensExact.toSet()
        val synonymBonusTerms = qTokensExpanded.filterNot { it in querySetExact }.toSet()

        val lexicalScores = DoubleArray(items.size)
        for (i in items.indices) {
            val tokens = docTokens[i]
            if (tokens.isEmpty()) continue
            val tf = HashMap<String, Int>(tokens.size)
            for (t in tokens) tf[t] = (tf[t] ?: 0) + 1
            val dl = tokens.size.toDouble()

            var bm25 = 0.0
            for (qt in querySetExact) {
                val freq = tf[qt]?.toDouble() ?: 0.0
                if (freq <= 0.0) continue
                val df = (docFreq[qt] ?: 0).toDouble()
                val idf = ln(1.0 + (totalDocs - df + 0.5) / (df + 0.5))
                val num = freq * (BM25_K1 + 1.0)
                val den = freq + BM25_K1 * (1.0 - BM25_B + BM25_B * (dl / avgDocLen))
                bm25 += idf * (num / den)
            }

            // Sinónimos aportan señal suave para no opacar coincidencias exactas.
            var synHits = 0
            for (st in synonymBonusTerms) {
                if ((tf[st] ?: 0) > 0) synHits++
            }
            val synScore = (synHits * 0.45).coerceAtMost(1.35)

            // Trigramas de caracteres para tolerar typos, plurales y conjugaciones.
            val dNgrams = charNgrams(tokens.joinToString(" "), n = 3)
            val ngramScore = if (qNgrams.isNotEmpty() && dNgrams.isNotEmpty()) {
                var shared = 0
                for (ng in qNgrams) if (ng in dNgrams) shared++
                (shared.toDouble() / qNgrams.size.toDouble()) * 1.15
            } else 0.0

            lexicalScores[i] = bm25 + synScore + ngramScore
        }

        // Capa opcional de embeddings (solo si un proveedor fue registrado y está listo).
        val provider = embeddingProvider?.takeIf { it.isReady() }
        val semanticScores = if (provider != null) {
            computeSemanticScores(provider, query, docs, items, keyOf)
        } else {
            null
        }

        val combined: List<RankedItem<T>> = if (semanticScores == null) {
            items.indices.map { i ->
                RankedItem(
                    item = items[i],
                    score = lexicalScores[i],
                    lexicalScore = lexicalScores[i],
                )
            }
        } else {
            // Fusión Reciprocal Rank Fusion (RRF) entre ranking léxico y ranking semántico.
            val lexOrder = items.indices.sortedByDescending { lexicalScores[it] }
            val semOrder = items.indices.sortedByDescending { semanticScores[it] }
            val lexRank = IntArray(items.size)
            val semRank = IntArray(items.size)
            lexOrder.forEachIndexed { r, idx -> lexRank[idx] = r + 1 }
            semOrder.forEachIndexed { r, idx -> semRank[idx] = r + 1 }

            items.indices.map { i ->
                val hasSignal = lexicalScores[i] >= minScore || semanticScores[i] >= 0.35
                val rrf = if (hasSignal) {
                    (1.0 / (RRF_K + lexRank[i])) + (1.0 / (RRF_K + semRank[i]))
                } else 0.0
                RankedItem(
                    item = items[i],
                    score = rrf * 100.0 + lexicalScores[i] * 0.15 + semanticScores[i] * 0.35,
                    lexicalScore = lexicalScores[i],
                    semanticScore = semanticScores[i],
                )
            }
        }

        return combined
            .filter {
                if (semanticScores == null) it.lexicalScore >= minScore
                else (it.lexicalScore >= minScore || it.semanticScore >= 0.35)
            }
            .sortedByDescending { it.score }
            .take(limit)
    }

    /**
     * Atajo directo: devuelve hasta [limit] elementos relevantes; si ninguno supera [minScore]
     * y [fallbackRecentCount] > 0, incluye los últimos elementos recientes como contexto mínimo.
     */
    fun <T> retrieveRelevant(
        query: String,
        items: List<T>,
        textOf: (T) -> String,
        limit: Int,
        minScore: Double = 0.25,
        fallbackRecentCount: Int = 0,
        keyOf: ((T) -> String)? = null,
    ): List<T> {
        if (items.isEmpty() || limit <= 0) return emptyList()
        val ranked = rank(query, items, textOf, limit = limit, minScore = minScore, keyOf = keyOf)
        if (ranked.isNotEmpty()) return ranked.map { it.item }
        return if (fallbackRecentCount > 0) items.takeLast(fallbackRecentCount.coerceAtMost(limit)) else emptyList()
    }

    fun clearVectorCache() = vectorCache.clear()

    private fun <T> computeSemanticScores(
        provider: LocalEmbeddingProvider,
        query: String,
        docs: List<String>,
        items: List<T>,
        keyOf: ((T) -> String)?,
    ): DoubleArray? {
        val qVec = cachedEmbed(provider, "q:${provider.providerId}:${query.hashCode()}", query) ?: return null
        val out = DoubleArray(docs.size)
        for (i in docs.indices) {
            val rawKey = keyOf?.invoke(items[i]) ?: docs[i].hashCode().toString()
            val dVec = cachedEmbed(provider, "d:${provider.providerId}:$rawKey", docs[i]) ?: continue
            out[i] = cosineSimilarity(qVec, dVec).coerceIn(0.0, 1.0)
        }
        return out
    }

    private fun cachedEmbed(provider: LocalEmbeddingProvider, key: String, text: String): FloatArray? {
        vectorCache.get(key)?.let { return it }
        val vec = runCatching { provider.embed(text.take(512)) }.getOrNull() ?: return null
        if (vec.isNotEmpty()) vectorCache.put(key, vec)
        return vec
    }
}
