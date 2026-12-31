package com.antigravity.media.feature.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.antigravity.media.core.database.dao.DownloadTaskDao
import com.antigravity.media.core.security.LocalMediaVaultManager
import com.antigravity.media.domain.model.DownloadStatus
import com.antigravity.media.domain.model.DownloadTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class LibraryUiState(
    val tasks: List<DownloadTask> = emptyList(),
    val isVaultUnlocked: Boolean = false,
    val searchQuery: String = ""
)

class LibraryViewModel(
    private val taskDao: DownloadTaskDao,
    private val vaultManager: LocalMediaVaultManager
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    init {
        // Startup cleanup of duplicate Room database records
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                taskDao.deleteDuplicateCompletedTasks()
            }
        }
    }

    // Room DB is the SINGLE AUTHORITATIVE SOURCE OF TRUTH
    val libraryState: StateFlow<LibraryUiState> = combine(
        taskDao.getAllTasksFlow(),
        _searchQuery
    ) { dbEntities, query ->
        // Filter out intermediate helper tasks (_audio), non-completed items, and trashed files
        val completedDbTasks = dbEntities
            .filter { 
                it.status == DownloadStatus.COMPLETED.name && 
                !it.id.endsWith("_audio") &&
                !it.title.startsWith(".trashed") &&
                !it.targetFileName.contains(".trashed")
            }
            .map { it.toDomain() }

        // Deduplicate tasks by normalized title to prevent duplicate UI cards
        val deduplicatedMap = LinkedHashMap<String, DownloadTask>()
        for (task in completedDbTasks) {
            val key = task.metadata.title.lowercase().trim()
            if (!deduplicatedMap.containsKey(key)) {
                deduplicatedMap[key] = task
            }
        }

        val allTasks = deduplicatedMap.values.toList().sortedByDescending { it.createdAt }
        val filtered = if (query.isBlank()) {
            allTasks
        } else {
            allTasks.filter {
                it.metadata.title.contains(query, ignoreCase = true) ||
                it.targetFileName.contains(query, ignoreCase = true)
            }
        }

        LibraryUiState(
            tasks = filtered,
            isVaultUnlocked = !vaultManager.isVaultLocked(),
            searchQuery = query
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = LibraryUiState()
    )

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun syncFromDisk(primaryDirectoryPath: String) {
        // No-op: Room DB is the single source of truth
    }

    fun deleteTask(taskId: String, filePathOrUri: String, context: Context, directoryPath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            // Explicit USER-INITIATED DELETION
            if (filePathOrUri.startsWith("content://")) {
                runCatching {
                    val uri = Uri.parse(filePathOrUri)
                    context.contentResolver.delete(uri, null, null)
                }
            } else {
                runCatching {
                    val file = File(filePathOrUri)
                    if (file.exists()) file.delete()
                }
            }

            // Delete database record in Room (atomically triggers Room Flow update)
            taskDao.deleteTask(taskId)
            taskDao.deleteTask("${taskId}_audio")
        }
    }

    fun unlockVault(passphrase: ByteArray) {
        viewModelScope.launch {
            vaultManager.unlockVault(passphrase)
        }
    }
}
