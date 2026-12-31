package com.antigravity.media

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.MediaManifest
import com.antigravity.media.domain.model.StreamFormat
import com.antigravity.media.feature.acquisition.ActiveDownloadItem
import com.antigravity.media.feature.acquisition.AcquisitionUiState
import com.antigravity.media.feature.acquisition.AcquisitionViewModel
import com.antigravity.media.feature.library.LibraryViewModel
import java.io.File

// ── GravityTube Gold / Dark Palette ──────────────────────────────────────────
private val BrandYellow = Color(0xFFFFC107)
private val BrandYellowDark = Color(0xFFFFA000)
private val DarkBg = Color(0xFF101012)
private val DarkSurface = Color(0xFF18181C)
private val DarkCard = Color(0xFF222228)
private val DarkCardAlt = Color(0xFF2A2A32)
private val BorderMuted = Color(0xFF32323C)
private val TextWhite = Color(0xFFFFFFFF)
private val TextGray = Color(0xFF9E9EA7)
private val TextDarkGray = Color(0xFF6B6B76)

class MainActivity : ComponentActivity() {

    private lateinit var acquisitionViewModel: AcquisitionViewModel
    private lateinit var libraryViewModel: LibraryViewModel
    private lateinit var downloadDir: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as AntigravityApp

        val appDownloads = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(filesDir, "downloads")
        if (!appDownloads.exists()) appDownloads.mkdirs()
        downloadDir = appDownloads.absolutePath

        val taskDao = app.database.downloadTaskDao()

        libraryViewModel = LibraryViewModel(
            taskDao = taskDao,
            vaultManager = app.mediaVaultManager as com.antigravity.media.core.security.LocalMediaVaultManager
        )
        libraryViewModel.syncFromDisk(downloadDir)

        acquisitionViewModel = AcquisitionViewModel(
            ingestUrlUseCase = app.ingestUrlUseCase,
            smartFormatSelectionUseCase = app.smartFormatSelectionUseCase,
            orchestrateAcquisitionUseCase = app.orchestrateAcquisitionUseCase,
            downloadEngine = app.downloadEngine,
            downloadDirectory = downloadDir,
            taskDao = taskDao,
            onDownloadEvent = { event ->
                runCatching {
                    when (event) {
                        is com.antigravity.media.feature.acquisition.DownloadEvent.Started -> {
                            com.antigravity.media.service.DownloadForegroundService.start(this@MainActivity, event.title)
                        }
                        is com.antigravity.media.feature.acquisition.DownloadEvent.Progress -> {
                            com.antigravity.media.service.DownloadForegroundService.updateProgress(
                                this@MainActivity,
                                event.title,
                                event.subtitle,
                                event.progressPercent
                            )
                        }
                        is com.antigravity.media.feature.acquisition.DownloadEvent.Finished -> {
                            com.antigravity.media.service.DownloadForegroundService.stop(this@MainActivity)
                            libraryViewModel.syncFromDisk(downloadDir)
                        }
                    }
                }
            }
        )

        handleShareIntent(intent)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = BrandYellow,
                    onPrimary = Color.Black,
                    surface = DarkSurface,
                    onSurface = TextWhite,
                    background = DarkBg,
                    onBackground = TextWhite
                )
            ) {
                RequestNotificationPermissionIfNeeded()

                MainAppScreen(
                    acquisitionViewModel = acquisitionViewModel,
                    libraryViewModel = libraryViewModel,
                    downloadDirectoryPath = downloadDir
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::libraryViewModel.isInitialized && ::downloadDir.isInitialized) {
            libraryViewModel.syncFromDisk(downloadDir)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                acquisitionViewModel.onUrlSubmitted(sharedText)
            }
        }
    }
}

