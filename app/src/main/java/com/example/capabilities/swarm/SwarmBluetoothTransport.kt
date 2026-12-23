package com.example.capabilities.swarm

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

private const val BT_TAG = "SwarmBluetooth"
val MUR_SWARM_BT_UUID: UUID = UUID.fromString("7d2e4c10-9a3b-4f8e-b2c1-6d8e4f9a0b12")
val MUR_SWARM_BLE_SERVICE_UUID: ParcelUuid = ParcelUuid(MUR_SWARM_BT_UUID)
const val MUR_SWARM_BLE_MANUFACTURER_ID: Int = 0xFFFF

data class SwarmBtBeacon(
    val version: Int,
    val peerId: String,
    val fingerprintPrefix: String,
    val l2capPsm: Int,
)

/**
 * Codec compacto de 25 bytes para respuesta ScanResponse BLE (cabe dentro del
 * límite de 31 bytes del advertising clásico junto a manufacturerId = 0xFFFF).
 */
object SwarmBtBeaconCodec {
    const val PAYLOAD_SIZE = 25
    private const val MAGIC_0: Byte = 0x4D // 'M'
    private const val MAGIC_1: Byte = 0x52 // 'R'

    fun encode(card: SwarmPeerCard, l2capPsm: Int): ByteArray {
        val uuid = runCatching { UUID.fromString(card.peerId) }.getOrNull()
            ?: throw SwarmProtocolException("peerId inválido para beacon BLE")
        val fpBytes = hexToBytes(card.fingerprint.take(8))
        if (fpBytes.size != 4) throw SwarmProtocolException("fingerprint inválido para beacon BLE")
        val cleanPsm = l2capPsm.coerceIn(0, 0xFFFF)

        val buf = ByteBuffer.allocate(PAYLOAD_SIZE)
        buf.put(MAGIC_0)
        buf.put(MAGIC_1)
        buf.put(SWARM_PROTOCOL_VERSION.toByte())
        buf.putLong(uuid.mostSignificantBits)
        buf.putLong(uuid.leastSignificantBits)
        buf.put(fpBytes)
        buf.put(((cleanPsm ushr 8) and 0xFF).toByte())
        buf.put((cleanPsm and 0xFF).toByte())
        return buf.array()
    }

    fun decode(bytes: ByteArray?): SwarmBtBeacon? {
        if (bytes == null || bytes.size != PAYLOAD_SIZE) return null
        if (bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1) return null
        val version = bytes[2].toInt() and 0xFF
        if (version != SWARM_PROTOCOL_VERSION) return null
        val buf = ByteBuffer.wrap(bytes, 3, PAYLOAD_SIZE - 3)
        val msb = buf.long
        val lsb = buf.long
        val peerId = UUID(msb, lsb).toString()
        val fpBytes = ByteArray(4)
        buf.get(fpBytes)
        val fpPrefix = fpBytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val hi = buf.get().toInt() and 0xFF
        val lo = buf.get().toInt() and 0xFF
        val psm = (hi shl 8) or lo
        return SwarmBtBeacon(
            version = version,
            peerId = peerId,
            fingerprintPrefix = fpPrefix,
            l2capPsm = psm,
        )
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim().lowercase()
        if (clean.length % 2 != 0) return ByteArray(0)
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }
}

/** Utilidad de permisos y disponibilidad de hardware Bluetooth cumpliendo Android 12+ / Play Policy. */
object SwarmBtPermissions {
    fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun missingPermissions(context: Context): List<String> =
        requiredPermissions().filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) != PackageManager.PERMISSION_GRANTED
        }

    fun hasAllPermissions(context: Context): Boolean = missingPermissions(context).isEmpty()

    fun adapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun isBluetoothReady(context: Context): Boolean {
        val bt = adapter(context) ?: return false
        return bt.isEnabled
    }
}

/** Adaptador de `BluetoothSocket` (RFCOMM o L2CAP CoC) a [SwarmStreamLink]. */
class BluetoothSwarmStreamLink(
    private val socket: BluetoothSocket,
    private val watchdogScope: CoroutineScope,
) : SwarmStreamLink {

    override val input: InputStream = BufferedInputStream(socket.inputStream, 16 * 1024)
    override val output: OutputStream = BufferedOutputStream(socket.outputStream, 16 * 1024)
    override val transportKind: SwarmTransportKind = SwarmTransportKind.BLUETOOTH
    override val remoteAddress: String?
        get() = runCatching { socket.remoteDevice?.address }.getOrNull()
    override val remoteHost: String?
        get() = remoteAddress
    override val remotePort: Int = 0
    override val handshakeTimeoutMs: Int = 10_000
    override val isClosed: Boolean
        get() = closed || !runCatching { socket.isConnected }.getOrDefault(false)

    @Volatile
    private var closed = false
    private val timeoutJob = AtomicReference<Job?>(null)

    override fun setTimeout(timeoutMs: Int) {
        timeoutJob.getAndSet(null)?.cancel()
        if (timeoutMs <= 0 || closed) return
        val job = watchdogScope.launch {
            delay(timeoutMs.toLong())
            if (!closed) close()
        }
        timeoutJob.getAndSet(job)?.cancel()
    }

    override fun clearTimeout() {
        timeoutJob.getAndSet(null)?.cancel()
    }

    override fun close() {
        if (closed) return
        closed = true
        timeoutJob.getAndSet(null)?.cancel()
        runCatching { socket.close() }
    }
}

