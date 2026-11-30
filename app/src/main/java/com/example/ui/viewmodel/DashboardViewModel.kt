package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.model.ProjectState
import com.example.core.model.UsageQuotaState
import com.example.data.repository.StudioRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DashboardViewModel(
    private val repository: StudioRepository,
    private val currentOwnerId: String
) : ViewModel() {

    val projects: StateFlow<List<ProjectState>> = repository.observeProjects(currentOwnerId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val quota: StateFlow<UsageQuotaState> = repository.observeQuota(currentOwnerId)
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000L),
            UsageQuotaState(repository.currentPeriodKey(), 0, 0, 0, 0L)
        )

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _localCacheBytes = MutableStateFlow(0L)
    val localCacheBytes: StateFlow<Long> = _localCacheBytes.asStateFlow()

    init {
        refreshLocalCacheBytes()
    }

    fun renameProject(project: ProjectState, newTitle: String) {
        val clean = newTitle.trim().take(120)
        if (clean.isBlank()) return
        viewModelScope.launch {
            repository.saveProjectLocal(project.copy(title = clean))
        }
    }

    fun duplicateProject(project: ProjectState) {
        viewModelScope.launch {
            repository.duplicateProject(project, "(Copy)")
                .onFailure { _actionMessage.value = it.message }
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteProject(projectId)
            _localCacheBytes.value = repository.calculateLocalCacheBytes()
        }
    }

    fun refreshLocalCacheBytes() {
        viewModelScope.launch(Dispatchers.IO) {
            _localCacheBytes.value = repository.calculateLocalCacheBytes()
        }
    }

    fun clearLocalCache(onFreed: (Long) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val freed = repository.clearLocalMediaCache()
            _localCacheBytes.value = repository.calculateLocalCacheBytes()
            withContext(Dispatchers.Main) {
                onFreed(freed)
            }
        }
    }

    fun clearActionMessage() {
        _actionMessage.value = null
    }
}