@Composable
fun RequestNotificationPermissionIfNeeded() {
    val context = LocalContext.current
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val permissions = mutableListOf(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.READ_MEDIA_VIDEO)
            permissions.add(Manifest.permission.READ_MEDIA_AUDIO)
        }
        val ungranted = permissions.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (ungranted.isNotEmpty()) {
            val launcher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions(),
                onResult = {}
            )
            LaunchedEffect(Unit) {
                launcher.launch(ungranted.toTypedArray())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainAppScreen(
    acquisitionViewModel: AcquisitionViewModel,
    libraryViewModel: LibraryViewModel,
    downloadDirectoryPath: String
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var inputUrl by remember { mutableStateOf("") }
    val acquisitionState by acquisitionViewModel.uiState.collectAsState()
    val activeDownloads by acquisitionViewModel.activeDownloads.collectAsState()
    val libraryState by libraryViewModel.libraryState.collectAsState()

    LaunchedEffect(selectedTab) {
        if (selectedTab == 1) {
            libraryViewModel.syncFromDisk(downloadDirectoryPath)
        }
    }

    var showFormatSheet by remember { mutableStateOf(false) }
    var resolvedManifestForSheet by remember { mutableStateOf<MediaManifest?>(null) }

    LaunchedEffect(acquisitionState) {
        if (acquisitionState is AcquisitionUiState.Resolved) {
            val resolved = acquisitionState as AcquisitionUiState.Resolved
            resolvedManifestForSheet = resolved.manifest
            showFormatSheet = true
        }
    }

    Scaffold(
        containerColor = DarkBg,
        bottomBar = {
            ModernYellowBottomNav(
                selectedTab = selectedTab,
                onTabSelect = { selectedTab = it },
                historyCount = libraryState.tasks.size
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> DownloadHomeScreen(
                    inputUrl = inputUrl,
                    onUrlChange = { inputUrl = it },
                    onUrlSubmit = { acquisitionViewModel.onUrlSubmitted(inputUrl) },
                    state = acquisitionState,
                    activeDownloads = activeDownloads,
                    onPause = { taskId -> acquisitionViewModel.pauseDownload(taskId) },
                    onResume = { taskId -> acquisitionViewModel.resumeDownload(taskId) },
                    onReset = {
                        inputUrl = ""
                        acquisitionViewModel.reset()
                    },
                    onViewHistory = { selectedTab = 1 }
                )
                1 -> {
                    val context = LocalContext.current
                    PlayHistoryScreen(
                        tasks = libraryState.tasks,
                        activeDownloads = activeDownloads,
                        searchQuery = libraryState.searchQuery,
                        onSearchQueryChange = { libraryViewModel.onSearchQueryChanged(it) },
                        onDeleteTask = { task ->
                            val targetPathOrUri = if (task.targetFileName.startsWith("content://")) {
                                task.targetFileName
                            } else {
                                File(task.targetDirectory, task.targetFileName).absolutePath
                            }
                            libraryViewModel.deleteTask(task.id, targetPathOrUri, context, downloadDirectoryPath)
                        },
                        onPauseDownload = { taskId -> acquisitionViewModel.pauseDownload(taskId) },
                        onResumeDownload = { taskId -> acquisitionViewModel.resumeDownload(taskId) }
                    )
                }
                2 -> CleanSettingsScreen(
                    downloadDirectoryPath = downloadDirectoryPath
                )
            }

            if (showFormatSheet && resolvedManifestForSheet != null) {
                DownloadFormatModalSheet(
                    manifest = resolvedManifestForSheet!!,
                    onDismiss = {
                        showFormatSheet = false
                    },
                    onDownloadSelected = { selectedFormat ->
                        showFormatSheet = false
                        acquisitionViewModel.startDownload(
                            manifest = resolvedManifestForSheet!!,
                            format = selectedFormat,
                            isVault = false
                        )
                    }
                )
            }
        }
    }
}

@Composable
fun ModernYellowBottomNav(
    selectedTab: Int,
    onTabSelect: (Int) -> Unit,
    historyCount: Int
) {
    Surface(
        color = DarkSurface,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        border = BorderStroke(0.5.dp, BorderMuted)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BottomNavTabItem(
                icon = Icons.Outlined.Search,
                selectedIcon = Icons.Filled.Search,
                label = "Download",
                selected = selectedTab == 0,
                onClick = { onTabSelect(0) }
            )

            BottomNavTabItem(
                icon = Icons.Outlined.PlayCircleOutline,
                selectedIcon = Icons.Filled.PlayCircle,
                label = if (historyCount > 0) "Play ($historyCount)" else "Play",
                selected = selectedTab == 1,
                onClick = { onTabSelect(1) }
            )

            BottomNavTabItem(
                icon = Icons.Outlined.Settings,
                selectedIcon = Icons.Filled.Settings,
                label = "Settings",
                selected = selectedTab == 2,
                onClick = { onTabSelect(2) }
            )
        }
    }
}

