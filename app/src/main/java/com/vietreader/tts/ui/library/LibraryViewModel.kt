package com.vietreader.tts.ui.library

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vietreader.tts.data.repository.BookRepositoryImpl
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.LibraryFilter
import com.vietreader.tts.domain.model.LibrarySortOption
import com.vietreader.tts.domain.model.LibraryViewMode
import com.vietreader.tts.domain.model.distinctForMiniPlayer
import com.vietreader.tts.domain.model.forMiniPlayer
import com.vietreader.tts.domain.repository.BookRepository
import com.vietreader.tts.domain.usecase.GetLibraryBooksUseCase
import com.vietreader.tts.ui.components.AppBottomTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class LibraryViewModel(
    private val repository: BookRepository = BookRepositoryImpl.instance,
    private val getLibraryBooksUseCase: GetLibraryBooksUseCase = GetLibraryBooksUseCase()
) : ViewModel() {

    private data class FilterControlState(
        val selectedFilter: LibraryFilter = LibraryFilter.ALL,
        val sortOption: LibrarySortOption = LibrarySortOption.RECENTLY_ADDED,
        val viewMode: LibraryViewMode = LibraryViewMode.GRID,
        val isSearchActive: Boolean = false,
        val searchQuery: String = "",
        val isFilterSheetVisible: Boolean = false,
        val isImportingBook: Boolean = false,
        val importProgressMessage: String = "",
        val isCloudRestoring: Boolean = false,
        val cloudRestoreProgressMessage: String = "",
        val selectedTab: AppBottomTab = AppBottomTab.LIBRARY
    )

    private val controlState = MutableStateFlow(FilterControlState())

    @OptIn(FlowPreview::class)
    private val debouncedSearchQueryFlow = controlState
        .map { it.searchQuery }
        .distinctUntilChanged()
        .debounce { query -> if (query.isEmpty()) 0L else 150L }

    private val displayedBooksFlow = combine(
        repository.books,
        controlState.map { it.selectedFilter to it.sortOption }.distinctUntilChanged(),
        debouncedSearchQueryFlow
    ) { books, (filter, sortOption), query ->
        getLibraryBooksUseCase(
            books = books,
            filter = filter,
            sortOption = sortOption,
            searchQuery = query
        )
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<LibraryUiState> = combine(
        repository.books.map { it.size }.distinctUntilChanged(),
        displayedBooksFlow,
        repository.playbackState.distinctForMiniPlayer(),
        repository.newCloudBackupSuggestion,
        controlState
    ) { allBooksCount, filteredBooks, playbackState, backupSuggestion, controls ->
        LibraryUiState(
            allBooksCount = allBooksCount,
            displayedBooks = filteredBooks,
            selectedFilter = controls.selectedFilter,
            sortOption = controls.sortOption,
            viewMode = controls.viewMode,
            isSearchActive = controls.isSearchActive,
            searchQuery = controls.searchQuery,
            isFilterSheetVisible = controls.isFilterSheetVisible,
            isImportingBook = controls.isImportingBook,
            importProgressMessage = controls.importProgressMessage,
            newCloudBackupSuggestion = backupSuggestion,
            isCloudRestoring = controls.isCloudRestoring,
            cloudRestoreProgressMessage = controls.cloudRestoreProgressMessage,
            selectedTab = controls.selectedTab,
            playbackState = playbackState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = LibraryUiState(
            allBooksCount = repository.books.value.size,
            displayedBooks = repository.books.value,
            newCloudBackupSuggestion = repository.newCloudBackupSuggestion.value,
            playbackState = repository.playbackState.value?.forMiniPlayer()
        )
    )

    fun onFilterSelected(filter: LibraryFilter) {
        controlState.update { it.copy(selectedFilter = filter) }
    }

    fun onSortOptionSelected(sortOption: LibrarySortOption) {
        controlState.update {
            it.copy(
                sortOption = sortOption,
                isFilterSheetVisible = false
            )
        }
    }

    fun onViewModeSelected(viewMode: LibraryViewMode) {
        controlState.update { it.copy(viewMode = viewMode) }
    }

    fun onToggleSearch() {
        controlState.update { current ->
            val nextActive = !current.isSearchActive
            current.copy(
                isSearchActive = nextActive,
                searchQuery = if (nextActive) current.searchQuery else ""
            )
        }
    }

    fun onSearchQueryChange(query: String) {
        controlState.update { it.copy(searchQuery = query) }
    }

    fun onOpenFilterSheet() {
        controlState.update { it.copy(isFilterSheetVisible = true) }
    }

    fun onDismissFilterSheet() {
        controlState.update { it.copy(isFilterSheetVisible = false) }
    }

    fun onBookCardClick(bookId: String) {
        repository.selectBookForDetail(bookId)
    }

    fun onDeleteBook(bookId: String) {
        repository.deleteBook(bookId)
    }

    fun onTogglePlayPause() {
        repository.togglePlayPause()
    }

    fun onTabSelected(tab: AppBottomTab) {
        if (tab == AppBottomTab.LIBRARY) {
            controlState.update { it.copy(selectedTab = tab) }
        }
    }

    fun onDismissCloudBackupSuggestion() {
        repository.dismissCloudBackupSuggestion()
    }

    fun onAcceptCloudBackupSuggestion(
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        if (controlState.value.isCloudRestoring) return
        controlState.update {
            it.copy(
                isCloudRestoring = true,
                cloudRestoreProgressMessage = "Đang kết nối Google Drive..."
            )
        }
        viewModelScope.launch {
            val result = try {
                repository.restoreBackupFromGoogleDrive { msg ->
                    controlState.update { it.copy(cloudRestoreProgressMessage = msg) }
                }
            } finally {
                controlState.update {
                    it.copy(
                        isCloudRestoring = false,
                        cloudRestoreProgressMessage = ""
                    )
                }
            }
            result.onSuccess { message ->
                onSuccess(message)
            }.onFailure { err ->
                onError(err.message ?: "Không thể đồng bộ bản sao lưu từ Google Drive")
            }
        }
    }

    fun onImportBookFromUri(
        context: Context,
        uri: Uri,
        onImported: (Book) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        controlState.update {
            it.copy(
                isImportingBook = true,
                importProgressMessage = "Đang phân tích và nạp tệp sách..."
            )
        }
        viewModelScope.launch {
            val result = repository.importBookFromUri(context, uri)
            controlState.update { it.copy(isImportingBook = false, importProgressMessage = "") }
            result.onSuccess { book ->
                onImported(book)
            }.onFailure { err ->
                onError(err.message ?: "Không thể nhập tệp sách này")
            }
        }
    }
}
