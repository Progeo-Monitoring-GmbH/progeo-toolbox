package com.progeo.toolbox.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.progeo.core.permission.hasPermission

/**
 * Android hands out Wi-Fi scan results only with precise location (also on Android 13+, where
 * "nearby devices" is not enough). Coarse is asked along, as Android 12+ requires; the user may
 * grant only "approximate", which does not do.
 */
@Composable
actual fun rememberWifiScanPermission(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        callback(result[Manifest.permission.ACCESS_FINE_LOCATION] == true)
    }
    return {
        if (context.hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            callback(true)
        } else {
            launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
}