@Composable
fun BottomNavTabItem(
    icon: ImageVector,
    selectedIcon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = if (selected) selectedIcon else icon,
            contentDescription = label,
            tint = if (selected) BrandYellow else TextGray,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) BrandYellow else TextGray
        )
    }
}

@Composable
fun DownloadHomeScreen(
    inputUrl: String,
    onUrlChange: (String) -> Unit,
    onUrlSubmit: () -> Unit,
    state: AcquisitionUiState,
    activeDownloads: Map<String, ActiveDownloadItem>,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onReset: () -> Unit,
    onViewHistory: () -> Unit
) {
    val context = LocalContext.current

    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(id = R.drawable.bg_header_dark),
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .align(Alignment.TopCenter)
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(190.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            DarkBg.copy(alpha = 0.5f),
                            DarkBg
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(165.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(bottom = 24.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_app_logo),
                    contentDescription = "Logo",
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "GravityTube",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black,
                        color = BrandYellow,
                        letterSpacing = (-0.5).sp
                    )
                    Text(
                        text = "Universal Media Player & Offline Manager",
                        fontSize = 11.sp,
                        color = TextGray
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Surface(
                    color = DarkCard,
                    shape = RoundedCornerShape(28.dp),
                    border = BorderStroke(1.dp, BorderMuted),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FileDownload,
                            contentDescription = null,
                            tint = TextGray,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        TextField(
                            value = inputUrl,
                            onValueChange = onUrlChange,
                            modifier = Modifier.weight(1f),
                            placeholder = {
                                Text(
                                    "Search or paste link...",
                                    color = TextDarkGray,
                                    fontSize = 15.sp
                                )
                            },
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                cursorColor = BrandYellow,
                                focusedTextColor = TextWhite,
                                unfocusedTextColor = TextWhite
                            ),
                            singleLine = true
                        )

                        if (inputUrl.isBlank()) {
                            IconButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = clipboard.primaryClip
                                    if (clip != null && clip.itemCount > 0) {
                                        val text = clip.getItemAt(0).text?.toString()
                                        if (!text.isNullOrBlank()) {
                                            onUrlChange(text)
                                            Toast.makeText(context, "Pasted link", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            ) {
                                Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste", tint = TextGray)
                            }
                        } else {
                            IconButton(
                                onClick = onUrlSubmit,
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(BrandYellow)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = "Search",
                                    tint = Color.Black,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }

                // Render Active Downloads list concurrently
                if (activeDownloads.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        activeDownloads.values.forEach { downloadItem ->
                            ActiveDownloadCard(
                                item = downloadItem,
                                onPause = { onPause(downloadItem.taskId) },
                                onResume = { onResume(downloadItem.taskId) }
                            )
                        }
                    }
                }

                when (state) {
                    is AcquisitionUiState.Resolving -> {
                        Surface(
                            color = DarkCard,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(0.5.dp, BorderMuted),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(color = BrandYellow, strokeWidth = 3.dp, modifier = Modifier.size(24.dp))
                                Spacer(modifier = Modifier.width(14.dp))
                                Text("Analyzing media stream...", color = TextWhite, fontSize = 14.sp)
                            }
                        }
                    }
                    is AcquisitionUiState.Completed -> {
                        Surface(
                            color = DarkCard,
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, BorderMuted),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = BrandYellow, modifier = Modifier.size(38.dp))
                                Text("Saved to Gallery & Files!", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextWhite)
                                Text(state.filePath.substringAfterLast("/"), fontSize = 12.sp, color = TextGray, maxLines = 1)
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(
                                        onClick = onReset,
                                        colors = ButtonDefaults.buttonColors(containerColor = DarkSurface),
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text("New Link", color = TextWhite)
                                    }
                                    Button(
                                        onClick = onViewHistory,
                                        colors = ButtonDefaults.buttonColors(containerColor = BrandYellow),
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp)
                                    ) {
                                        Text("Play in History", color = Color.Black, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                    is AcquisitionUiState.Error -> {
                        Surface(
                            color = DarkCard,
                            shape = RoundedCornerShape(18.dp),
                            border = BorderStroke(1.dp, Color(0xFFFF5252).copy(alpha = 0.4f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = Color(0xFFFF5252))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Notice", fontWeight = FontWeight.Bold, color = Color(0xFFFF5252), fontSize = 15.sp)
                                }
                                Text(state.message, color = TextGray, fontSize = 13.sp)
                                Button(
                                    onClick = onReset,
                                    colors = ButtonDefaults.buttonColors(containerColor = DarkSurface),
                                    modifier = Modifier.align(Alignment.End),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text("Dismiss", color = TextWhite)
                                }
                            }
                        }
                    }
                    else -> {}
                }
            }
        }
    }
}

