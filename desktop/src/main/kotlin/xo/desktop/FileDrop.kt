package xo.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import java.io.File
import java.net.URI

/** Accepts files and folders dragged from Explorer. [onHover] drives the visual feedback. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun Modifier.fileDrop(enabled: Boolean, onHover: (Boolean) -> Unit, onFiles: (List<File>) -> Unit): Modifier {
    if (!enabled) return this
    val target = remember(onFiles) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) = onHover(true)
            override fun onExited(event: DragAndDropEvent) = onHover(false)
            override fun onEnded(event: DragAndDropEvent) = onHover(false)
            override fun onDrop(event: DragAndDropEvent): Boolean {
                onHover(false)
                val data = event.dragData() as? DragData.FilesList ?: return false
                val files = data.readFiles().mapNotNull { runCatching { File(URI(it)) }.getOrNull() }.filter { it.exists() }
                if (files.isEmpty()) return false
                onFiles(files)
                return true
            }
        }
    }
    return this.dragAndDropTarget(shouldStartDragAndDrop = { it.dragData() is DragData.FilesList }, target = target)
}
