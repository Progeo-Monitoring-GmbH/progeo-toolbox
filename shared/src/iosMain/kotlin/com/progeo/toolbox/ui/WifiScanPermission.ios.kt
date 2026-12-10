package com.progeo.toolbox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/** iOS lets no app search for Wi-Fi networks. */
@Composable
actual fun rememberWifiScanPermission(onResult: (Boolean) -> Unit): () -> Unit {
    val callback by rememberUpdatedState(onResult)
    return remember { { callback(false) } }
}
