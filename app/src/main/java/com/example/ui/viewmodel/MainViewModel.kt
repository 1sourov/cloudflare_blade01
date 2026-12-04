package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BladeApp
import com.example.data.model.AppSettings
import com.example.data.model.UserProfile
import com.example.data.repository.BladeRepository
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

import com.example.data.local.UserSettingsPrefs

class MainViewModel(application: Application) : AndroidViewModel(application) {
    val repository: BladeRepository = (application as BladeApp).repository

    val isDarkMode: StateFlow<Boolean> = repository.isDarkMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    val languageCode: StateFlow<String> = repository.languageCode
        .stateIn(viewModelScope, SharingStarted.Eagerly, "en")

    val appSettings: StateFlow<AppSettings> = repository.appSettingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val userSettings: StateFlow<UserSettingsPrefs> = repository.userSettingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, UserSettingsPrefs())

    private val _currentUser = MutableStateFlow<UserProfile?>(null)
    val currentUser: StateFlow<UserProfile?> = _currentUser.asStateFlow()

    private val _isSessionInitialized = MutableStateFlow(false)
    val isSessionInitialized: StateFlow<Boolean> = _isSessionInitialized.asStateFlow()

    private val _hasAuthenticatedSession = MutableStateFlow(false)
    val hasAuthenticatedSession: StateFlow<Boolean> = _hasAuthenticatedSession.asStateFlow()

    private val _toastMessage = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toastMessage = _toastMessage.asSharedFlow()

    val isSupabaseConfigured: Boolean
        get() = repository.isSupabaseConfigured()

    init {
        initializeAppSession()
        refreshAppSettings()
        viewModelScope.launch {
            var hadSession = false
            repository.sessionFlow.collect { stored ->
                if (hadSession && !stored.isLoggedIn && _currentUser.value != null) {
                    _currentUser.value = null
                    _hasAuthenticatedSession.value = false
                }
                hadSession = stored.isLoggedIn
            }
        }
    }

    private fun initializeAppSession() {
        viewModelScope.launch {
            try {
                val stored = repository.getStoredSessionSnapshot()
                if (!stored.isLoggedIn) {
                    _currentUser.value = null
                    _hasAuthenticatedSession.value = false
                    return@launch
                }
                val restored = kotlinx.coroutines.withTimeoutOrNull(4_500L) {
                    repository.restoreCurrentUser()
                }
                if (restored != null) {
                    _currentUser.value = restored
                    _hasAuthenticatedSession.value = true
                } else {
                    val (_, sessionValid) = kotlinx.coroutines.withTimeoutOrNull(2_500L) {
                        repository.refreshSessionAndProfileOnForeground(_currentUser.value)
                    } ?: (null to repository.getStoredSessionSnapshot().isLoggedIn)
                    val postSession = repository.getStoredSessionSnapshot()
                    if (sessionValid && postSession.isLoggedIn) {
                        val fallbackHandle = postSession.email.substringBefore("@")
                            .ifBlank { "creator" }
                        _currentUser.value = _currentUser.value ?: UserProfile(
                            id = postSession.userId,
                            username = fallbackHandle,
                            displayName = fallbackHandle,
                            email = postSession.email
                        )
                        _hasAuthenticatedSession.value = true
                    } else {
                        _currentUser.value = null
                        _hasAuthenticatedSession.value = false
                    }
                }
            } finally {
                _isSessionInitialized.value = true
            }
        }
    }

    fun refreshCurrentUser() {
        viewModelScope.launch {
            val restored = repository.restoreCurrentUser()
            if (restored != null) {
                _currentUser.value = restored
                _hasAuthenticatedSession.value = true
            } else {
                val (_, sessionValid) = repository.refreshSessionAndProfileOnForeground(_currentUser.value)
                if (!sessionValid) {
                    _currentUser.value = null
                    _hasAuthenticatedSession.value = false
                }
            }
        }
    }

    fun onAppForegrounded() {
        viewModelScope.launch {
            val (profile, sessionValid) = repository.refreshSessionAndProfileOnForeground(_currentUser.value)
            if (!sessionValid) {
                _currentUser.value = null
                _hasAuthenticatedSession.value = false
            } else if (profile != null) {
                _currentUser.value = profile
                _hasAuthenticatedSession.value = true
            }
        }
    }

    fun refreshAppSettings() {
        viewModelScope.launch {
            repository.fetchAppSettings()
        }
    }

    fun setCurrentUser(user: UserProfile?) {
        _currentUser.value = user
        _hasAuthenticatedSession.value = user != null
    }

    fun toggleDarkMode(enabled: Boolean) {
        viewModelScope.launch { repository.setDarkMode(enabled) }
    }

    fun setLanguage(code: String) {
        viewModelScope.launch { repository.setLanguageCode(code) }
    }

    fun updateUserSettings(transform: (UserSettingsPrefs) -> UserSettingsPrefs) {
        viewModelScope.launch { repository.updateUserSettings(transform) }
    }

    fun toggleAccountPrivacy(isPrivate: Boolean) {
        viewModelScope.launch {
            repository.updateAccountPrivacy(isPrivate).fold(
                onSuccess = { updated ->
                    _currentUser.value = updated
                    emitMessage(if (isPrivate) "Account set to private" else "Account set to public")
                },
                onFailure = { err ->
                    emitMessage(err.message ?: "Unable to update privacy setting")
                }
            )
        }
    }

    fun clearWatchHistory() {
        viewModelScope.launch {
            repository.clearWatchHistory()
            emitMessage("Activity & watch history cleared")
        }
    }

    fun emitMessage(msg: String) {
        _toastMessage.tryEmit(msg)
    }

    fun signOut() {
        viewModelScope.launch {
            repository.signOut()
            _currentUser.value = null
            emitMessage("Signed out")
        }
    }
}

class BladeViewModelFactory(
    private val repository: BladeRepository
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(FeedViewModel::class.java) -> FeedViewModel(repository) as T
            modelClass.isAssignableFrom(DiscoverViewModel::class.java) -> DiscoverViewModel(repository) as T
            modelClass.isAssignableFrom(CreateViewModel::class.java) -> CreateViewModel(repository) as T
            modelClass.isAssignableFrom(InboxViewModel::class.java) -> InboxViewModel(repository) as T
            modelClass.isAssignableFrom(ProfileViewModel::class.java) -> ProfileViewModel(repository) as T
            modelClass.isAssignableFrom(AuthViewModel::class.java) -> AuthViewModel(repository) as T
            else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
