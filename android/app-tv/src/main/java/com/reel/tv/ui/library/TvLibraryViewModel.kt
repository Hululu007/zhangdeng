package com.reel.tv.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.model.MediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class TvLibraryViewModel @Inject constructor(
    private val repo: MediaRepository
) : ViewModel() {

    val categories = listOf("全部", "国产剧", "国产电影", "海外影视", "综艺", "动漫", "少儿")
    private val _selectedCategory = MutableStateFlow("全部")
    val selectedCategory: StateFlow<String> = _selectedCategory

    @OptIn(ExperimentalCoroutinesApi::class)
    val items: StateFlow<List<MediaItem>> = _selectedCategory
        .flatMapLatest { cat ->
            repo.observeAggregatedLibrary(
                category = if (cat == "全部") null else cat,
                limit = 1000
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun selectCategory(category: String) {
        _selectedCategory.value = category
    }

    fun cacheMedia(item: MediaItem) {
        repo.cacheMedia(item)
    }
}
