package com.rad.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.rad.core.LinkMode

enum class RadioIssue(val buttonLabel: String, val subLabel: String) {
    NONE("", ""),
    BLUETOOTH_OFF("BT OFF", "TAP TO ENABLE"),
    WIFI_OFF("WIFI OFF", "TAP TO ENABLE"),
    LOCATION_OFF("LOC OFF", "TAP TO ENABLE"),
    MISSING_RADIO_PERMS("PERMS", "TAP TO GRANT"),
    MISSING_NOTIF_PERM("ALERTS", "TAP TO GRANT"),
}

object RadioChecks {

    fun hasPermission(context: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun hasMicPermission(context: Context): Boolean =
        hasPermission(context, Manifest.permission.RECORD_AUDIO)

    fun hasNotificationPermission(context: Context): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
    }

    fun hasBluetoothPermissions(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPermission(context, Manifest.permission.BLUETOOTH_SCAN) &&
                hasPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) &&
                hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun hasNearbyWifiPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            true
        }
    }

    fun hasLocationPermission(context: Context): Boolean {
        return hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    /** Returns the deduplicated set of runtime permissions relevant to this Android API level. */
    fun requiredRuntimePermissions(): Array<String> {
        val perms = linkedSetOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        // Location is required on API <= 32 for BLE/Nearby discovery and checked on older OS builds
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
            perms.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        return perms.toTypedArray()
    }

    fun isBluetoothEnabled(context: Context): Boolean {
        return try {
            val bm = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bm?.adapter ?: return false
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun isWifiEnabled(context: Context): Boolean {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                ?: return false
            wm.isWifiEnabled
        } catch (_: Exception) {
            false
        }
    }

    fun isLocationEnabled(context: Context): Boolean {
        return try {
            val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm.isLocationEnabled
            } else {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun canRunBleScan(context: Context): Boolean {
        if (!isBluetoothEnabled(context)) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPermission(context, Manifest.permission.BLUETOOTH_SCAN) &&
                hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            hasLocationPermission(context) && isLocationEnabled(context)
        }
    }

    fun canRunBleAdvertise(context: Context): Boolean {
        if (!isBluetoothEnabled(context)) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            true
        }
    }

    fun canRunNearby(context: Context): Boolean {
        if (!isBluetoothEnabled(context)) return false
        if (!isWifiEnabled(context)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!hasBluetoothPermissions(context)) return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!hasNearbyWifiPermission(context)) return false
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            if (!hasLocationPermission(context) || !isLocationEnabled(context)) return false
        }
        return true
    }

    /** Computes the highest-priority actionable radio or permission issue for the active LinkMode. */
    fun detectIssue(context: Context, mode: LinkMode): RadioIssue {
        val needsBt = mode.usesBle || mode.usesNearby
        val needsWifi = mode.usesWifi || mode.usesNearby

        if (needsBt && !hasBluetoothPermissions(context)) {
            return RadioIssue.MISSING_RADIO_PERMS
        }
        if (mode.usesNearby && !hasNearbyWifiPermission(context)) {
            return RadioIssue.MISSING_RADIO_PERMS
        }
        if (needsBt && Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2 && !hasLocationPermission(context)) {
            return RadioIssue.MISSING_RADIO_PERMS
        }
        if (needsBt && !isBluetoothEnabled(context)) {
            return RadioIssue.BLUETOOTH_OFF
        }
        if (needsWifi && !isWifiEnabled(context)) {
            return RadioIssue.WIFI_OFF
        }
        if (needsBt && Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2 && !isLocationEnabled(context)) {
            return RadioIssue.LOCATION_OFF
        }
        if (!hasNotificationPermission(context)) {
            return RadioIssue.MISSING_NOTIF_PERM
        }
        return RadioIssue.NONE
    }

    fun buildEnableBluetoothIntent(): Intent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)

    fun buildWifiSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
    }

    fun buildLocationSettingsIntent(): Intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
}
