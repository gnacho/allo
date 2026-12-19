package dev.ocrm.app

import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.ocrm.data.DesktopPlatform

/** Phone-sized window for working on the screens without an emulator. */
fun main() = application {
    val ocrm = remember { DesktopPlatform.ocrm() }
    val nav = remember { Navigator() }
    val actions = remember {
        object : PlatformActions {
            override var lockEnabled = false
        }
    }
    Window(onCloseRequest = ::exitApplication, title = "Contactos", state = rememberWindowState(size = DpSize(400.dp, 820.dp))) {
        App(ocrm, actions, nav)
    }
}
