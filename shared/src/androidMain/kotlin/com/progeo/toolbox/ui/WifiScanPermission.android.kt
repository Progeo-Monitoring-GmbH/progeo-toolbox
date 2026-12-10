package com.progeo.toolbox.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.progeo.core.permission.hasPermission

/** Android 13+: NEARBY_WIFI_DEVICES (declared neverForLocation); before: fine location. */
private val WIFI_SCAN_PERMISSION =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

@Composable
actual fun rememberWifiScanPermission(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> callback(granted) }
    return {
        if (context.hasPermission(WIFI_SCAN_PERMISSION)) callback(true) else launcher.launch(WIFI_SCAN_PERMISSION)
    }
}
