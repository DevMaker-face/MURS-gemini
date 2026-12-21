package com.example.capabilities.context

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
data class LearnedPlace(
    val id: String,
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val neighborhood: String = "",
    val city: String = "",
    val region: String = "",
    val country: String = "",
    val countryCode: String = "",
    val visitCount: Int = 1,
    val typicalHours: List<Int> = emptyList(),
    val lastVisitedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class PlaceVisit(
    val placeId: String,
    val placeLabel: String,
    val city: String = "",
    val country: String = "",
    val countryCode: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val localDate: String = "",
    val localHour: Int = 0,
    val dayOfWeek: String = "",
)

@Serializable
private data class ContextPlacesFile(
    val places: List<LearnedPlace> = emptyList(),
    val visits: List<PlaceVisit> = emptyList(),
)

data class TimeAndPlaceSnapshot(
    val formattedDateTime: String = "",
    val dateIso: String = "",
    val year: Int = 2026,
    val dayOfWeek: String = "",
    val timeHm: String = "",
    val timezone: String = "",
    val localeTag: String = "",
    val hasLocationPermission: Boolean = false,
    val gpsAvailable: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val street: String = "",
    val neighborhood: String = "",
    val city: String = "",
    val region: String = "",
    val country: String = "",
    val countryCode: String = "",
    val currencyCode: String = "USD",
    val currencySymbol: String = "$",
    val currentPlaceId: String? = null,
    val currentPlaceLabel: String = "",
    val locationStatusNote: String = "Sin lectura GPS aún",
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    fun shortPlaceLabel(): String {
        if (currentPlaceLabel.isNotBlank()) return currentPlaceLabel
        val parts = listOf(neighborhood, city, country).filter { it.isNotBlank() }
        return if (parts.isNotEmpty()) parts.joinToString(", ") else country.ifBlank { "Ubicación desconocida" }
    }
}

/**
 * Núcleo de conciencia temporal y espacial REAL (solo primer plano, sin coordenadas falsas).
 * Mantiene fecha, hora, día, año, zona horaria, país, moneda derivada y lugares aprendidos.
 */
class ContextAwarenessHub(
    private val context: Context? = null,
    storageDir: File = File(context?.filesDir ?: File(System.getProperty("java.io.tmpdir"), "mur_ctx"), "data"),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val storageFile = File(storageDir.apply { mkdirs() }, "context_places.json")
    private val lock = Any()
    private val idCounter = AtomicInteger(0)

    private val _places = MutableStateFlow<List<LearnedPlace>>(emptyList())
    val places: StateFlow<List<LearnedPlace>> = _places.asStateFlow()

    private val _visits = MutableStateFlow<List<PlaceVisit>>(emptyList())
    val visits: StateFlow<List<PlaceVisit>> = _visits.asStateFlow()

    private val _snapshot = MutableStateFlow(buildTemporalBase())
    val snapshot: StateFlow<TimeAndPlaceSnapshot> = _snapshot.asStateFlow()

    init {
        loadFromDisk()
        _snapshot.value = buildTemporalBase(
            hasPermission = hasLocationPermission(),
            note = if (hasLocationPermission()) "Permiso concedido; esperando lectura GPS." else "Ubicación desactivada o sin permiso.",
        )
    }

    fun hasLocationPermission(): Boolean {
        val ctx = context ?: return false
        val coarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return coarse || fine
    }

    suspend fun refreshLocation(forceActiveFix: Boolean = false): TimeAndPlaceSnapshot = withContext(Dispatchers.IO) {
        val ctx = context
        val hasPerm = hasLocationPermission()
        if (ctx == null || !hasPerm) {
            val base = buildTemporalBase(
                hasPermission = hasPerm,
                note = "Sin permiso de ubicación en primer plano. Solo fecha, hora y región del sistema.",
            )
            _snapshot.value = base
            return@withContext base
        }

        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm == null) {
            val base = buildTemporalBase(
                hasPermission = true,
                note = "El dispositivo no expone servicio de ubicación.",
            )
            _snapshot.value = base
            return@withContext base
        }

        val bestLast = readBestLastKnownLocation(lm)
        val freshLocation = if (forceActiveFix || bestLast == null || isStale(bestLast)) {
            requestSingleLocationFix(lm) ?: bestLast
        } else {
            bestLast
        }

        if (freshLocation == null) {
            val base = buildTemporalBase(
                hasPermission = true,
                gpsAvailable = isAnyProviderEnabled(lm),
                note = if (isAnyProviderEnabled(lm)) {
                    "GPS activo pero sin señal todavía (sin coordenadas reales disponibles)."
                } else {
                    "Ubicación del dispositivo apagada."
                },
            )
            _snapshot.value = base
            return@withContext base
        }

        val address = reverseGeocode(ctx, freshLocation.latitude, freshLocation.longitude)
        val updated = recordObservation(
            latitude = freshLocation.latitude,
            longitude = freshLocation.longitude,
            accuracyMeters = if (freshLocation.hasAccuracy()) freshLocation.accuracy else null,
            street = address?.thoroughfare.orEmpty(),
            neighborhood = address?.subLocality.orEmpty().ifBlank { address?.featureName.orEmpty().takeIf { !it.all { ch -> ch.isDigit() } }.orEmpty() },
            city = address?.locality.orEmpty().ifBlank { address?.subAdminArea.orEmpty() },
            region = address?.adminArea.orEmpty(),
            country = address?.countryName.orEmpty(),
            countryCode = address?.countryCode.orEmpty(),
            hasPermission = true,
            gpsAvailable = true,
        )
        updated
    }

    /**
     * Registra una observación geográfica real, la agrupa en lugares recurrentes (~180 m),
     * actualiza el historial de visitas y deriva la moneda del país detectado.
     */
    fun recordObservation(
        latitude: Double,
        longitude: Double,
        accuracyMeters: Float? = null,
        street: String = "",
        neighborhood: String = "",
        city: String = "",
        region: String = "",
        country: String = "",
        countryCode: String = "",
        hasPermission: Boolean = true,
        gpsAvailable: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): TimeAndPlaceSnapshot {
        val localNow = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val place: LearnedPlace
        synchronized(lock) {
            val currentPlaces = _places.value.toMutableList()
            val matchIdx = currentPlaces.indexOfFirst {
                distanceMeters(it.latitude, it.longitude, latitude, longitude) <= PLACE_CLUSTER_RADIUS_M
            }
            val inferredLabel = inferSemanticLabel(
                existing = if (matchIdx >= 0) currentPlaces[matchIdx].label else "",
                neighborhood = neighborhood,
                city = city,
                street = street,
                country = country,
            )
            place = if (matchIdx >= 0) {
                val prev = currentPlaces[matchIdx]
                val nextHours = (prev.typicalHours + localNow.hour).takeLast(MAX_TYPICAL_HOURS)
                val merged = prev.copy(
                    label = prev.label.ifBlank { inferredLabel },
                    neighborhood = neighborhood.ifBlank { prev.neighborhood },
                    city = city.ifBlank { prev.city },
                    region = region.ifBlank { prev.region },
                    country = country.ifBlank { prev.country },
                    countryCode = countryCode.ifBlank { prev.countryCode },
                    visitCount = prev.visitCount + 1,
                    typicalHours = nextHours,
                    lastVisitedAtMs = nowMs,
                )
                currentPlaces[matchIdx] = merged
                merged
            } else {
                val created = LearnedPlace(
                    id = "pl_${java.lang.Long.toString(nowMs and 0xFFFFF, 36)}_${idCounter.incrementAndGet()}",
                    label = inferredLabel,
                    latitude = latitude,
                    longitude = longitude,
                    neighborhood = neighborhood,
                    city = city,
                    region = region,
                    country = country,
                    countryCode = countryCode,
                    visitCount = 1,
                    typicalHours = listOf(localNow.hour),
                    lastVisitedAtMs = nowMs,
                )
                currentPlaces += created
                created
            }

            val visit = PlaceVisit(
                placeId = place.id,
                placeLabel = place.label,
                city = place.city,
                country = place.country,
                countryCode = place.countryCode,
                timestampMs = nowMs,
                localDate = localNow.toLocalDate().toString(),
                localHour = localNow.hour,
                dayOfWeek = localNow.format(DAY_FMT),
            )
            val nextVisits = (_visits.value.let { list ->
                val last = list.lastOrNull()
                if (last != null && last.placeId == visit.placeId && (nowMs - last.timestampMs) < MIN_VISIT_GAP_MS) {
                    list.dropLast(1) + visit
                } else {
                    list + visit
                }
            }).takeLast(MAX_VISITS)

            _places.value = currentPlaces.sortedByDescending { it.visitCount }.take(MAX_PLACES)
            _visits.value = nextVisits
            persistToDisk()
        }

        val (currencyCode, currencySym) = resolveCurrencyForCountry(countryCode.ifBlank { place.countryCode })
        val snap = buildTemporalBase(
            nowMs = nowMs,
            zoneId = zoneId,
            hasPermission = hasPermission,
            gpsAvailable = gpsAvailable,
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = accuracyMeters,
            street = street,
            neighborhood = neighborhood.ifBlank { place.neighborhood },
            city = city.ifBlank { place.city },
            region = region.ifBlank { place.region },
            country = country.ifBlank { place.country },
            countryCode = countryCode.ifBlank { place.countryCode },
            currencyCode = currencyCode,
            currencySymbol = currencySym,
            currentPlaceId = place.id,
            currentPlaceLabel = place.label,
            note = "Ubicación GPS actualizada (${place.visitCount} visita${if (place.visitCount == 1) "" else "s"} registrada${if (place.visitCount == 1) "" else "s"}).",
        )
        _snapshot.value = snap
        return snap
    }

    /** Etiqueta semántica manual asignada por el usuario o MUR (ej. "Casa", "Trabajo", "Gimnasio"). */
    fun tagCurrentPlace(label: String): String {
        val clean = label.trim().take(60)
        if (clean.isEmpty()) return "Necesito un nombre para etiquetar este lugar."
        val currentId = _snapshot.value.currentPlaceId ?: return "Aún no hay una ubicación GPS registrada para etiquetar."
        synchronized(lock) {
            val updated = _places.value.map { place ->
                if (place.id == currentId) place.copy(label = clean) else place
            }
            _places.value = updated
            _visits.value = _visits.value.map { v ->
                if (v.placeId == currentId) v.copy(placeLabel = clean) else v
            }
            persistToDisk()
        }
        _snapshot.value = _snapshot.value.copy(currentPlaceLabel = clean)
        return "Lugar actual guardado como \"$clean\"."
    }

    fun formatForPrompt(): String {
        val snap = buildTemporalBase(
            hasPermission = _snapshot.value.hasLocationPermission,
            gpsAvailable = _snapshot.value.gpsAvailable,
            latitude = _snapshot.value.latitude,
            longitude = _snapshot.value.longitude,
            accuracyMeters = _snapshot.value.accuracyMeters,
            street = _snapshot.value.street,
            neighborhood = _snapshot.value.neighborhood,
            city = _snapshot.value.city,
            region = _snapshot.value.region,
            country = _snapshot.value.country,
            countryCode = _snapshot.value.countryCode,
            currencyCode = _snapshot.value.currencyCode,
            currencySymbol = _snapshot.value.currencySymbol,
            currentPlaceId = _snapshot.value.currentPlaceId,
            currentPlaceLabel = _snapshot.value.currentPlaceLabel,
            note = _snapshot.value.locationStatusNote,
        )
        return buildString {
            appendLine("- Fecha y hora exacta: ${snap.formattedDateTime} (Año ${snap.year}, ${snap.timezone}).")
            appendLine("- Día de la semana: ${snap.dayOfWeek} · Hora local: ${snap.timeHm}.")
            if (snap.latitude != null && snap.longitude != null) {
                val placeDesc = listOf(snap.street, snap.neighborhood, snap.city, snap.region, snap.country)
                    .filter { it.isNotBlank() }
                    .joinToString(", ")
                appendLine("- Lugar actual (GPS real): ${snap.currentPlaceLabel.ifBlank { "Sin etiqueta" }} — ${placeDesc.ifBlank { "coordenadas disponibles" }} (${String.format(Locale.US, "%.4f, %.4f", snap.latitude, snap.longitude)}).")
            } else {
                appendLine("- Lugar actual: ${snap.locationStatusNote} (País/locale del sistema: ${snap.country.ifBlank { Locale.getDefault().displayCountry }}).")
            }
            append("- Moneda local: ${snap.currencyCode} (${snap.currencySymbol}).")
            val topPlaces = _places.value.take(3)
            if (topPlaces.isNotEmpty()) {
                append("\n- Lugares frecuentes aprendidos: ")
                append(topPlaces.joinToString("; ") { "${it.label} (${it.visitCount}x)" })
            }
        }
    }

    fun recentVisitsDigest(limit: Int = 12): String {
        val recent = _visits.value.takeLast(limit)
        if (recent.isEmpty()) return ""
        return recent.joinToString("\n") { v ->
            val cityNote = v.city.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            "- ${v.localDate} ${v.localHour}h (${v.dayOfWeek}): ${v.placeLabel}$cityNote"
        }
    }

    private fun buildTemporalBase(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        hasPermission: Boolean = false,
        gpsAvailable: Boolean = false,
        latitude: Double? = null,
        longitude: Double? = null,
        accuracyMeters: Float? = null,
        street: String = "",
        neighborhood: String = "",
        city: String = "",
        region: String = "",
        country: String = "",
        countryCode: String = "",
        currencyCode: String? = null,
        currencySymbol: String? = null,
        currentPlaceId: String? = null,
        currentPlaceLabel: String = "",
        note: String = "",
    ): TimeAndPlaceSnapshot {
        val loc = Locale.getDefault()
        val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val resolvedCountryCode = countryCode.ifBlank { loc.country }
        val (curCode, curSym) = if (currencyCode != null && currencySymbol != null) {
            currencyCode to currencySymbol
        } else {
            resolveCurrencyForCountry(resolvedCountryCode)
        }
        return TimeAndPlaceSnapshot(
            formattedDateTime = now.format(FULL_FMT),
            dateIso = now.toLocalDate().toString(),
            year = now.year,
            dayOfWeek = now.format(DAY_FMT),
            timeHm = now.format(TIME_FMT),
            timezone = zoneId.id,
            localeTag = loc.toLanguageTag(),
            hasLocationPermission = hasPermission,
            gpsAvailable = gpsAvailable,
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = accuracyMeters,
            street = street,
            neighborhood = neighborhood,
            city = city,
            region = region,
            country = country.ifBlank { loc.displayCountry },
            countryCode = resolvedCountryCode,
            currencyCode = curCode,
            currencySymbol = curSym,
            currentPlaceId = currentPlaceId,
            currentPlaceLabel = currentPlaceLabel,
            locationStatusNote = note,
            updatedAtMs = nowMs,
        )
    }

    private fun isAnyProviderEnabled(lm: LocationManager): Boolean =
        runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ||
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)

    private fun isStale(location: Location): Boolean =
        (System.currentTimeMillis() - location.time) > STALE_LOCATION_MS

    @SuppressLint("MissingPermission")
    private fun readBestLastKnownLocation(lm: LocationManager): Location? {
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        return providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleLocationFix(lm: LocationManager): Location? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val provider = when {
            runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false) -> LocationManager.FUSED_PROVIDER
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) -> LocationManager.NETWORK_PROVIDER
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) -> LocationManager.GPS_PROVIDER
            else -> return null
        }
        return withTimeoutOrNull(LOCATION_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val signal = CancellationSignal()
                cont.invokeOnCancellation { signal.cancel() }
                runCatching {
                    lm.getCurrentLocation(
                        provider,
                        signal,
                        ContextCompat.getMainExecutor(context!!),
                    ) { location ->
                        if (cont.isActive) cont.resume(location)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private suspend fun reverseGeocode(ctx: Context, lat: Double, lon: Double): Address? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(ctx, Locale.forLanguageTag("es-ES"))
        return withTimeoutOrNull(GEOCODER_TIMEOUT_MS) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    runCatching {
                        geocoder.getFromLocation(lat, lon, 1) { list ->
                            if (cont.isActive) cont.resume(list.firstOrNull())
                        }
                    }.onFailure {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                runCatching { geocoder.getFromLocation(lat, lon, 1)?.firstOrNull() }.getOrNull()
            }
        }
    }

    private fun loadFromDisk() {
        if (!storageFile.exists()) return
        runCatching {
            val loaded = json.decodeFromString<ContextPlacesFile>(storageFile.readText())
            _places.value = loaded.places
            _visits.value = loaded.visits
        }
    }

    private fun persistToDisk() {
        runCatching {
            val payload = json.encodeToString(ContextPlacesFile(places = _places.value, visits = _visits.value))
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(storageFile)) {
                storageFile.writeText(payload)
                tmp.delete()
            }
        }
    }

    companion object {
        const val PLACE_CLUSTER_RADIUS_M = 180.0
        private const val MIN_VISIT_GAP_MS = 20L * 60L * 1000L
        private const val STALE_LOCATION_MS = 15L * 60L * 1000L
        private const val LOCATION_TIMEOUT_MS = 8_000L
        private const val GEOCODER_TIMEOUT_MS = 5_000L
        private const val MAX_PLACES = 40
        private const val MAX_VISITS = 120
        private const val MAX_TYPICAL_HOURS = 32

        private val ES_LOCALE = Locale.forLanguageTag("es-ES")
        private val FULL_FMT = DateTimeFormatter.ofPattern("EEEE, d 'de' MMMM 'de' yyyy, HH:mm:ss", ES_LOCALE)
        private val DAY_FMT = DateTimeFormatter.ofPattern("EEEE", ES_LOCALE)
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", ES_LOCALE)

        fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
            val c = 2 * asin(sqrt(a.coerceIn(0.0, 1.0)))
            return r * c
        }

        fun resolveCurrencyForCountry(countryCode: String?): Pair<String, String> {
            val clean = countryCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (clean.length == 2) {
                val loc = Locale.Builder().setRegion(clean).build()
                val resolved = runCatching {
                    val cur = Currency.getInstance(loc)
                    cur.currencyCode to cur.symbol
                }.getOrNull()
                if (resolved != null) return resolved
            }
            val fallbackLoc = Locale.getDefault()
            return runCatching {
                val cur = Currency.getInstance(fallbackLoc)
                cur.currencyCode to cur.symbol
            }.getOrDefault("USD" to "$")
        }

        private fun inferSemanticLabel(
            existing: String,
            neighborhood: String,
            city: String,
            street: String,
            country: String,
        ): String {
            if (existing.isNotBlank()) return existing
            return when {
                neighborhood.isNotBlank() && city.isNotBlank() -> "$neighborhood, $city"
                street.isNotBlank() && city.isNotBlank() -> "$street, $city"
                city.isNotBlank() -> city
                country.isNotBlank() -> country
                else -> "Lugar sin nombre"
            }
        }
    }
}
