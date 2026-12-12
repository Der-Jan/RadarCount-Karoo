package io.github.aryeh95.radarcount.engine

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

internal object RearVueBluetooth {
    val permission: String? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Manifest.permission.BLUETOOTH_CONNECT
    } else null

    fun hasPermission(context: Context): Boolean =
        permission == null || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun missingPairingPermissions(context: Context): Array<String> {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return permissions.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()
    }

    private fun String?.isRearVueName() = this?.contains("RearVue", ignoreCase = true) == true

    @SuppressLint("MissingPermission")
    fun pairedRadars(context: Context): List<BluetoothDevice> {
        if (!hasPermission(context)) return emptyList()
        return runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
                .filter { it.name.isRearVueName() }
                .sortedBy { it.address }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    suspend fun findRadar(context: Context): BluetoothDevice? = withTimeoutOrNull(12_000) {
        callbackFlow {
            val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
                ?: throw IOException("Bluetooth scanner unavailable")
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    if (result.scanRecord?.deviceName.isRearVueName() || result.device.name.isRearVueName()) {
                        trySend(result.device)
                    }
                }

                override fun onScanFailed(errorCode: Int) {
                    close(IOException("RearVue scan failed ($errorCode)"))
                }
            }
            val filters = listOf(garmin("3200"), standard("fe1f")).map {
                ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build()
            }
            scanner.startScan(filters, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            awaitClose { runCatching { scanner.stopScan(callback) } }
        }.first()
    }

    @SuppressLint("MissingPermission")
    suspend fun bond(device: BluetoothDevice): Boolean {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return true
        if (device.bondState == BluetoothDevice.BOND_NONE && !device.createBond()) return false
        return withTimeoutOrNull(35_000) {
            var bondingObserved = false
            var state = device.bondState
            while (state != BluetoothDevice.BOND_BONDED && !(bondingObserved && state == BluetoothDevice.BOND_NONE)) {
                if (state == BluetoothDevice.BOND_BONDING) bondingObserved = true
                delay(250)
                state = device.bondState
            }
            state == BluetoothDevice.BOND_BONDED
        } ?: false
    }

    @SuppressLint("MissingPermission")
    suspend fun stream(
        context: Context,
        address: String,
        readLightMode: suspend () -> RearVueLightMode?,
        saveLightMode: suspend (RearVueLightMode) -> Unit,
        onStage: (String) -> Unit,
        onBatteryPercent: (Int) -> Unit,
        onLightControl: (RearVueLightControl?) -> Unit,
        onPacket: (RearVuePacket) -> Unit
    ) {
        onStage("Bluetooth connection")
        if (!hasPermission(context)) throw IOException("Bluetooth access is required")
        val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter
        val radar = bluetooth?.bondedDevices?.firstOrNull { it.address == address }
            ?: throw IOException("RearVue 820 is unavailable in paired Bluetooth devices")
        val link = Link()
        val gatt = radar.connectGatt(context, false, link, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("Unable to open RearVue GATT")
        try {
            val control = link.start(gatt, onStage)
            val light = link.lightControl(gatt, control, saveLightMode)
            onStage("Waiting for V2 radar data")
            coroutineScope {
                launch { link.batteryPercent.filterNotNull().collect { onBatteryPercent(it) } }
                var firstFrame = true
                while (true) {
                    // Only a target or clear frame confirms that the traffic stream is still live.
                    val traffic = withTimeoutOrNull(5_000) {
                        var decoded: RearVuePacket?
                        do {
                            decoded = RearVuePacket.decode(link.measurements.receive())
                            if (decoded is RearVuePacket.RiderSpeed) onPacket(decoded)
                        } while (decoded !is RearVuePacket.Targets)
                        decoded
                    } ?: throw IOException("No RearVue V2 target or clear frames")
                    onPacket(traffic)
                    if (firstFrame) {
                        firstFrame = false
                        launch {
                            try {
                                val mode = readLightMode()
                                if (mode != null) link.restoreLightMode(gatt, control, light, mode)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("RearVueBluetooth", "Could not restore the RearVue light mode", e)
                            }
                            onLightControl(light)
                        }
                    }
                }
            }
        } finally {
            onLightControl(null)
            link.close(IOException("RearVue Bluetooth connection closed"))
            gatt.close()
        }
    }

    private fun garmin(suffix: String) = UUID.fromString("6a4e$suffix-667b-11e3-949a-0800200c9a66")
    private fun standard(suffix: String) = UUID.fromString("0000$suffix-0000-1000-8000-00805f9b34fb")

    private val batteryUuid = standard("2a19")
    private val controlUuid = garmin("2f11")
    private val lightStateUuid = garmin("2f14")
    private val measurementUuid = garmin("3204")
    private val replyUuid = garmin("2811")
    private val subscriptionUuid = standard("2902")

    private enum class Operation { CONNECT, MTU, DISCOVER, SUBSCRIBE, READ, WRITE }

    private data class Completion(val operation: Operation, val status: Int, val characteristic: UUID?)

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private class Link : BluetoothGattCallback() {
        val batteryPercent = MutableStateFlow<Int?>(null)
        private val operations = Channel<Completion>(Channel.UNLIMITED)
        private val lightCommands = Mutex()
        private var lightWriteFailed = false
        private var lightStateSubscribed = false
        private val lightMode = MutableStateFlow<RearVueLightMode?>(null)
        private val lightReplies = Channel<ByteArray>(8, BufferOverflow.DROP_OLDEST)
        private val replies = Channel<ByteArray>(64, BufferOverflow.DROP_OLDEST)
        val measurements = Channel<ByteArray>(64, BufferOverflow.DROP_OLDEST)

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when {
                status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED ->
                    complete(Operation.CONNECT, status)
                status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED -> {
                    close(IOException("RearVue GATT disconnected (status $status)"))
                }
            }
        }

        fun close(error: IOException) {
            operations.close(error)
            replies.close(error)
            lightReplies.close(error)
            measurements.close(error)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) =
            complete(Operation.MTU, if (status == BluetoothGatt.GATT_SUCCESS && mtu < 66) -1 else status)

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = complete(Operation.DISCOVER, status)

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == subscriptionUuid) {
                complete(Operation.SUBSCRIBE, status, descriptor.characteristic?.uuid)
            }
        }

        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            onRead(characteristic.uuid, characteristic.value, status)

        override fun onCharacteristicRead(
            gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int
        ) = onRead(characteristic.uuid, value, status)

        private fun onRead(uuid: UUID, value: ByteArray?, status: Int) {
            if (uuid == batteryUuid && status == BluetoothGatt.GATT_SUCCESS && value != null) reportBattery(value)
            complete(Operation.READ, status, uuid)
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            complete(Operation.WRITE, status, characteristic.uuid)

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.copyOf()?.let { notify(characteristic.uuid, it) }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray
        ) = notify(characteristic.uuid, value)

        private fun notify(uuid: UUID, value: ByteArray) {
            when (uuid) {
                batteryUuid -> reportBattery(value)
                controlUuid -> lightReplies.trySend(value)
                lightStateUuid -> RearVueLightMode.decodeState(value)?.let { lightMode.value = it.mode }
                measurementUuid -> measurements.trySend(value)
                replyUuid -> replies.trySend(value)
            }
        }

        private fun reportBattery(value: ByteArray) {
            RearVueBattery.decode(value)?.let { batteryPercent.value = it }
        }

        private fun complete(operation: Operation, status: Int, characteristic: UUID? = null) {
            operations.trySend(Completion(operation, status, characteristic))
        }

        private suspend fun await(operation: Operation, target: UUID? = null) {
            val timeoutMs = when (operation) {
                Operation.CONNECT, Operation.SUBSCRIBE -> 12_000L
                else -> 5_000L
            }
            val result = withTimeoutOrNull(timeoutMs) {
                var response: Completion
                do {
                    response = operations.receive()
                } while (response.operation != operation || response.characteristic != target)
                response.status
            }
            val description = if (target == null) operation.name else "$operation ${target.toString().substring(4, 8)}"
            when (result) {
                BluetoothGatt.GATT_SUCCESS -> return
                null -> throw IOException("Timed out during $description")
                BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ->
                    throw IOException("$description requires Bluetooth authentication (GATT $result)")
                BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION ->
                    throw IOException("$description requires Bluetooth encryption (GATT $result)")
                else -> throw IOException("$description failed (GATT status $result)")
            }
        }

        private fun characteristic(gatt: BluetoothGatt, service: UUID, uuid: UUID): BluetoothGattCharacteristic =
            gatt.getService(service)?.getCharacteristic(uuid)
                ?: throw IOException("RearVue characteristic $uuid is missing")

        private suspend fun subscribe(
            gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray
        ) {
            val descriptor = characteristic.getDescriptor(subscriptionUuid)
                ?: throw IOException("RearVue notification descriptor is missing")
            check(gatt.setCharacteristicNotification(characteristic, true)) {
                "Android rejected notifications for ${characteristic.uuid}"
            }
            val submitted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val status = gatt.writeDescriptor(descriptor, value)
                check(status == BluetoothStatusCodes.SUCCESS) {
                    "Android rejected subscription for ${characteristic.uuid} (status $status)"
                }
                true
            } else {
                descriptor.setValue(value) && gatt.writeDescriptor(descriptor)
            }
            check(submitted) { "Android rejected subscription for ${characteristic.uuid}" }
            await(Operation.SUBSCRIBE, characteristic.uuid)
        }

        private suspend fun read(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            check(gatt.readCharacteristic(characteristic)) { "Android rejected read for ${characteristic.uuid}" }
            await(Operation.READ, characteristic.uuid)
        }

        fun lightControl(
            gatt: BluetoothGatt,
            control: BluetoothGattCharacteristic,
            saveLightMode: suspend (RearVueLightMode) -> Unit
        ) = RearVueLightControl(
            availableModes = {
                lightCommands.withLock {
                    while (lightReplies.tryReceive().isSuccess) Unit
                    writeLight(gatt, control, RearVueLightMode.cycleRequest())
                    withTimeoutOrNull(3_000) {
                        var modes: List<RearVueLightSlot>?
                        do {
                            modes = RearVueLightMode.decodeCycle(lightReplies.receive())
                        } while (modes == null)
                        modes
                    }?.takeIf { it.isNotEmpty() } ?: throw IOException("RearVue did not report its light modes")
                }
            },
            observeMode = {
                lightCommands.withLock {
                    if (!lightStateSubscribed) {
                        val state = characteristic(gatt, garmin("2f00"), lightStateUuid)
                        // Finish the GATT operation even if the Light tab closes.
                        withContext(NonCancellable) {
                            subscribe(gatt, state, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                            lightStateSubscribed = true
                        }
                    }
                }
            },
            currentMode = lightMode.asStateFlow(),
            setMode = { slot ->
                lightCommands.withLock {
                    // Finish the write and remember it if the user leaves the tab during the command.
                    withContext(NonCancellable) {
                        writeLight(gatt, control, slot.selectCommand())
                        saveLightMode(slot.mode)
                    }
                }
            }
        )

        suspend fun restoreLightMode(
            gatt: BluetoothGatt,
            control: BluetoothGattCharacteristic,
            light: RearVueLightControl,
            mode: RearVueLightMode
        ) {
            val slot = light.availableModes().firstOrNull { it.mode == mode } ?: return
            try {
                light.observeMode()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("RearVueBluetooth", "Could not observe the RearVue light mode", e)
            }
            lightCommands.withLock { writeLight(gatt, control, slot.selectCommand()) }
        }

        private suspend fun writeLight(gatt: BluetoothGatt, control: BluetoothGattCharacteristic, value: ByteArray) {
            if (lightWriteFailed) throw IOException("Reconnect the radar to retry light control")
            val writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            val submitted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(control, value, writeType) == BluetoothStatusCodes.SUCCESS
            } else {
                control.writeType = writeType
                control.setValue(value) && gatt.writeCharacteristic(control)
            }
            if (!submitted) throw IOException("Android rejected RearVue light command")
            // Drain the pending write even if the user leaves Setup while Android is sending it.
            withContext(NonCancellable) {
                try {
                    await(Operation.WRITE, control.uuid)
                } catch (e: IOException) {
                    lightWriteFailed = true
                    throw e
                }
            }
        }

        suspend fun start(gatt: BluetoothGatt, onStage: (String) -> Unit): BluetoothGattCharacteristic {
            await(Operation.CONNECT)
            // Give the bonded LE link time to restore security before GATT setup.
            delay(300)
            onStage("GATT service discovery")
            check(gatt.discoverServices()) { "Android rejected service discovery" }
            await(Operation.DISCOVER)
            onStage("BLE packet size")
            check(gatt.requestMtu(247)) { "Android rejected MTU request" }
            await(Operation.MTU)
            delay(100)

            val config = garmin("2800")
            val tx = characteristic(gatt, config, garmin("2821"))
            val radar = characteristic(gatt, garmin("3200"), measurementUuid)
            val battery = characteristic(gatt, standard("180f"), batteryUuid)
            val control = characteristic(gatt, garmin("2f00"), controlUuid)
            onStage("RearVue AMV notifications")
            subscribe(gatt, characteristic(gatt, config, replyUuid), BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            onStage("RearVue control indication")
            subscribe(gatt, control, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
            delay(400)
            onStage("RearVue battery service")
            read(gatt, battery)
            delay(250)
            subscribe(gatt, battery, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            delay(400)

            onStage("RearVue AMV handshake")
            RearVueSession.enable(
                send = { message ->
                    tx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    check(tx.setValue(message) && gatt.writeCharacteristic(tx)) { "Android rejected AMV write" }
                    await(Operation.WRITE, tx.uuid)
                },
                receive = { replies.receive() }
            )

            onStage("RearVue V2 subscription")
            val deviceInfo = standard("180a")
            read(gatt, characteristic(gatt, deviceInfo, standard("2a24")))
            delay(140)
            subscribe(gatt, radar, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            delay(140)
            read(gatt, characteristic(gatt, deviceInfo, standard("2a26")))
            return control
        }
    }
}
