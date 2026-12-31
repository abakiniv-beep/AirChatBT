package com.airchat.bt.ble

import android.Manifest
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.ScanRecord
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.airchat.bt.data.BleConstants
import java.io.ByteArrayOutputStream

data class ResolvedDevice(
    val displayName: String,
    val colorIndex: Int,
    val isAirChat: Boolean,
    val hint: String
)

object PermissionHelper {
    fun requiredPermissions(): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list += Manifest.permission.BLUETOOTH_SCAN
            list += Manifest.permission.BLUETOOTH_ADVERTISE
            list += Manifest.permission.BLUETOOTH_CONNECT
        } else {
            list += Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list += Manifest.permission.POST_NOTIFICATIONS
        }
        return list.toTypedArray()
    }

    private fun granted(ctx: Context, perm: String): Boolean =
        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    fun hasScan(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) granted(ctx, Manifest.permission.BLUETOOTH_SCAN)
        else granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasConnect(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)
        else true

    fun hasAdvertise(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) granted(ctx, Manifest.permission.BLUETOOTH_ADVERTISE)
        else true

    fun hasNotifications(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) granted(ctx, Manifest.permission.POST_NOTIFICATIONS)
        else true

    fun hasAudio(ctx: Context): Boolean = granted(ctx, Manifest.permission.RECORD_AUDIO)

    fun hasAllCore(ctx: Context): Boolean = hasScan(ctx) && hasConnect(ctx) && hasAdvertise(ctx)
}

object DeviceNameResolver {
    private val manufacturerMap = mapOf(
        0x004C to "Apple", 0x0075 to "Samsung", 0x038F to "Xiaomi", 0x00E0 to "Google",
        0x012D to "Sony", 0x0057 to "JBL / Harman", 0x009E to "Bose", 0x027D to "Huawei",
        0x0171 to "Amazon", 0x0006 to "Microsoft", 0x0087 to "Garmin", 0x0157 to "Amazfit",
        0x0310 to "OnePlus", 0x0046 to "MediaTek", 0x000A to "Qualcomm", 0x000F to "Broadcom",
        0x0059 to "Nordic", 0x02E5 to "Espressif", 0x01DA to "Logitech", 0x00D2 to "Dialog"
    )

    fun encodeAdvPayload(colorIndex: Int, nickname: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(colorIndex and 0xFF)
        var used = 0
        val clean = nickname.trim().ifEmpty { "AirChat User" }
        var i = 0
        while (i < clean.length) {
            val cp = clean.codePointAt(i)
            val charBytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
            if (used + charBytes.size > 20) break
            out.write(charBytes)
            used += charBytes.size
            i += Character.charCount(cp)
        }
        return out.toByteArray()
    }

    fun decodeAdvPayload(bytes: ByteArray?): Pair<Int, String>? {
        if (bytes == null || bytes.size < 2) return null
        val color = bytes[0].toInt() and 0xFF
        val name = String(bytes, 1, bytes.size - 1, Charsets.UTF_8).trim()
        return if (name.isNotEmpty()) color to name else null
    }

    fun resolve(device: BluetoothDevice, scanRecord: ScanRecord?, hasConnect: Boolean): ResolvedDevice {
        val serviceDataUuid = ParcelUuid(BleConstants.SERVICE_DATA_UUID)
        val appServiceUuid = ParcelUuid(BleConstants.SERVICE_UUID)
        val isAppByUuid = scanRecord?.serviceUuids?.contains(appServiceUuid) == true
        val advProfile = decodeAdvPayload(scanRecord?.getServiceData(serviceDataUuid))

        if (isAppByUuid || advProfile != null) {
            val tail = shortMac(device.address)
            val fallbackName = readSystemName(device, scanRecord, hasConnect) ?: "AirChat • $tail"
            return ResolvedDevice(
                displayName = advProfile?.second ?: fallbackName,
                colorIndex = advProfile?.first ?: (device.address.hashCode().ushr(1) % 8),
                isAirChat = true,
                hint = "AirChat BT • в сети"
            )
        }

        val sysName = readSystemName(device, scanRecord, hasConnect)
        val mfg = detectManufacturer(scanRecord)
        val clsLabel = readMajorClass(device, hasConnect)
        val tail = shortMac(device.address)

        val finalName = when {
            !sysName.isNullOrBlank() -> sysName
            mfg != null && clsLabel != null -> "$mfg $clsLabel • $tail"
            mfg != null -> "Устройство $mfg • $tail"
            clsLabel != null -> "$clsLabel • $tail"
            else -> "BT-устройство • $tail"
        }

        val hint = buildList {
            if (mfg != null) add(mfg)
            if (clsLabel != null) add(clsLabel)
            if (isEmpty()) add("Bluetooth LE")
        }.joinToString(" • ")

        return ResolvedDevice(
            displayName = finalName,
            colorIndex = device.address.hashCode().ushr(1) % 8,
            isAirChat = false,
            hint = hint
        )
    }

    private fun readSystemName(device: BluetoothDevice, scanRecord: ScanRecord?, hasConnect: Boolean): String? {
        val fromRecord = scanRecord?.deviceName?.trim()
        if (!fromRecord.isNullOrEmpty()) return fromRecord
        if (!hasConnect) return null
        return try {
            val alias = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) device.alias?.trim() else null
            if (!alias.isNullOrEmpty()) alias else device.name?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun detectManufacturer(scanRecord: ScanRecord?): String? {
        val data = scanRecord?.manufacturerSpecificData ?: return null
        for (i in 0 until data.size()) {
            val id = data.keyAt(i)
            manufacturerMap[id]?.let { return it }
        }
        return null
    }

    private fun readMajorClass(device: BluetoothDevice, hasConnect: Boolean): String? {
        if (!hasConnect) return null
        return try {
            when (device.bluetoothClass?.majorDeviceClass) {
                BluetoothClass.Device.Major.AUDIO_VIDEO -> "Аудио / Наушники"
                BluetoothClass.Device.Major.PHONE -> "Смартфон"
                BluetoothClass.Device.Major.COMPUTER -> "ПК / Ноутбук"
                BluetoothClass.Device.Major.WEARABLE -> "Часы / Браслет"
                BluetoothClass.Device.Major.PERIPHERAL -> "Аксессуар"
                BluetoothClass.Device.Major.HEALTH -> "Фитнес-гаджет"
                BluetoothClass.Device.Major.TOY -> "Гаджет"
                else -> null
            }
        } catch (_: SecurityException) {
            null
        }
    }

    private fun shortMac(address: String): String {
        val parts = address.split(":")
        return if (parts.size >= 2) "${parts[parts.lastIndex - 1]}:${parts.last()}" else address.takeLast(5)
    }
}