@Composable
fun ActiveDownloadCard(
    item: ActiveDownloadItem,
    onPause: () -> Unit,
    onResume: () -> Unit
) {
    Surface(
        color = DarkCard,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, BrandYellow.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.title,
                    color = TextWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (item.status == DownloadStatus.PAUSED) "PAUSED" else "DOWNLOADING",
                    color = if (item.status == DownloadStatus.PAUSED) TextGray else BrandYellow,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            val progress = if (item.totalBytes > 0) {
                (item.downloadedBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else 0f

            LinearProgressIndicator(
                progress = { progress },
                color = BrandYellow,
                trackColor = DarkSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val mbDownloaded = item.downloadedBytes / (1024 * 1024f)
                val mbTotal = item.totalBytes / (1024 * 1024f)
                val speedMbps = (item.speedBytesPerSec * 8) / (1000 * 1000f)

                Text(
                    text = if (mbTotal > 0f) "%.1f / %.1f MB".format(mbDownloaded, mbTotal) else "%.1f MB".format(mbDownloaded),
                    fontSize = 12.sp,
                    color = TextGray
                )

                Text(
                    text = "%.1f Mbps".format(speedMbps),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = BrandYellow
                )

                if (item.status == DownloadStatus.PAUSED) {
                    TextButton(onClick = onResume, contentPadding = PaddingValues(0.dp)) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = BrandYellow, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(2.dp))
                        Text("Resume", color = BrandYellow, fontSize = 12.sp)
                    }
                } else {
                    TextButton(onClick = onPause, contentPadding = PaddingValues(0.dp)) {
                        Icon(Icons.Filled.Pause, contentDescription = null, tint = TextGray, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(2.dp))
                        Text("Pause", color = TextGray, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadFormatModalSheet(
    manifest: MediaManifest,
    onDismiss: () -> Unit,
    onDownloadSelected: (StreamFormat) -> Unit
) {
    var showMoreFormats by remember { mutableStateOf(false) }

    val audioFormats = manifest.availableFormats
        .filter { it.isAudioOnly }
        .sortedByDescending { it.bitrate }

    val videoFormats = manifest.availableFormats
        .filter { !it.isAudioOnly }
        .sortedByDescending { it.height }

    val defaultSelection = videoFormats.firstOrNull { it.height in 480..1080 }
        ?: videoFormats.firstOrNull()
        ?: audioFormats.firstOrNull()
        ?: manifest.availableFormats.firstOrNull()

    var selectedFormat by remember { mutableStateOf(defaultSelection) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        scrimColor = Color.Black.copy(alpha = 0.7f),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(TextDarkGray)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (showMoreFormats) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { showMoreFormats = false }
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextWhite)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text("More formats", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = TextWhite)
                }
            } else {
                Text(
                    text = "Download video as",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextWhite
                )

                Surface(
                    color = DarkCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(0.5.dp, BorderMuted),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = DarkCardAlt,
                            modifier = Modifier.size(width = 80.dp, height = 54.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (manifest.platformKey == "spotify") Icons.Default.MusicNote else Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    tint = BrandYellow,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = manifest.metadata.title,
                                color = TextWhite,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "${manifest.platformKey}.com",
                                color = TextGray,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            if (audioFormats.isNotEmpty()) {
                Text(
                    text = "Music (MP3 / Audio)",
                    color = TextGray,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )

                val displayAudio = if (showMoreFormats) audioFormats else audioFormats.take(3)
                displayAudio.forEach { format ->
                    val kbps = if (format.bitrate > 0) format.bitrate / 1000 else 128
                    val title = when {
                        kbps >= 320 -> "Classic MP3 (320K)"
                        kbps >= 160 -> "Classic MP3 (160K)"
                        kbps >= 128 -> "Classic MP3 (128K)"
                        else -> "Fast (M4A)"
                    }
                    val subtitle = when {
                        kbps >= 320 -> "Highest quality MP3, car, home theater"
                        kbps >= 160 -> "Standard MP3, Bluetooth speaker, phone"
                        kbps >= 128 -> "Medium quality MP3, smaller file size"
                        else -> "M4A (${kbps}K), best for mobile play"
                    }
                    val sizeLabel = if (format.sizeEstimateBytes > 0) {
                        "%.1f MB".format(format.sizeEstimateBytes / (1024 * 1024f))
                    } else "MP3"

                    SnaptubeFormatRow(
                        icon = Icons.Outlined.MusicNote,
                        title = title,
                        subtitle = subtitle,
                        size = sizeLabel,
                        isSelected = selectedFormat == format,
                        onSelect = { selectedFormat = format }
                    )
                }
            }

            if (videoFormats.isNotEmpty()) {
                Text(
                    text = "Video (MP4 / Audio Included)",
                    color = TextGray,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )

                val displayVideo = if (showMoreFormats) videoFormats else videoFormats.take(4)
                displayVideo.forEach { format ->
                    val height = format.height
                    val title = when {
                        height >= 2160 -> "Ultra HD (4K / 2160p)"
                        height >= 1440 -> "Quad HD (2K / 1440p)"
                        height >= 1080 -> "Full HD (1080p)"
                        height >= 720  -> "High Quality (720p)"
                        height >= 480  -> "Standard (480p)"
                        height >= 360  -> "Fast (360p)"
                        else           -> "Fast (240p)"
                    }
                    val subtitle = when {
                        height >= 1080 -> "Crisp high details with audio combined"
                        height >= 720  -> "Clear view with audio combined"
                        else           -> "Standard quality with audio"
                    }
                    val sizeLabel = if (format.sizeEstimateBytes > 0) {
                        "%.1f MB".format(format.sizeEstimateBytes / (1024 * 1024f))
                    } else "MP4"

                    SnaptubeFormatRow(
                        icon = Icons.Outlined.PlayCircleOutline,
                        title = title,
                        subtitle = subtitle,
                        size = sizeLabel,
                        isSelected = selectedFormat == format,
                        onSelect = { selectedFormat = format }
                    )
                }
            }

            if (!showMoreFormats && (audioFormats.size > 3 || videoFormats.size > 4)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showMoreFormats = true }
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("More formats", color = TextWhite, fontSize = 14.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("All", color = TextGray, fontSize = 13.sp)
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextGray, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = {
                    selectedFormat?.let { onDownloadSelected(it) }
                },
                colors = ButtonDefaults.buttonColors(containerColor = BrandYellow),
                shape = RoundedCornerShape(26.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text(
                    text = "Download",
                    color = Color.Black,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            }
        }
    }
}

@Composable
fun SnaptubeFormatRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    size: String,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isSelected) BrandYellow else TextGray,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = title,
                    color = TextWhite,
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                )
                Text(
                    text = subtitle,
                    color = TextGray,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = size,
                color = TextGray,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.width(12.dp))

            if (isSelected) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(BrandYellow),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier.size(14.dp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .border(1.5.dp, TextDarkGray, CircleShape)
                )
            }
        }
    }
}

@Composable
fun PlayHistoryScreen(
    tasks: List<com.antigravity.media.domain.model.DownloadTask>,
    activeDownloads: Map<String, ActiveDownloadItem>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onDeleteTask: (com.antigravity.media.domain.model.DownloadTask) -> Unit,
    onPauseDownload: (String) -> Unit,
    onResumeDownload: (String) -> Unit
) {
    val context = LocalContext.current
    var taskToDelete by remember { mutableStateOf<com.antigravity.media.domain.model.DownloadTask?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "My Files",
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = TextWhite
            )
            Text(
                text = "${tasks.size} files",
                fontSize = 13.sp,
                color = BrandYellow,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (activeDownloads.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                activeDownloads.values.forEach { downloadItem ->
                    ActiveDownloadCard(
                        item = downloadItem,
                        onPause = { onPauseDownload(downloadItem.taskId) },
                        onResume = { onResumeDownload(downloadItem.taskId) }
                    )
                }
            }
        }

        Surface(
            color = DarkCard,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(0.5.dp, BorderMuted),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Search, contentDescription = null, tint = TextGray, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                TextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Search your downloads...", color = TextDarkGray, fontSize = 14.sp) },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = BrandYellow,
                        focusedTextColor = TextWhite,
                        unfocusedTextColor = TextWhite
                    ),
                    singleLine = true
                )
            }
        }

        if (tasks.isEmpty() && activeDownloads.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = TextDarkGray, modifier = Modifier.size(52.dp))
                    Text("No downloaded files yet", color = TextGray, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Text("Your downloaded video & music will appear here", color = TextDarkGray, fontSize = 12.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(tasks) { task ->
                    PlayHistoryItemRow(
                        task = task,
                        context = context,
                        onDeleteClick = { taskToDelete = task }
                    )
                }
            }
        }
    }

    taskToDelete?.let { task ->
        AlertDialog(
            onDismissRequest = { taskToDelete = null },
            containerColor = DarkSurface,
            title = { Text("Delete Media", color = TextWhite, fontWeight = FontWeight.Bold) },
            text = { Text("Are you sure you want to delete \"${task.metadata.title}\" from your device?", color = TextGray, fontSize = 14.sp) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteTask(task)
                        taskToDelete = null
                        Toast.makeText(context, "Deleted file", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text("Delete", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { taskToDelete = null }) {
                    Text("Cancel", color = TextWhite)
                }
            }
        )
    }
}

