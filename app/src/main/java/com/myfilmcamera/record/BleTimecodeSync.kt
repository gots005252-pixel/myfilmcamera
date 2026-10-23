package com.myfilmcamera.record

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID

/** Bluetoothでの役割 */
enum class BleRole(val label: String) {
    OFF("オフ"),
    /** 親機：自分の時刻（タイムコードの元）を配る。何台でもつながる */
    MASTER("親機（発信）"),
    /** 子機：親機の時刻に合わせ、つながっている間は30秒ごとに合わせ直す */
    CLIENT("子機（受信）"),
}

/** 画面に出す状態 */
data class BleStatus(val role: BleRole = BleRole.OFF, val text: String = "", val ok: Boolean = false)

/**
 * Bluetooth（BLE）でタイムコードを合わせる。このアプリどうし（複数のスマホ）で使う。
 *
 * 親機は GATT サーバーとして「いまの時刻 [ms]（親機の補正後の時計）」を読ませる。
 * 子機は何度も読み、往復時間が最も短かった回の中点で親機とのずれを求める（NTPと同じ考え方）。
 * BLEの接続間隔は 7.5〜15ms 程度なので、ずれの誤差はおおむね 1フレーム（33ms）より小さい。
 * 子機はずれを Timecode に保存するので、時刻モードのタイムコードが親機と同じになる。
 */
@SuppressLint("MissingPermission")
class BleTimecodeSync(private val context: Context) {

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val _status = MutableStateFlow(BleStatus())
    val status: StateFlow<BleStatus> = _status

    var role: BleRole = BleRole.OFF
        private set

    // 親機
    private var server: BluetoothGattServer? = null
    private val clients = HashSet<String>()
    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) { post(false, "発信を始められません（エラー $errorCode）") }
    }

    // 子機
    private var gatt: BluetoothGatt? = null
    private var peerName: String? = null
    private val samples = ArrayList<Pair<Long, Double>>()   // (ずれ [ms], 往復 [ms])
    private var t1 = 0L
    private var scanning = false

    val available: Boolean get() = manager?.adapter != null
    val enabled: Boolean get() = manager?.adapter?.isEnabled == true

    fun start(r: BleRole) {
        stop()
        role = r
        when (r) {
            BleRole.OFF -> post(false, "")
            BleRole.MASTER -> startMaster()
            BleRole.CLIENT -> startScan()
        }
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        runCatching { manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        runCatching { server?.close() }
        server = null
        clients.clear()
        stopScan()
        runCatching { gatt?.disconnect(); gatt?.close() }
        gatt = null
        role = BleRole.OFF
        _status.value = BleStatus()
    }

    // ------------------------------------------------------------ 親機

    private fun startMaster() {
        val m = manager ?: return post(false, "Bluetoothがありません")
        val adapter = m.adapter ?: return post(false, "Bluetoothがありません")
        val s = m.openGattServer(context, serverCallback) ?: return post(false, "発信を始められません")
        server = s
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(
            BluetoothGattCharacteristic(TIME_UUID, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ)
        )
        s.addService(service)
        val adv = adapter.bluetoothLeAdvertiser ?: return post(false, "この端末は発信（アドバタイズ）に対応していません")
        adv.startAdvertising(
            AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .build(),
            AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE_UUID)).setIncludeDeviceName(false).build(),
            advertiseCallback,
        )
        post(true, "発信中：子機を待っています")
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            synchronized(clients) {
                if (newState == BluetoothProfile.STATE_CONNECTED) clients += device.address else clients -= device.address
                val n = clients.size
                post(true, if (n == 0) "発信中：子機を待っています" else "発信中：子機 ${n}台がつながっています")
            }
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, ch: BluetoothGattCharacteristic) {
            // 読まれた瞬間の時刻（ネットワーク時刻に合わせてあれば、その補正込み）
            val now = Timecode.nowMs(context)
            val value = ByteBuffer.allocate(8).putLong(now).array()
            server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value.copyOfRange(offset.coerceIn(0, 8), 8))
        }
    }

    // ------------------------------------------------------------ 子機

    private fun startScan() {
        val scanner = manager?.adapter?.bluetoothLeScanner ?: return post(false, "Bluetoothがオフです")
        scanning = true
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            scanCallback,
        )
        post(false, "親機を探しています…")
        // 見つからなければ探し直す
        main.postDelayed({ if (role == BleRole.CLIENT && gatt == null) { stopScan(); startScan() } }, 20_000)
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        runCatching { manager?.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (gatt != null || role != BleRole.CLIENT) return
            stopScan()
            peerName = runCatching { result.device.name }.getOrNull() ?: result.device.address
            post(false, "親機（$peerName）につないでいます…")
            gatt = result.device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }

        override fun onScanFailed(errorCode: Int) { post(false, "探せません（エラー $errorCode）") }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                runCatching { g.close() }
                if (gatt === g) gatt = null
                if (role == BleRole.CLIENT) {
                    post(false, "親機との接続が切れました。探し直しています…")
                    main.postDelayed({ if (role == BleRole.CLIENT && gatt == null) startScan() }, 2000)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g.getService(SERVICE_UUID)?.getCharacteristic(TIME_UUID) == null) {
                post(false, "親機の形式が違います")
                g.disconnect()
                return
            }
            measure(g)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            val t4 = SystemClock.elapsedRealtimeNanos()
            if (status != BluetoothGatt.GATT_SUCCESS || value.size < 8) { next(g); return }
            val master = ByteBuffer.wrap(value).getLong()
            // 送った時刻と受け取った時刻の中点を、端末の時計（補正なし）に直す
            val mid = (t1 + t4) / 2
            val localMidMs = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - mid) / 1_000_000
            val rtt = (t4 - t1) / 1e6
            synchronized(samples) { samples += (master - localMidMs) to rtt }
            next(g)
        }
    }

    /** 何度か読み、往復が最も短かった回のずれを採る */
    private fun measure(g: BluetoothGatt) {
        synchronized(samples) { samples.clear() }
        read(g)
    }

    private fun next(g: BluetoothGatt) {
        val n = synchronized(samples) { samples.size }
        if (n < SAMPLES) { main.postDelayed({ read(g) }, 15); return }
        val best = synchronized(samples) { samples.minByOrNull { it.second } } ?: return
        Timecode.setOffset(context, best.first, "Bluetooth（${peerName ?: "親機"}）")
        post(true, String.format(Locale.US, "親機（%s）に同期：ずれ %+.3f 秒・誤差 ±%.0f ms", peerName ?: "-", best.first / 1000.0, best.second / 2))
        // つながっている間は合わせ直す（時計は1時間に数十msずれることがある）
        main.postDelayed({ if (gatt === g) measure(g) }, RESYNC_MS)
    }

    private fun read(g: BluetoothGatt) {
        if (gatt !== g) return
        val ch = g.getService(SERVICE_UUID)?.getCharacteristic(TIME_UUID) ?: return
        t1 = SystemClock.elapsedRealtimeNanos()
        if (!g.readCharacteristic(ch)) main.postDelayed({ read(g) }, 50)
    }

    private fun post(ok: Boolean, text: String) {
        _status.value = BleStatus(role, text, ok)
    }

    companion object {
        /** このアプリのタイムコード同期サービス */
        val SERVICE_UUID: UUID = UUID.fromString("6d666374-0001-4c3e-9a5e-0c7b3f2a1d01")
        val TIME_UUID: UUID = UUID.fromString("6d666374-0002-4c3e-9a5e-0c7b3f2a1d01")
        private const val SAMPLES = 16
        private const val RESYNC_MS = 30_000L
    }
}
