package com.example.oraimohealthtosamsunghealth.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.example.oraimohealthtosamsunghealth.protocol.FitCloudFrame
import com.example.oraimohealthtosamsunghealth.protocol.FrameCodec
import com.example.oraimohealthtosamsunghealth.protocol.ItemLayout
import com.example.oraimohealthtosamsunghealth.protocol.OraimoCrypto
import com.example.oraimohealthtosamsunghealth.protocol.OraimoTime
import com.example.oraimohealthtosamsunghealth.protocol.PacketCodec
import com.example.oraimohealthtosamsunghealth.protocol.ProtocolPacket
import com.example.oraimohealthtosamsunghealth.protocol.Sample
import com.example.oraimohealthtosamsunghealth.protocol.SyncAction
import com.example.oraimohealthtosamsunghealth.protocol.SyncBlock
import com.example.oraimohealthtosamsunghealth.protocol.SyncSession
import com.example.oraimohealthtosamsunghealth.protocol.WatchProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Minimal FitCloud central: connect, MTU, CCCD, frame codec, ACK handling, history sync.
 *
 * Hand-rolled on BluetoothGatt on purpose: the protocol needs exact control over write chunking
 * (MTU-3 bytes, C6828a.java:981) and over ACK/sequence bookkeeping (C6490a.java:274-350).
 * All protocol constants are traced in analysis/02_ble_protocol.md.
 *
 * Thread-safety: GATT callbacks arrive on a binder thread; the suspend API is meant to be called
 * from one coroutine at a time (SyncEngine does exactly that).
 */
