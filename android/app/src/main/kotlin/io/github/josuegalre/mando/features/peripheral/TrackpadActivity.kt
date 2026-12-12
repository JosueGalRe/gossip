// Modified for Mando from vmd1/gossip.
package io.github.josuegalre.mando.features.peripheral

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import io.github.josuegalre.mando.crypto.IdentityKeyStore
import io.github.josuegalre.mando.transport.TransportManagerHolder
import io.github.josuegalre.mando.ui.MandoCursor
import io.github.josuegalre.mando.ui.connectedKeyShape
import io.github.josuegalre.mando.ui.padDots
import io.github.josuegalre.mando.ui.theme.ConnectTheme
import io.github.josuegalre.mando.ui.theme.warningInk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Uses this phone as a Mac's trackpad and keyboard. One finger moves the pointer, a tap clicks, a two-finger tap
 * right-clicks, two fingers scroll; the keyboard button opens the soft keyboard and a row of keys covers Esc, Tab and
 * the arrows. The Mac must enable “Phone as trackpad & keyboard” and allow Mando to control it.
 */
class TrackpadActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sender: PeripheralInputSender? = null
    private val handler = Handler(Looper.getMainLooper())
    private val flusher = object : Runnable {
        override fun run() { sender?.flush(); handler.postDelayed(this, FLUSH_MS) }
    }

    // Gesture state
    private var lastX = 0f; private var lastY = 0f
    private var downX = 0f; private var downY = 0f; private var downTime = 0L
    private var moved = false; private var maxPointers = 0
    private var lastTapTime = 0L; private var dragging = false

    private lateinit var input: EditText
    private var problem by mutableStateOf<String?>(null)
    private var suppress = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val macId = intent.getStringExtra(EXTRA_DEVICE_ID)
        val name = intent.getStringExtra(EXTRA_DEVICE_NAME) ?: "Mac"
        val transport = TransportManagerHolder.instance
        if (macId == null || transport == null) {
            Toast.makeText(this, "Mando isn't running.", Toast.LENGTH_LONG).show(); finish(); return
        }
        sender = PeripheralInputSender(transport, IdentityKeyStore.getInstance(this).deviceId, macId, scope)

        input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(SENTINEL); setSelection(1)
            isSaveEnabled = false
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            alpha = 0f
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun afterTextChanged(s: Editable?) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (suppress || s == null) return
                    val typed = if (count > 0) s.subSequence(start, start + count).toString() else ""
                    val deleted = (before - count).coerceAtLeast(0)
                    repeat(deleted) { sender?.key("backspace") }
                    if (typed.isNotEmpty() && count >= before) {
                        for (part in typed.split("\n").withIndex()) {
                            if (part.index > 0) sender?.key("return")
                            sender?.text(part.value.replace(SENTINEL, ""))
                        }
                    }
                    if (!s.startsWith(SENTINEL) || s.length > 400) resetInput()
                }
            })
            setOnEditorActionListener { _, _, _ -> sender?.key("return"); true }
        }

        watchStatus(transport, macId, name)
        setContent {
            ConnectTheme {
                Surface(Modifier.fillMaxSize()) { Trackpad(name) }
            }
        }
        handler.post(flusher)
    }

    private fun showKeyboard() {
        input.requestFocus()
        WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime())
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun Trackpad(name: String) {
        val colors = MaterialTheme.colorScheme
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { finish() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleLargeEmphasized)
                FilledIconButton(onClick = ::showKeyboard, shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.width(64.dp)) { Icon(Icons.Default.Keyboard, "Keyboard") }
            }
            problem?.let {
                Text(it, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = warningInk,
                    style = MaterialTheme.typography.bodyMedium)
            }
            Surface(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                shape = MaterialTheme.shapes.extraExtraLarge, color = colors.surfaceContainer) {
                BoxWithConstraints(Modifier.padDots(colors.primary).pointerInteropFilter(onTouchEvent = ::onPadTouch)
                    .semantics { contentDescription = "Trackpad" }, contentAlignment = Alignment.Center) {
                    if (maxHeight > 180.dp) {
                        Column(Modifier.padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MandoCursor(Modifier.size(72.dp), colors.primaryContainer, colors.onPrimaryContainer)
                            Text("Tap to click · Slide to move", style = MaterialTheme.typography.titleMediumEmphasized)
                            Text("Two fingers to scroll or right-click", style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                            Text("Double-tap and hold to drag", style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            AndroidView(factory = { input }, modifier = Modifier.size(1.dp))
            LaunchedEffect(Unit) {
                if (intent.getBooleanExtra(EXTRA_KEYBOARD, false)) input.post { showKeyboard() }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween, Alignment.CenterHorizontally)) {
                keys.forEachIndexed { index, (label, key) ->
                    FilledTonalButton(onClick = { sender?.key(key) }, shapes = connectedKeyShape(index, keys.size),
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = key },
                        contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(label, style = MaterialTheme.typography.titleMediumEmphasized)
                    }
                }
            }
        }
    }

    /** Shows why the trackpad won't work (feature off on the Mac, missing permission, Mac not connected) and keeps it current. */
    private fun watchStatus(transport: io.github.josuegalre.mando.transport.TransportManager, macId: String, macName: String) {
        fun refresh() {
            val connected = macId in transport.connectedDeviceIds.value || macId in transport.relayedDeviceIds.value ||
                macId in transport.meshReachableDeviceIds.value
            problem = TrackpadStatus.problem(macName, connected, transport.state(macId, TrackpadStatus.SLOT))
        }
        refresh()
        scope.launch {
            kotlinx.coroutines.flow.merge(
                transport.stateChanges.map { }, transport.connectedDeviceIds.map { }, transport.relayedDeviceIds.map { },
                transport.meshReachableDeviceIds.map { }
            ).collect { refresh() }
        }
    }

    private fun resetInput() {
        suppress = true
        input.setText(SENTINEL); input.setSelection(1)
        suppress = false
    }

    override fun onDestroy() {
        handler.removeCallbacks(flusher)
        sender?.flush(); sender?.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun onPadTouch(e: MotionEvent): Boolean {
        val s = sender ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x; lastY = e.y; downX = e.x; downY = e.y; downTime = e.eventTime
                moved = false; maxPointers = 1
                // A second tap shortly after a first one and then dragging is "tap-drag": hold the button.
                dragging = e.eventTime - lastTapTime < DOUBLE_TAP_MS
                if (dragging) s.button(0, true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                maxPointers = maxOf(maxPointers, e.pointerCount)
                lastX = avgX(e); lastY = avgY(e)
            }
            MotionEvent.ACTION_MOVE -> {
                val x = avgX(e); val y = avgY(e)
                if (hypot(x - downX, y - downY) > TAP_SLOP) moved = true
                val dx = x - lastX; val dy = y - lastY
                lastX = x; lastY = y
                if (e.pointerCount >= 2) s.addScroll(dx * SCROLL_GAIN, dy * SCROLL_GAIN)
                else s.addMove(accelerate(dx), accelerate(dy))
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Lifting one of two fingers: re-anchor on the remaining one so there is no jump.
                val keep = if (e.actionIndex == 0) 1 else 0
                if (keep < e.pointerCount) { lastX = e.getX(keep); lastY = e.getY(keep) }
            }
            MotionEvent.ACTION_UP -> {
                val quick = e.eventTime - downTime < TAP_MS
                if (dragging) {
                    s.button(0, false)
                    lastTapTime = 0
                } else if (!moved && quick) {
                    if (maxPointers >= 2) s.click(1) else { s.click(0); lastTapTime = e.eventTime }
                }
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) s.button(0, false)
        }
        return true
    }

    private fun avgX(e: MotionEvent) = (0 until e.pointerCount).map { e.getX(it) }.average().toFloat()
    private fun avgY(e: MotionEvent) = (0 until e.pointerCount).map { e.getY(it) }.average().toFloat()

    /** A gentle pointer acceleration curve: slow movements stay precise, fast ones cover the screen. */
    private fun accelerate(d: Float): Float {
        val a = abs(d)
        return d * (1.2f + minOf(a / 12f, 2.5f))
    }

    companion object {
        private const val EXTRA_DEVICE_ID = "deviceId"
        private const val EXTRA_DEVICE_NAME = "deviceName"
        private const val EXTRA_KEYBOARD = "keyboard"
        private val keys = listOf("esc" to "escape", "tab" to "tab", "←" to "left", "↑" to "up",
            "↓" to "down", "→" to "right", "⌫" to "backspace", "⏎" to "return")
        private const val SENTINEL = "​"
        private const val FLUSH_MS = 12L
        private const val TAP_MS = 250L
        private const val DOUBLE_TAP_MS = 300L
        private const val TAP_SLOP = 18f
        private const val SCROLL_GAIN = 0.8f

        fun start(context: Context, deviceId: String, deviceName: String, keyboard: Boolean = false) {
            context.startActivity(
                Intent(context, TrackpadActivity::class.java)
                    .putExtra(EXTRA_DEVICE_ID, deviceId).putExtra(EXTRA_DEVICE_NAME, deviceName)
                    .putExtra(EXTRA_KEYBOARD, keyboard)
            )
        }
    }
}
