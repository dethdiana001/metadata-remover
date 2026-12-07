package com.example.metadataremover

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MetadataCleanerScreen()
                }
            }
        }
    }
}

enum class FileCategory { PHOTO, VIDEO, OFFICE_DOC, OTHER }

@Composable
fun MetadataCleanerScreen() {
    val context = LocalContext.current
    var sourceUri by remember { mutableStateOf<Uri?>(null) }
    var sourceName by remember { mutableStateOf("") }
    var mimeType by remember { mutableStateOf("*/*") }
    var category by remember { mutableStateOf(FileCategory.OTHER) }
    var isProcessing by remember { mutableStateOf(false) }
    var statusMessage by remember {
        mutableStateOf("Pick a photo, video, or Office document (.docx/.xlsx/.pptx) to create a metadata-free copy.")
    }

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { destUri ->
        val src = sourceUri
        if (src != null && destUri != null) {
            isProcessing = true
            statusMessage = "Stripping metadata..."
            processFile(
                context = context,
                sourceUri = src,
                destUri = destUri,
                category = category,
                onComplete = { success, msg ->
                    isProcessing = false
                    statusMessage = msg
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            sourceUri = uri
            val detectedMime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            val name = getDisplayName(context, uri)
            mimeType = detectedMime
            sourceName = name
            category = detectCategory(detectedMime, name)

            statusMessage = "Selected: $name\nType: $detectedMime\nChoose where to save the cleaned copy."
            saveLauncher.launch("clean_$name")
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Metadata Remover",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "100% Offline • Photos, Videos & Office Docs",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(24.dp))

        Card(
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = statusMessage,
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.bodyMedium
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        if (isProcessing) {
            CircularProgressIndicator()
        } else {
            Button(
                onClick = { pickLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Select File, Photo, or Video")
            }
        }
    }
}

fun getDisplayName(context: Context, uri: Uri): String {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && nameIndex >= 0) {
            return cursor.getString(nameIndex)
        }
    }
    return "file_${System.currentTimeMillis()}"
}

fun detectCategory(mime: String, fileName: String): FileCategory {
    val lower = fileName.lowercase()
    return when {
        mime.startsWith("image/") -> FileCategory.PHOTO
        mime.startsWith("video/") -> FileCategory.VIDEO
        lower.endsWith(".docx") || lower.endsWith(".xlsx") || lower.endsWith(".pptx") -> FileCategory.OFFICE_DOC
        else -> FileCategory.OTHER
    }
}

fun processFile(
    context: Context,
    sourceUri: Uri,
    destUri: Uri,
    category: FileCategory,
    onComplete: (Boolean, String) -> Unit
) {
    when (category) {
        FileCategory.PHOTO -> {
            val ok = stripPhotoExif(context, sourceUri, destUri)
            onComplete(ok, if (ok) "Photo EXIF & GPS tags stripped successfully." else "Failed to strip photo metadata.")
        }
        FileCategory.VIDEO -> {
            stripVideoMetadata(context, sourceUri, destUri, onComplete)
        }
        FileCategory.OFFICE_DOC -> {
            val ok = stripOfficeMetadata(context, sourceUri, destUri)
            onComplete(ok, if (ok) "Office document author & revision metadata removed." else "Failed to clean Office file.")
        }
        FileCategory.OTHER -> {
            onComplete(false, "Unsupported file format for automatic metadata removal (supported: Images, Videos, DOCX/XLSX/PPTX).")
        }
    }
}

fun stripPhotoExif(context: Context, sourceUri: Uri, destUri: Uri): Boolean {
    return try {
        val resolver = context.contentResolver
        resolver.openInputStream(sourceUri)?.use { input ->
            resolver.openOutputStream(destUri, "w")?.use { output ->
                input.copyTo(output)
            } ?: return false
        } ?: return false

        resolver.openFileDescriptor(destUri, "rw")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            val tagsToClear = listOf(
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
                ExifInterface.TAG_GPS_ALTITUDE,
                ExifInterface.TAG_GPS_ALTITUDE_REF,
                ExifInterface.TAG_GPS_TIMESTAMP,
                ExifInterface.TAG_GPS_DATESTAMP,
                ExifInterface.TAG_GPS_PROCESSING_METHOD,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_DATETIME_DIGITIZED,
                ExifInterface.TAG_OFFSET_TIME,
                ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_SOFTWARE,
                ExifInterface.TAG_ARTIST,
                ExifInterface.TAG_COPYRIGHT,
                ExifInterface.TAG_IMAGE_DESCRIPTION,
                ExifInterface.TAG_USER_COMMENT,
                ExifInterface.TAG_CAMERA_OWNER_NAME,
                ExifInterface.TAG_BODY_SERIAL_NUMBER,
                ExifInterface.TAG_LENS_MAKE,
                ExifInterface.TAG_LENS_MODEL
            )
            tagsToClear.forEach { exif.setAttribute(it, null) }
            exif.saveAttributes()
            true
        } ?: false
    } catch (e: Exception) {
        false
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
fun stripVideoMetadata(
    context: Context,
    sourceUri: Uri,
    destUri: Uri,
    onComplete: (Boolean, String) -> Unit
) {
    val tempOut = File(context.cacheDir, "clean_video_${System.currentTimeMillis()}.mp4")
    val transformer = Transformer.Builder(context)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                try {
                    context.contentResolver.openOutputStream(destUri, "w")?.use { out ->
                        tempOut.inputStream().use { input -> input.copyTo(out) }
                    }
                    tempOut.delete()
                    onComplete(true, "Video remuxed cleanly without re-encoding; container metadata stripped.")
                } catch (e: Exception) {
                    tempOut.delete()
                    onComplete(false, "Error saving cleaned video: ${e.message}")
                }
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                tempOut.delete()
                onComplete(false, "Video processing failed: ${exportException.message}")
            }
        })
        .build()

    transformer.start(MediaItem.fromUri(sourceUri), tempOut.absolutePath)
}

fun stripOfficeMetadata(context: Context, sourceUri: Uri, destUri: Uri): Boolean {
    return try {
        val resolver = context.contentResolver
        resolver.openInputStream(sourceUri)?.use { inputStream ->
            resolver.openOutputStream(destUri, "w")?.use { outputStream ->
                ZipInputStream(inputStream).use { zipIn ->
                    ZipOutputStream(outputStream).use { zipOut ->
                        var entry = zipIn.nextEntry
                        while (entry != null) {
                            val name = entry.name
                            // Skip document property metadata XMLs
                            if (name != "docProps/core.xml" && name != "docProps/app.xml" && name != "docProps/custom.xml") {
                                zipOut.putNextEntry(ZipEntry(name))
                                zipIn.copyTo(zipOut)
                                zipOut.closeEntry()
                            }
                            zipIn.closeEntry()
                            entry = zipIn.nextEntry
                        }
                    }
                }
            } ?: return false
        } ?: return false
        true
    } catch (e: Exception) {
        false
    }
}
