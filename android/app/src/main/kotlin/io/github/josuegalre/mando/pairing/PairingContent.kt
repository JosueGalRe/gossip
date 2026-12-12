package io.github.josuegalre.mando.pairing

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.josuegalre.mando.ui.PrimaryAction
import io.github.josuegalre.mando.ui.SettingsGroup
import io.github.josuegalre.mando.ui.SettingsMenuRow

@Composable
internal fun PairingMethods(onScan: () -> Unit, onShow: () -> Unit, onCode: () -> Unit) {
    SettingsGroup {
        SettingsMenuRow("Scan a QR code", "Scan the other screen", Icons.Default.QrCodeScanner, onClick = onScan)
        SettingsMenuRow("Show my QR code", "Let the other device scan", Icons.Default.QrCode, onClick = onShow)
        SettingsMenuRow("Pair with a code", "8 characters, no camera", Icons.Default.Keyboard, onClick = onCode)
    }
}

internal fun Activity.switchToCodePairing() {
    // The onboarding launcher must receive the result even when we leave the QR flow.
    startActivity(Intent(this, CodePairActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT))
    finish()
}

@Composable
internal fun PairingProgress(message: String) {
    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularWavyProgressIndicator(Modifier.size(32.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PairingCodeDisplay(code: String, instruction: String) {
    Surface(shape = MaterialTheme.shapes.extraLargeIncreased, color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineLargeEmphasized,
                textAlign = TextAlign.Center)
            Text(instruction, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        }
    }
    PairingProgress("Waiting for the other device…")
}

@Composable
internal fun PairingCodeField(
    value: String, onChange: (String) -> Unit, numeric: Boolean, valid: Boolean, onSubmit: (() -> Unit)? = null
) {
    val focus = remember { FocusRequester() }
    val length = value.count { !it.isWhitespace() && it != '-' }
    val error = !valid && length >= (if (numeric) 6 else 8)
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
        shape = MaterialTheme.shapes.large,
        textStyle = MaterialTheme.typography.headlineSmallEmphasized.copy(fontFamily = FontFamily.Monospace),
        label = { Text(if (numeric) "6-digit verification code" else "8-character pairing code") },
        supportingText = {
            if (error) Text(if (numeric) "The codes don’t match. Check the other screen." else "Use 8 letters or digits, excluding I, O, 0 and 1.")
        },
        singleLine = true, isError = error,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Ascii,
            imeAction = ImeAction.Done
        ),
        keyboardActions = if (onSubmit == null) KeyboardActions.Default else KeyboardActions(onDone = { if (valid) onSubmit() })
    )
    LaunchedEffect(focus) { focus.requestFocus() }
}

@Composable
internal fun PairingFailure(reason: String, onRetry: () -> Unit) {
    Text("Couldn’t pair", style = MaterialTheme.typography.titleLarge)
    Text(reason, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    PrimaryAction("Try again", onClick = onRetry)
}