@Composable
fun PlayHistoryItemRow(
    task: com.antigravity.media.domain.model.DownloadTask,
    context: Context,
    onDeleteClick: () -> Unit
) {
    Surface(
        color = DarkCard,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, BorderMuted),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { openMediaFile(task, context) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    color = DarkSurface,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (task.selectedFormat.isAudioOnly) Icons.Outlined.MusicNote else Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            tint = BrandYellow,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column {
                    Text(
                        text = task.metadata.title,
                        color = TextWhite,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val sizeMb = if (task.totalBytes > 0) "%.1f MB".format(task.totalBytes / (1024 * 1024f)) else "Saved"
                    Text(
                        text = "${task.selectedFormat.container.uppercase()} • $sizeMb",
                        color = TextGray,
                        fontSize = 12.sp
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(
                    onClick = onDeleteClick,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete",
                        tint = TextDarkGray,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(
                    onClick = { openMediaFile(task, context) },
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(BrandYellow)
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play", tint = Color.Black, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
fun CleanSettingsScreen(
    downloadDirectoryPath: String
) {
    val context = LocalContext.current
    var wifiOnly by remember { mutableStateOf(false) }

    var showPrivacyDialog by remember { mutableStateOf(false) }
    var showTermsDialog by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Text(
            text = "Settings",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = TextWhite
        )

        Text("Storage", color = BrandYellow, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Surface(
            color = DarkCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.5.dp, BorderMuted),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Folder, contentDescription = null, tint = BrandYellow)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Download Directory", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(downloadDirectoryPath, color = TextGray, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                HorizontalDivider(color = BorderMuted, thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Clear Cache", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Delete temp files & part downloads", color = TextGray, fontSize = 11.sp)
                    }
                    TextButton(
                        onClick = {
                            val cacheDir = File(downloadDirectoryPath)
                            cacheDir.listFiles { f -> f.extension == "part" || f.extension == "tmp" || f.name.endsWith(".downloading") || f.name.endsWith(".video_temp") || f.name.endsWith(".audio_temp") }?.forEach { it.delete() }
                            Toast.makeText(context, "Cache cleared", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("Clear", color = BrandYellow, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Text("Preferences", color = BrandYellow, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Surface(
            color = DarkCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.5.dp, BorderMuted),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Download on Wi-Fi Only", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("Avoid using mobile cellular data", color = TextGray, fontSize = 11.sp)
                }
                Switch(
                    checked = wifiOnly,
                    onCheckedChange = { wifiOnly = it },
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = BrandYellow)
                )
            }
        }

        Text("Legal & Compliance", color = BrandYellow, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Surface(
            color = DarkCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.5.dp, BorderMuted),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SettingsClickableRow(
                    icon = Icons.Outlined.Policy,
                    title = "Privacy Policy",
                    subtitle = "User data and privacy protections",
                    onClick = { showPrivacyDialog = true }
                )

                HorizontalDivider(color = BorderMuted, thickness = 0.5.dp)

                SettingsClickableRow(
                    icon = Icons.Outlined.Gavel,
                    title = "Terms of Service & Copyright",
                    subtitle = "User guidelines & DMCA notice",
                    onClick = { showTermsDialog = true }
                )

                HorizontalDivider(color = BorderMuted, thickness = 0.5.dp)

                SettingsClickableRow(
                    icon = Icons.Outlined.Code,
                    title = "Open Source Licenses",
                    subtitle = "Third-party libraries & acknowledgments",
                    onClick = { showLicensesDialog = true }
                )
            }
        }

        Text("About", color = BrandYellow, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Surface(
            color = DarkCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.5.dp, BorderMuted),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    painter = painterResource(id = R.drawable.ic_app_logo),
                    contentDescription = "GravityTube Logo",
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text("GravityTube", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("Version 1.0.0 (Play Store Ready)", color = TextGray, fontSize = 12.sp)
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }

    if (showPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyDialog = false },
            containerColor = DarkSurface,
            title = {
                Text("Privacy Policy", color = TextWhite, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "1. Zero Personal Data Collection:\nGravityTube does not collect, transmit, or sell any personal data, identifiers, contact lists, location information, or device telemetry to external servers.\n\n" +
                               "2. Local Storage Usage:\nThe app uses device storage solely to store media files explicitly requested and downloaded by the user.\n\n" +
                               "3. Network Communication:\nNetwork requests are established directly and strictly to resolve and fetch media content from the URLs provided by the user.\n\n" +
                               "4. Security:\nLocal media records are kept strictly sandboxed within standard Android application boundaries.",
                        color = TextGray,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showPrivacyDialog = false }) {
                    Text("Close", color = BrandYellow)
                }
            }
        )
    }

    if (showTermsDialog) {
        AlertDialog(
            onDismissRequest = { showTermsDialog = false },
            containerColor = DarkSurface,
            title = {
                Text("Terms of Service & Copyright", color = TextWhite, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "1. Personal Use Only:\nGravityTube is provided as a utility tool for offline media playback and personal link management.\n\n" +
                               "2. Intellectual Property & Copyright:\nUsers must respect all applicable copyright and intellectual property laws. You agree to only download content for which you own the copyright or have explicit permission from the copyright owner.\n\n" +
                               "3. Disclaimer of Liability:\nGravityTube does not host, index, or distribute copyrighted media. The user assumes full responsibility for compliance with the terms of service of third-party platforms.",
                        color = TextGray,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showTermsDialog = false }) {
                    Text("I Understand", color = BrandYellow)
                }
            }
        )
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            containerColor = DarkSurface,
            title = {
                Text("Open Source Licenses", color = TextWhite, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "• Jetpack Compose & AndroidX (Apache 2.0)\n" +
                               "• OkHttp (Apache 2.0) - Square, Inc.\n" +
                               "• Room Database (Apache 2.0) - Google LLC\n" +
                               "• Gson (Apache 2.0) - Google LLC\n" +
                               "• Kotlin Coroutines (Apache 2.0) - JetBrains\n" +
                               "• NewPipe Extractor (GPL v3.0)",
                        color = TextGray,
                        fontSize = 13.sp,
                        lineHeight = 20.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) {
                    Text("OK", color = BrandYellow)
                }
            }
        )
    }
}

@Composable
fun SettingsClickableRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Icon(icon, contentDescription = null, tint = BrandYellow, modifier = Modifier.size(22.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(title, color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(subtitle, color = TextGray, fontSize = 11.sp)
            }
        }
        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, tint = TextGray, modifier = Modifier.size(16.dp))
    }
}

private fun openMediaFile(task: com.antigravity.media.domain.model.DownloadTask, context: Context) {
    val file = File(task.targetDirectory, task.targetFileName)
    if (file.exists()) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val ext = file.extension.lowercase()
            val isAudio = ext in setOf("mp3", "m4a", "wav", "flac", "ogg", "opus") || task.selectedFormat.isAudioOnly
            val mime = if (isAudio) {
                if (ext == "mp3") "audio/mpeg" else "audio/*"
            } else {
                "video/*"
            }

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Play with"))
        } catch (e: Exception) {
            Toast.makeText(context, "Cannot open file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    } else {
        Toast.makeText(context, "File does not exist on disk", Toast.LENGTH_SHORT).show()
    }
}
