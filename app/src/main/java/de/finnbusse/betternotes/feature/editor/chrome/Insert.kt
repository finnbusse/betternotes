package de.finnbusse.betternotes.feature.editor.chrome

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.emoji2.emojipicker.EmojiPickerView
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import de.finnbusse.betternotes.R
import de.finnbusse.betternotes.app.AppContainer
import de.finnbusse.betternotes.app.LocalAppContainer
import de.finnbusse.betternotes.core.model.TextPayload
import de.finnbusse.betternotes.core.ui.components.BnIcon
import de.finnbusse.betternotes.core.ui.components.BnListGroup
import de.finnbusse.betternotes.feature.pdf.ImportFailure
import de.finnbusse.betternotes.feature.pdf.ImportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Fills offered for sticky notes (soft, readable with dark text). */
internal val StickyColors = listOf(
    0xFFFFF1A8.toInt(),
    0xFFFFD9E1.toInt(),
    0xFFD9F2DE.toInt(),
    0xFFD8E8FF.toInt(),
    0xFFE9DEFA.toInt(),
    0xFFFFE3C4.toInt(),
)

/** A text box that starts as a sticky note: coloured fill, generous padding, rounded corners. */
internal fun stickyNotePayload(color: Int = StickyColors.first()): TextPayload =
    TextPayload(background = color, cornerRadius = 6f, padding = 12f, color = 0xFF1F1F1F.toInt())

/** An emoji placed as a large one-character text box. */
internal fun emojiPayload(emoji: String): TextPayload = TextPayload(text = emoji, fontSize = 48f, padding = 2f)

/**
 * Everything the "+" menu can insert. Emoji live in the sticker sheet (a tab next to the
 * stickers). [onScan] is null when Google Play services cannot provide the document scanner.
 */
internal class InsertActions(
    val onPhoto: () -> Unit,
    val onCamera: () -> Unit,
    val onSticker: () -> Unit,
    val onText: () -> Unit,
    val onPageText: () -> Unit,
    val onSticky: () -> Unit,
    val onPdf: () -> Unit,
    val onNewPage: () -> Unit,
    val onScan: (() -> Unit)? = null,
)

/**
 * Content of the "+" popover: a calm 3 x 3 grid of neutral tiles, one row each for pictures
 * (photo, camera, scan), writing, and the rest. Without the scanner the first row holds two
 * wider tiles, so the grid stays a complete rectangle.
 */
@Composable
internal fun InsertMenu(actions: InsertActions, paged: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.padding(12.dp).width(InsertGridWidth), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InsertTile(R.drawable.ms_image, stringResource(R.string.editor_insert_photo), actions.onPhoto)
            InsertTile(R.drawable.ms_photo_camera, stringResource(R.string.editor_insert_camera), actions.onCamera)
            actions.onScan?.let { InsertTile(R.drawable.ms_document_scanner, stringResource(R.string.canvas_insert_scan), it, enabled = paged) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InsertTile(R.drawable.ms_text_fields, stringResource(R.string.editor_insert_text), actions.onText)
            InsertTile(R.drawable.ms_article, stringResource(R.string.editor_insert_page_text), actions.onPageText, enabled = paged)
            InsertTile(R.drawable.ms_sticky_note_2, stringResource(R.string.editor_insert_sticky), actions.onSticky)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InsertTile(R.drawable.ms_add_reaction, stringResource(R.string.editor_insert_sticker), actions.onSticker)
            InsertTile(R.drawable.ms_picture_as_pdf, stringResource(R.string.editor_insert_pdf), actions.onPdf, enabled = paged)
            InsertTile(R.drawable.ms_note_add, stringResource(R.string.editor_insert_page), actions.onNewPage, enabled = paged)
        }
    }
}

/** Three 84 dp tiles and their two gaps. */
private val InsertGridWidth = 84.dp * 3 + 8.dp * 2

