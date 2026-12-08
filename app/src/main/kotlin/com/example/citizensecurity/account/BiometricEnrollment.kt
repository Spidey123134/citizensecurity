package com.example.citizensecurity.account

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.citizensecurity.R
import com.example.citizensecurity.domain.LocalAccount

@Composable
internal fun rememberBiometricAuthManager(): BiometricAuthManager? {
    val activity = LocalActivity.current as? FragmentActivity
    val owner = LocalLifecycleOwner.current
    val manager = remember(activity, owner) { activity?.let(::BiometricAuthManager) }
    DisposableEffect(manager, owner) {
        val observer = object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                manager?.cancel()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            manager?.cancel()
        }
    }
    return manager
}

@Composable
internal fun BiometricEnrollment(account: LocalAccount, isCurrentSession: () -> Boolean) {
    val manager = rememberBiometricAuthManager() ?: return
    var configured by remember(manager) { mutableStateOf(manager.isConfigured) }
    var pending by remember(manager) { mutableStateOf(false) }
    var message by remember(manager) { mutableStateOf<Int?>(null) }

    TextButton(
        onClick = {
            if (manager.isAvailable && isCurrentSession()) {
                pending = true
                manager.activate(account, isCurrentSession) { enabled ->
                    pending = false
                    configured = manager.isConfigured
                    message = if (enabled) R.string.biometric_enabled else R.string.biometric_activation_error
                }
            } else {
                message = R.string.biometric_unavailable
            }
        },
        modifier = Modifier.fillMaxWidth().testTag("biometric_activate"),
        enabled = !pending,
    ) {
        Text(stringResource(if (configured) R.string.biometric_reconfigure else R.string.biometric_activate))
    }
    if (configured) {
        TextButton(
            onClick = {
                if (isCurrentSession() && manager.deactivate()) {
                    configured = false
                    message = R.string.biometric_disabled
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("biometric_deactivate"),
            enabled = !pending,
        ) {
            Text(stringResource(R.string.biometric_deactivate))
        }
    }
    message?.let { label ->
        Text(
            stringResource(label),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