/**
 * Transporte Bluetooth del Enjambre MUR-MUR:
 *  - Escucha conexiones entrantes vía L2CAP CoC inseguro (API 29+) y RFCOMM inseguro (API 26+)
 *    sin mostrar diálogos de emparejamiento del sistema: la autenticación real,
 *    el código SAS de 6 dígitos y el cifrado AES-256-GCM los ejecuta [SwarmConnection].
 *  - Anuncia y escanea mediante BLE con [MUR_SWARM_BLE_SERVICE_UUID] + beacon compacto de 25 bytes.
 *  - Permite reconexión directa a pares conocidos por su última MAC Bluetooth.
 */
class SwarmBluetoothTransport(
    context: Context,
    private val identityProvider: () -> SwarmOwnIdentity,
    private val isBlocked: (peerId: String?, fingerprint: String?) -> Boolean,
    private val hasActiveConnection: (peerKey: String) -> Boolean,
    private val authorizePeer: (card: SwarmPeerCard, btAddress: String?, fpPrefix: String?) -> Boolean,
    private val onConnection: (SwarmConnection) -> Unit,
    private val knownPeersProvider: () -> List<SwarmPeerRecord>,
    private val onStatusChanged: (active: Boolean, status: String) -> Unit,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : Closeable {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val throttleByKey = ConcurrentHashMap<String, Long>()
    private val lock = Any()

    @Volatile
    private var running = false
    @Volatile
    private var lowPowerMode = false
    private var rfcommServer: BluetoothServerSocket? = null
    private var l2capServer: BluetoothServerSocket? = null
    private var l2capPsm: Int = 0
    private var advertiser: BluetoothLeAdvertiser? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var reconnectJob: Job? = null

    @SuppressLint("MissingPermission")
    fun setLowPowerMode(lowPower: Boolean) {
        if (lowPowerMode == lowPower) return
        lowPowerMode = lowPower
        if (!running) return
        val adapter = SwarmBtPermissions.adapter(appContext) ?: return
        if (!adapter.isEnabled || !SwarmBtPermissions.hasAllPermissions(appContext)) return
        runCatching { advertiseCallback?.let { advertiser?.stopAdvertising(it) } }
        advertiseCallback = null
        runCatching { scanCallback?.let { scanner?.stopScan(it) } }
        scanCallback = null
        startBleAdvertising(adapter, identityProvider())
        startBleScanning(adapter)
    }

    fun start() {
        synchronized(lock) {
            if (running) return
            val adapter = SwarmBtPermissions.adapter(appContext)
            if (adapter == null) {
                onStatusChanged(false, "Bluetooth no disponible en este dispositivo")
                return
            }
            if (!SwarmBtPermissions.hasAllPermissions(appContext)) {
                onStatusChanged(false, "Faltan permisos de Bluetooth (Dispositivos cercanos)")
                return
            }
            if (!adapter.isEnabled) {
                onStatusChanged(false, "Bluetooth apagado en el teléfono")
                return
            }
            running = true
            startInternal(adapter)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startInternal(adapter: BluetoothAdapter) {
        val statusParts = mutableListOf<String>()
        val own = identityProvider()

        // 1) L2CAP CoC inseguro (API 29+): ideal para conectar tras escaneo BLE con RPA.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val srv = adapter.listenUsingInsecureL2capChannel()
                l2capServer = srv
                l2capPsm = srv.psm
                statusParts += "BLE L2CAP"
                scope.launch { acceptLoop("L2CAP", srv) }
            }.onFailure {
                Log.d(BT_TAG, "L2CAP no disponible: ${it.message}")
            }
        }

        // 2) RFCOMM inseguro (API 26+): respaldo compatible con todos los Android.
        runCatching {
            val srv = adapter.listenUsingInsecureRfcommWithServiceRecord("MUR-Swarm", MUR_SWARM_BT_UUID)
            rfcommServer = srv
            statusParts += "RFCOMM"
            scope.launch { acceptLoop("RFCOMM", srv) }
        }.onFailure {
            Log.d(BT_TAG, "RFCOMM servidor no disponible: ${it.message}")
        }

        if (l2capServer == null && rfcommServer == null) {
            running = false
            onStatusChanged(false, "No se pudo abrir servidor Bluetooth")
            return
        }

        // 3) Advertising BLE (descubrimiento sin emparejar en OS).
        startBleAdvertising(adapter, own)

        // 4) Scan BLE filtrado por MUR_SWARM_BLE_SERVICE_UUID.
        startBleScanning(adapter)

        // 5) Reintento periódico hacia pares ya conocidos con dirección BT guardada.
        reconnectJob = scope.launch {
            while (currentCoroutineContext().isActive && running) {
                delay(if (lowPowerMode) 35_000L else 14_000L)
                probeKnownBluetoothPeers(adapter)
            }
        }

        onStatusChanged(true, "Activo (${statusParts.joinToString(" + ")})")
    }

    @SuppressLint("MissingPermission")
    private fun startBleAdvertising(adapter: BluetoothAdapter, own: SwarmOwnIdentity) {
        val adv = adapter.bluetoothLeAdvertiser ?: return
        advertiser = adv
        val beaconBytes = runCatching { SwarmBtBeaconCodec.encode(own.card, l2capPsm) }.getOrNull() ?: return
        val advMode = if (lowPowerMode) {
            AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
        } else {
            AdvertiseSettings.ADVERTISE_MODE_BALANCED
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(advMode)
            .setTxPowerLevel(
                if (lowPowerMode) AdvertiseSettings.ADVERTISE_TX_POWER_LOW
                else AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM,
            )
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(MUR_SWARM_BLE_SERVICE_UUID)
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(MUR_SWARM_BLE_MANUFACTURER_ID, beaconBytes)
            .build()
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.d(BT_TAG, "BLE advertise activo (psm=$l2capPsm)")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(BT_TAG, "BLE advertise falló: $errorCode")
            }
        }
        advertiseCallback = cb
        runCatching { adv.startAdvertising(settings, data, scanResponse, cb) }.onFailure {
            Log.w(BT_TAG, "Error iniciando BLE advertise: ${it.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScanning(adapter: BluetoothAdapter) {
        val bleScanner = adapter.bluetoothLeScanner ?: return
        scanner = bleScanner
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(MUR_SWARM_BLE_SERVICE_UUID).build(),
        )
        val settings = ScanSettings.Builder()
            .setScanMode(
                if (lowPowerMode) ScanSettings.SCAN_MODE_LOW_POWER
                else ScanSettings.SCAN_MODE_BALANCED,
            )
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { handleScanResult(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(BT_TAG, "BLE scan falló: $errorCode")
            }
        }
        scanCallback = cb
        runCatching { bleScanner.startScan(filters, settings, cb) }.onFailure {
            Log.w(BT_TAG, "Error iniciando BLE scan: ${it.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        if (!running) return
        val device = result.device ?: return
        val msd = result.scanRecord?.getManufacturerSpecificData(MUR_SWARM_BLE_MANUFACTURER_ID)
        val beacon = SwarmBtBeaconCodec.decode(msd)
        val own = identityProvider()
        if (beacon != null) {
            if (beacon.peerId.equals(own.peerId, ignoreCase = true)) return
            if (isBlocked(beacon.peerId, null)) return
            if (hasActiveConnection(beacon.peerId.lowercase())) return
        }
        val address = device.address ?: return
        val key = beacon?.peerId?.lowercase() ?: address
        val now = clockMs()
        val last = throttleByKey[key]
        if (last != null && now - last < 8_000L) return
        throttleByKey[key] = now

        scope.launch {
            connectDevice(
                device = device,
                psm = beacon?.l2capPsm ?: 0,
                expectedPeerId = beacon?.peerId,
                expectedFpPrefix = beacon?.fingerprintPrefix,
            )
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun acceptLoop(label: String, server: BluetoothServerSocket) {
        while (running && currentCoroutineContext().isActive) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                if (!running) break else continue
            }
            scope.launch {
                val addr = runCatching { socket.remoteDevice?.address }.getOrNull()
                var conn: SwarmConnection? = null
                try {
                    val link = BluetoothSwarmStreamLink(socket, scope)
                    conn = SwarmConnection(
                        link = link,
                        identity = identityProvider(),
                        initiator = false,
                        clockMs = clockMs,
                    )
                    conn.performHandshake { card ->
                        authorizePeer(card, addr, null)
                    }
                    if (!running) {
                        conn.close()
                        return@launch
                    }
                    onConnection(conn)
                } catch (e: Exception) {
                    Log.d(BT_TAG, "Conexión BT entrante ($label) rechazada: ${e.message}")
                    if (conn != null) conn.close() else runCatching { socket.close() }
                }
            }
        }
    }

    /** Conecta saliente por Bluetooth usando una dirección MAC guardada (L2CAP o RFCOMM). */
    @SuppressLint("MissingPermission")
    fun connectByAddress(
        address: String,
        expectedPeerId: String? = null,
        psm: Int = 0,
    ): SwarmConnection? {
        if (!running) return null
        if (!SwarmBtPermissions.hasAllPermissions(appContext)) return null
        val adapter = SwarmBtPermissions.adapter(appContext) ?: return null
        if (!adapter.isEnabled) return null
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: return null
        var result: SwarmConnection? = null
        // Ejecución síncrona en IO
        val socket = openClientSocket(device, psm) ?: return null
        return try {
            val link = BluetoothSwarmStreamLink(socket, scope)
            val conn = SwarmConnection(
                link = link,
                identity = identityProvider(),
                initiator = true,
                clockMs = clockMs,
            )
            conn.performHandshake { card ->
                if (expectedPeerId != null && !card.peerId.equals(expectedPeerId, ignoreCase = true)) {
                    false
                } else {
                    authorizePeer(card, address, null)
                }
            }
            onConnection(conn)
            result = conn
            result
        } catch (e: Exception) {
            runCatching { socket.close() }
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectDevice(
        device: BluetoothDevice,
        psm: Int,
        expectedPeerId: String?,
        expectedFpPrefix: String?,
    ) {
        if (!running) return
        if (!SwarmBtPermissions.hasAllPermissions(appContext)) return
        if (expectedPeerId != null && hasActiveConnection(expectedPeerId.lowercase())) return

        connectMutex.withLock {
            if (!running) return
            if (expectedPeerId != null && hasActiveConnection(expectedPeerId.lowercase())) return
            val socket = openClientSocket(device, psm) ?: return
            val addr = runCatching { device.address }.getOrNull()
            var conn: SwarmConnection? = null
            try {
                val link = BluetoothSwarmStreamLink(socket, scope)
                conn = SwarmConnection(
                    link = link,
                    identity = identityProvider(),
                    initiator = true,
                    clockMs = clockMs,
                )
                conn.performHandshake { card ->
                    if (expectedPeerId != null && !card.peerId.equals(expectedPeerId, ignoreCase = true)) {
                        false
                    } else if (expectedFpPrefix != null && !card.fingerprint.startsWith(expectedFpPrefix, ignoreCase = true)) {
                        false
                    } else {
                        authorizePeer(card, addr, expectedFpPrefix)
                    }
                }
                if (!running) {
                    conn.close()
                    return
                }
                onConnection(conn)
            } catch (e: Exception) {
                Log.d(BT_TAG, "Fallo handshake BT hacia $addr: ${e.message}")
                if (conn != null) conn.close() else runCatching { socket.close() }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openClientSocket(device: BluetoothDevice, psm: Int): BluetoothSocket? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && psm > 0) {
            val l2cap = runCatching {
                device.createInsecureL2capChannel(psm).also { it.connect() }
            }.getOrNull()
            if (l2cap != null) return l2cap
        }
        return runCatching {
            device.createInsecureRfcommSocketToServiceRecord(MUR_SWARM_BT_UUID).also { it.connect() }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private suspend fun probeKnownBluetoothPeers(adapter: BluetoothAdapter) {
        if (!running || !adapter.isEnabled || !SwarmBtPermissions.hasAllPermissions(appContext)) return
        val known = knownPeersProvider()
            .filter {
                !it.lastBluetoothAddress.isNullOrBlank() &&
                    it.status != SwarmPeerStatus.REVOKED &&
                    !isBlocked(it.card.peerId, it.card.fingerprint) &&
                    !hasActiveConnection(it.card.peerId.lowercase())
            }
        known.forEach { rec ->
            val addr = rec.lastBluetoothAddress ?: return@forEach
            val key = rec.card.peerId.lowercase()
            val now = clockMs()
            val last = throttleByKey[key]
            if (last != null && now - last < 15_000L) return@forEach
            throttleByKey[key] = now
            val device = runCatching { adapter.getRemoteDevice(addr) }.getOrNull() ?: return@forEach
            connectDevice(device, psm = 0, expectedPeerId = rec.card.peerId, expectedFpPrefix = null)
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        synchronized(lock) {
            if (!running) {
                onStatusChanged(false, "")
                return
            }
            running = false
            reconnectJob?.cancel()
            reconnectJob = null
            runCatching {
                advertiseCallback?.let { advertiser?.stopAdvertising(it) }
            }
            advertiseCallback = null
            advertiser = null
            runCatching {
                scanCallback?.let { scanner?.stopScan(it) }
            }
            scanCallback = null
            scanner = null
            runCatching { l2capServer?.close() }
            l2capServer = null
            l2capPsm = 0
            runCatching { rfcommServer?.close() }
            rfcommServer = null
            onStatusChanged(false, "Apagado")
        }
    }

    override fun close() {
        stop()
        scope.cancel()
    }
}