@Composable
private fun RowScope.InsertTile(@DrawableRes icon: Int, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .weight(1f)
            .height(76.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(ChromeDefaults.wellColor)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BnIcon(icon, null, Modifier.size(22.dp), if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.3f))
        Spacer(Modifier.height(6.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.3f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** Long-press menu on the canvas: paste and quick inserts at the touched position. */
@Composable
internal fun CanvasContextMenu(
    canPaste: Boolean,
    onPaste: () -> Unit,
    onText: () -> Unit,
    onSticky: () -> Unit,
    onImage: () -> Unit,
) {
    PopoverMenu(width = 232.dp) {
        BnListGroup {
            if (canPaste) MenuRow(stringResource(R.string.editor_paste), icon = R.drawable.ms_content_paste, onClick = onPaste)
            MenuRow(stringResource(R.string.editor_insert_text), icon = R.drawable.ms_text_fields, onClick = onText)
            MenuRow(stringResource(R.string.editor_insert_sticky), icon = R.drawable.ms_sticky_note_2, onClick = onSticky)
            MenuRow(stringResource(R.string.editor_insert_photo), icon = R.drawable.ms_image, onClick = onImage)
        }
    }
}

/**
 * What an insert was asked for: the notebook and the place in it. Pickers, the camera and the
 * scanner answer later, when another pane or page may be the active one; the answer goes here.
 */
internal data class InsertTarget(
    val docId: String,
    /** The page shown when it was asked; PDF pages go in after it. */
    val pageIndex: Int,
    /** Where on the canvas (px, canvas relative) a picture goes; null = the middle of the view. */
    val at: Offset? = null,
) {
    companion object {
        val Saver: Saver<InsertTarget?, Any> = listSaver(
            save = { target -> if (target == null) emptyList() else listOf(target.docId, target.pageIndex) + (target.at?.let { listOf(it.x, it.y) } ?: emptyList()) },
            restore = { v -> if (v.size < 2) null else InsertTarget(v[0] as String, v[1] as Int, if (v.size < 4) null else Offset(v[2] as Float, v[3] as Float)) },
        )
    }
}

/** System pickers behind the insert menu. [importProgress] is non-null while a PDF is being inserted. */
@Stable
internal class InsertLaunchers(
    /** Picks a photo for a place on the canvas (px, canvas relative; null = the middle of the view). */
    val pickPhoto: (at: Offset?) -> Unit,
    val takePhoto: () -> Unit,
    val pickPdf: () -> Unit,
    private val progress: () -> Float?,
    /** Scans a worksheet into PDF pages; null when the scanner is not available on this device. */
    val scan: (() -> Unit)? = null,
) {
    val importProgress: Float? get() = progress()
}

/**
 * Scans worksheets with the camera and hands back one PDF. The real one is the ML Kit document
 * scanner from Google Play services; tests provide a fake through [LocalWorksheetScanner].
 */
internal interface WorksheetScanner {
    /** False when this device cannot provide the scanner (no or outdated Google Play services). */
    fun isAvailable(context: Context): Boolean

    /**
     * Starts a scan from [activity]. The scanner's UI is launched through [launch]; a scanner
     * that needs no UI may deliver its PDF to [onPdf] directly. [onFailed] reports that it could
     * not be started.
     */
    fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, onPdf: (Uri) -> Unit, onFailed: () -> Unit)

    /** The scanned PDF in the result of the launched UI, or null (cancelled, nothing scanned). */
    fun pdfOf(result: ActivityResult): Uri?
}

/** The ML Kit document scanner: full mode (with cleanup filters), gallery import, up to 20 pages, as a PDF. */
internal object MlKitWorksheetScanner : WorksheetScanner {
    private const val PAGE_LIMIT = 20

    override fun isAvailable(context: Context): Boolean =
        runCatching { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS }.getOrDefault(false)

    override fun start(activity: Activity, launch: (IntentSenderRequest) -> Unit, onPdf: (Uri) -> Unit, onFailed: () -> Unit) {
        val options = GmsDocumentScannerOptions.Builder()
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .setGalleryImportAllowed(true)
            .setPageLimit(PAGE_LIMIT)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
            .build()
        GmsDocumentScanning.getClient(options).getStartScanIntent(activity)
            .addOnSuccessListener { sender -> launch(IntentSenderRequest.Builder(sender).build()) }
            .addOnFailureListener { onFailed() }
    }

    override fun pdfOf(result: ActivityResult): Uri? {
        if (result.resultCode != Activity.RESULT_OK) return null
        return GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf?.uri
    }
}

/** The worksheet scanner the insert menu uses (the ML Kit scanner; tests replace it). */
internal val LocalWorksheetScanner = staticCompositionLocalOf<WorksheetScanner> { MlKitWorksheetScanner }

/**
 * Registers the photo picker, the camera, the PDF picker and the scanner. Each remembers what it
 * was asked for (also across process death) and hands that back with its answer.
 *
 * @param target the notebook and page an insert started now is for
 * @param onImage a picked or captured image, ready for `EditorController.insertImage`
 * @param onPdfInserted [count] pages were inserted into the target's notebook, the first at index `firstIndex`
 * @param onMessage user-facing result of a PDF import (success or friendly failure)
 */
@Composable
internal fun rememberInsertLaunchers(
    target: () -> InsertTarget,
    onImage: (Uri, InsertTarget) -> Unit,
    onPdfInserted: (InsertTarget, firstIndex: Int, count: Int) -> Unit,
    onMessage: (String) -> Unit,
): InsertLaunchers {
    val app = LocalAppContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnImage by rememberUpdatedState(onImage)
    val currentOnMessage by rememberUpdatedState(onMessage)
    val currentOnPdfInserted by rememberUpdatedState(onPdfInserted)
    val currentTarget by rememberUpdatedState(target)
    var progress by remember { mutableStateOf<Float?>(null) }
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    var photoTarget by rememberSaveable(stateSaver = InsertTarget.Saver) { mutableStateOf(null) }
    var cameraTarget by rememberSaveable(stateSaver = InsertTarget.Saver) { mutableStateOf(null) }
    var pdfTarget by rememberSaveable(stateSaver = InsertTarget.Saver) { mutableStateOf(null) }
    var scanTarget by rememberSaveable(stateSaver = InsertTarget.Saver) { mutableStateOf(null) }
    val noCamera = stringResource(R.string.editor_insert_camera_missing)
    val failures = mapOf(
        ImportFailure.PASSWORD_PROTECTED to importFailureMessage(ImportFailure.PASSWORD_PROTECTED),
        ImportFailure.UNREADABLE to importFailureMessage(ImportFailure.UNREADABLE),
        ImportFailure.IO to importFailureMessage(ImportFailure.IO),
    )

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val asked = photoTarget ?: currentTarget()
        photoTarget = null
        if (uri != null) currentOnImage(uri, asked)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val path = cameraFile
        val asked = cameraTarget ?: currentTarget()
        cameraFile = null
        cameraTarget = null
        if (saved && path != null) {
            currentOnImage(FileProvider.getUriForFile(context, context.packageName + ".files", File(path)), asked)
        } else if (path != null) {
            File(path).delete()
        }
    }
    val importing = stringResource(R.string.editor_pdf_importing)
    // PDF pages (picked or scanned) go in after the page they were asked for through the PDF import.
    // The scanner's own PDF is a temporary file: it goes once its pages are in (or could not be).
    fun insertPdf(uri: Uri, asked: InsertTarget, scanned: Boolean = false) {
        if (progress != null) {
            // one import at a time: say so rather than dropping the pages silently
            if (scanned) discardScan(app, context, uri)
            currentOnMessage(importing)
            return
        }
        // on the main thread whatever dispatcher the composition uses: the result moves the editor
        scope.launch(Dispatchers.Main.immediate) {
            val position = asked.pageIndex + 1
            progress = 0f
            var scan: File? = null
            val result = try {
                // The import never reads the app's private files by path: a scan the scanner left
                // in the cache is handed over through the app's own FileProvider instead.
                val source = if (!scanned) uri else withContext(Dispatchers.IO) {
                    scanCacheFile(context, uri)?.let { file ->
                        val shared = shareableScan(context, file)
                        scan = shared ?: file
                        shared?.let { FileProvider.getUriForFile(context, context.packageName + ".files", it) }
                    } ?: uri
                }
                app.pdfImporter.insertIntoDocument(asked.docId, position, source) { progress = it }
            } finally {
                progress = null
                scan?.let { discardScanFile(app, it) }
            }
            when (result) {
                is ImportResult.Success -> currentOnPdfInserted(asked, position, result.pageCount)
                is ImportResult.Failed -> currentOnMessage(failures.getValue(result.reason))
            }
        }
    }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val asked = pdfTarget ?: currentTarget()
        pdfTarget = null
        if (uri != null) insertPdf(uri, asked)
    }
    val scanner = LocalWorksheetScanner.current
    // Asking Google Play services takes a binder call: never on the main thread while composing.
    // The scan tile shows once the answer is known (and yes).
    val scanAvailable by produceState(false, scanner) {
        value = if (scanner === MlKitWorksheetScanner) app.documentScannerAvailable.await() else scanner.isAvailable(context)
    }
    val noScanner = stringResource(R.string.canvas_scan_failed)
    val scanned = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val asked = scanTarget ?: currentTarget()
        scanTarget = null
        scanner.pdfOf(result)?.let { insertPdf(it, asked, scanned = true) }
    }
    return remember(photo, camera, pdf, scanned, scanAvailable) {
        InsertLaunchers(
            pickPhoto = { at ->
                photoTarget = currentTarget().copy(at = at)
                photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            takePhoto = {
                val file = File(app.files.exportsDir, "camera_${System.currentTimeMillis()}.jpg")
                cameraFile = file.absolutePath
                cameraTarget = currentTarget()
                try {
                    camera.launch(FileProvider.getUriForFile(context, context.packageName + ".files", file))
                } catch (e: ActivityNotFoundException) {
                    cameraFile = null
                    currentOnMessage(noCamera)
                }
            },
            pickPdf = {
                pdfTarget = currentTarget()
                pdf.launch(arrayOf("application/pdf"))
            },
            progress = { progress },
            scan = if (!scanAvailable) null else {
                {
                    val activity = context.findActivity()
                    if (activity == null) {
                        currentOnMessage(noScanner)
                    } else {
                        // The scanner takes a moment to open: what it is for is settled now.
                        val asked = currentTarget()
                        scanTarget = asked
                        scanner.start(
                            activity,
                            launch = { request ->
                                try {
                                    scanned.launch(request)
                                } catch (e: ActivityNotFoundException) {
                                    currentOnMessage(noScanner)
                                }
                            },
                            onPdf = { insertPdf(it, asked, scanned = true) },
                            onFailed = { currentOnMessage(noScanner) },
                        )
                    }
                }
            },
        )
    }
}