class FitCloudBle(
    private val context: Context,
    private val mac: String,
    userId: String,
    private val layout: ItemLayout = ItemLayout(),
    private val onLog: (String) -> Unit = {},
) {
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var mtu = 23

    private val key = OraimoCrypto.deriveKey(userId, mac)
    private val iv = OraimoCrypto.deriveIv(mac)
    private val reassembler = FrameCodec.Reassembler(key, iv)

    private var sequence = 1
    private var encrypted = false
    private var gattConnected = false

    private val writeMutex = Mutex()
    private val incoming = ConcurrentLinkedQueue<ProtocolPacket>()

    private var connected = CompletableDeferred<Boolean>()
    private var servicesReady = CompletableDeferred<Boolean>()
    private var writeDone = CompletableDeferred<Boolean>()

    /** Watch time minus phone time in seconds, as measured from the last time request. */
    var clockDriftSeconds: Int = 0
        private set

    val isConnected: Boolean get() = gattConnected

    /** True once a frame arrived with the encrypted flag (analysis/02_ble_protocol.md §4.4). */
    var sawEncryptedFrames: Boolean = false
        private set

    // -----------------------------------------------------------------------------------------
    @SuppressLint("MissingPermission")
    suspend fun connect(timeoutMs: Long = 20_000): Boolean {
        val device = adapter?.getRemoteDevice(mac) ?: run {
            onLog("adapter missing or invalid MAC $mac")
            return false
        }
        connected = CompletableDeferred()
        servicesReady = CompletableDeferred()
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        val linkOk = try {
            withTimeout(timeoutMs) { connected.await() }
        } catch (t: TimeoutCancellationException) {
            onLog("connect timeout")
            false
        }
        if (!linkOk) return false
        val ready = try {
            withTimeout(timeoutMs) { servicesReady.await() }
        } catch (t: TimeoutCancellationException) {
            onLog("service setup timeout")
            false
        }
        return ready
    }

    /**
     * Pulls the watch's clock (it asks for the time right after subscribing) and returns the
     * measured drift. Sending the time is harmless if the watch did not ask.
     */
    suspend fun syncTime(): Int {
        writeFrame(
            PacketCodec.encode(
                WatchProtocol.CMD_TIME,
                WatchProtocol.KEY_TIME_SET,
                OraimoTime.encodeMinutePrecision(LocalDateTime.now()),
            )
        )
        return clockDriftSeconds
    }

    /**
     * Requests one history type and returns the decoded blocks + samples.
     * Mirrors C6626q: send (5,1)[type] -> (5,7) -> (5,48)* -> (5,8) -> verify (5,32)[0|1].
     */
    suspend fun syncType(type: Int, timeoutMs: Long = 90_000): Pair<List<SyncBlock>, List<Sample>> {
        incoming.clear()
        val session = SyncSession(type, layout)
        writeFrame(
            PacketCodec.encode(WatchProtocol.CMD_DATA, WatchProtocol.KEY_DATA_REQUEST, byteArrayOf(type.toByte()))
        )
        onLog("sync request type=$type")

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val packet = incoming.poll()
            if (packet == null) {
                delay(20)
                continue
            }
            val action = session.onPacket(packet)
            if (action is SyncAction.Verify) {
                writeFrame(
                    PacketCodec.encode(
                        WatchProtocol.CMD_DATA,
                        WatchProtocol.KEY_DATA_VERIFY,
                        byteArrayOf(if (action.ok) 0 else 1),
                    )
                )
                onLog("verify type=$type ok=${action.ok} bytes=${session.receivedBytes()}")
                if (!action.ok) {
                    onLog("byte-count mismatch for type $type — discarding partial data")
                    return emptyList<SyncBlock>() to emptyList()
                }
                break
            }
        }
        val blocks = session.drain()
        return blocks.map { it.first } to blocks.flatMap { it.second }
    }

    fun close() {
        @SuppressLint("MissingPermission")
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        gattConnected = false
    }

    // -----------------------------------------------------------------------------------------
    private suspend fun writeFrame(payload: ByteArray) {
        val seq = nextSequence()
        val frame = FrameCodec.encode(payload, seq, encrypted, key, iv)
        val chunkSize = (mtu - 3).coerceAtLeast(20)
        writeMutex.withLock {
            var offset = 0
            while (offset < frame.size) {
                val end = minOf(offset + chunkSize, frame.size)
                writeDone = CompletableDeferred()
                if (!writeChunk(frame.copyOfRange(offset, end))) {
                    onLog("write rejected at offset $offset")
                    return
                }
                try {
                    withTimeout(5_000) { writeDone.await() }
                } catch (t: TimeoutCancellationException) {
                    onLog("write callback timeout at offset $offset")
                }
                offset = end
            }
        }
    }

    private fun nextSequence(): Int {
        val s = sequence
        sequence = if (sequence >= 0xFFFF) 1 else sequence + 1
        return s
    }

    @SuppressLint("MissingPermission")
    private fun writeChunk(chunk: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = writeChar ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(c, chunk, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) ==
                BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            c.value = chunk
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }
    }

    // -----------------------------------------------------------------------------------------
    private val callback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    gattConnected = true
                    onLog("connected (status=$status), discovering services")
                    if (!connected.isCompleted) connected.complete(true)
                    g.discoverServices()
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    gattConnected = false
                    onLog("disconnected (status=$status)")
                    if (!connected.isCompleted) connected.complete(false)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val service = g.getService(WatchProtocol.SERVICE_UUID)
            if (service == null) {
                onLog("primary service 000001ff-… not found — not a FitCloud watch?")
                if (!servicesReady.isCompleted) servicesReady.complete(false)
                return
            }
            writeChar = service.getCharacteristic(WatchProtocol.WRITE_UUID)
            notifyChar = service.getCharacteristic(WatchProtocol.NOTIFY_UUID)
            if (writeChar == null || notifyChar == null) {
                onLog("ff02/ff03 missing on the primary service")
                if (!servicesReady.isCompleted) servicesReady.complete(false)
                return
            }
            if (!g.requestMtu(WatchProtocol.REQUEST_MTU)) {
                onLog("requestMtu refused, keeping mtu=$mtu")
                subscribe(g)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mtu = newMtu
                onLog("mtu=$newMtu, chunk=${newMtu - 3}")
            }
            subscribe(g)
        }

        @SuppressLint("MissingPermission")
        private fun subscribe(g: BluetoothGatt) {
            val c = notifyChar ?: return
            g.setCharacteristicNotification(c, true)
            val cccd = c.getDescriptor(WatchProtocol.CCCD_UUID)
            if (cccd == null) {
                onLog("no CCCD on ff03; assuming notifications are always on")
                if (!servicesReady.isCompleted) servicesReady.complete(true)
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            onLog("cccd write status=$status")
            if (!servicesReady.isCompleted) servicesReady.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (!writeDone.isCompleted) writeDone.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handleNotification(value)
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                val v = c.value ?: return
                handleNotification(v)
            }
        }
    }

    private fun handleNotification(value: ByteArray) {
        val frames: List<FitCloudFrame> = try {
            reassembler.feed(value)
        } catch (t: IllegalArgumentException) {
            onLog("frame error: ${t.message}")
            return
        }
        for (frame in frames) {
            if (frame.isEncrypted) {
                encrypted = true
                sawEncryptedFrames = true
            }
            if (frame.isAck) {
                onLog("ack seq=${frame.sequence} error=${frame.isAckError}")
                continue
            }
            // Acknowledge every received data frame (C6490a.java:317).
            writeChunk(FrameCodec.encodeAck(frame.sequence, error = false))
            for (packet in PacketCodec.decode(frame.payload)) {
                if (packet.cmdId == WatchProtocol.CMD_TIME && packet.keyId == WatchProtocol.KEY_TIME_REQUEST) {
                    // TODO(capture): the watch may include its own clock in this payload; until a
                    // capture proves the field layout, drift stays 0 (analysis/02_ble_protocol.md §11).
                    onLog("watch asked for the time (payload ${packet.data.size} B)")
                    val seq = nextSequence()
                    writeChunk(
                        FrameCodec.encode(
                            PacketCodec.encode(
                                WatchProtocol.CMD_TIME,
                                WatchProtocol.KEY_TIME_SET,
                                OraimoTime.encodeMinutePrecision(LocalDateTime.now()),
                            ),
                            seq, encrypted, key, iv,
                        )
                    )
                    continue
                }
                incoming.add(packet)
            }
        }
    }
}