/**
 * Deletes the scanner's PDF at [uri] once it is no longer needed, but only a file inside the
 * app's cache: whatever else a scanner might hand back is not ours to delete.
 */
internal fun discardScan(app: AppContainer, context: Context, uri: Uri): Job? {
    if (uri.scheme != "file" || uri.path == null) return null
    return app.scope.launch(Dispatchers.IO) { scanCacheFile(context, uri)?.delete() }
}

private fun discardScanFile(app: AppContainer, file: File) {
    app.scope.launch(Dispatchers.IO) { file.delete() }
}

/** The file at a `file:` [uri] when it lies inside the app's cache (where the scanner writes), else null. Disk access. */
private fun scanCacheFile(context: Context, uri: Uri): File? = runCatching {
    if (uri.scheme != "file") return null
    val cache = context.cacheDir.canonicalFile
    val file = File(uri.path ?: return null).canonicalFile
    file.takeIf { it.isFile && it != cache && it.toPath().startsWith(cache.toPath()) }
}.getOrNull()

/** Moves a scan into the cache folder the FileProvider shares (`scans/`); null when it cannot be moved. Disk access. */
private fun shareableScan(context: Context, file: File): File? {
    val dir = File(context.cacheDir, "scans").apply { mkdirs() }
    if (file.parentFile?.canonicalFile == dir.canonicalFile) return file
    val target = File(dir, file.name)
    return target.takeIf { file.renameTo(it) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** The emoji grid (androidx.emoji2), also the "Emoji" tab of the sticker sheet. */
@Composable
internal fun EmojiPicker(onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val currentOnPick by rememberUpdatedState(onPick)
    AndroidView(
        factory = { context ->
            EmojiPickerView(context).apply {
                emojiGridColumns = 9
                setOnEmojiPickedListener { item -> currentOnPick(item.emoji) }
            }
        },
        modifier = modifier.fillMaxWidth().height(420.dp).padding(horizontal = 12.dp),
    )
}
