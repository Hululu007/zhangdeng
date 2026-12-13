package com.reel.phone.ui.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.data.home.CategoryMapper
import com.reel.core.designsystem.component.PosterImage
import com.reel.core.designsystem.component.SourceChip
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.AggregatedVod
import com.reel.core.model.MediaItem
import com.reel.core.model.MediaKind
import com.reel.phone.ui.motion.lamplitPressable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SearchResultEntry(
    val id: String,
    val title: String,
    val year: Int?,
    val kind: MediaKind,
    val posterUrl: String?,
    val remarks: String,
    val routeCount: Int,
    val isShortDrama: Boolean,
    val filterTag: String // "剧集" | "电影" | "动漫" | "综艺" | "短剧"
)

data class SearchUiState(
    val scope: String = "home", // "home" | "library" | "short_drama"
    val query: String = "",
    val searching: Boolean = false,
    val results: List<SearchResultEntry> = emptyList(),
    val suggestions: List<MediaRepository.SearchSuggestion> = emptyList(),
    val activeFilter: String = "全部",
    val searched: Boolean = false,
    val history: List<String> = emptyList()
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: MediaRepository
) : ViewModel() {
    private val scopeFlow = MutableStateFlow("home")
    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()
    private var searchJob: Job? = null
    private var suggestJob: Job? = null

    init {
        viewModelScope.launch {
            scopeFlow.flatMapLatest { sc ->
                repository.observeSearchHistory(sc)
            }.collect { hist ->
                _state.update { it.copy(history = hist) }
            }
        }
    }

    fun setScope(scope: String) {
        if (scopeFlow.value != scope) {
            scopeFlow.value = scope
            _state.update { it.copy(scope = scope, activeFilter = "全部") }
        }
    }

    fun updateQuery(q: String) {
        val trimmed = q.trim()
        _state.update {
            it.copy(
                query = q,
                searched = false,
                searching = false,
                results = if (trimmed.isEmpty()) emptyList() else it.results,
                suggestions = if (trimmed.isEmpty()) emptyList() else it.suggestions
            )
        }
        suggestJob?.cancel()
        if (trimmed.isEmpty()) return
        val scope = _state.value.scope
        suggestJob = viewModelScope.launch {
            delay(150)
            runCatching {
                repository.suggestTitlesFlow(trimmed, scope).collect { list ->
                    if (!_state.value.searched && _state.value.query.trim() == trimmed) {
                        _state.update { it.copy(suggestions = list) }
                    }
                }
            }
        }
    }

    fun selectFilter(filter: String) {
        _state.update { it.copy(activeFilter = filter) }
    }

    fun removeHistoryItem(keyword: String) {
        val sc = scopeFlow.value
        viewModelScope.launch { repository.removeSearchHistory(keyword, sc) }
    }

    fun clearHistory() {
        val sc = scopeFlow.value
        viewModelScope.launch { repository.clearSearchHistory(sc) }
    }

    fun submit(overrideQuery: String? = null) {
        val kw = (overrideQuery ?: _state.value.query).trim()
        if (kw.isBlank()) return
        val scope = scopeFlow.value
        suggestJob?.cancel()
        searchJob?.cancel()
        _state.update {
            it.copy(
                query = kw,
                searching = true,
                searched = true,
                results = emptyList(),
                suggestions = emptyList(),
                activeFilter = "全部"
            )
        }
        searchJob = viewModelScope.launch {
            repository.addSearchHistory(kw, scope)
            runCatching {
                repository.searchStreaming(kw, scope).collect { items ->
                    val entries = items.map { item ->
                        SearchResultEntry(
                            id = item.id,
                            title = item.title,
                            year = item.year,
                            kind = item.kind,
                            posterUrl = item.posterUrl,
                            remarks = item.remarks,
                            routeCount = item.routes.size,
                            isShortDrama = item.isShortDrama,
                            filterTag = kindToFilterTag(item.kind, isShortDrama = item.isShortDrama)
                        )
                    }
                    _state.update { it.copy(results = entries) }
                }
            }
            _state.update { it.copy(searching = false) }
        }
    }

    private fun toEntryAndCache(vod: AggregatedVod): SearchResultEntry {
        val fromShortSite = vod.routes.isNotEmpty() && vod.routes.all { r ->
            CategoryMapper.isShortDramaSite(r.siteKey, r.siteName)
        }
        val isShort = fromShortSite || CategoryMapper.isLikelyShortDrama("", vod.title, vod.remarks)
        val id = "agg:${vod.normalizedTitle}"
        repository.cacheMedia(
            MediaItem(
                id = id,
                title = vod.title,
                year = vod.year,
                kind = vod.kind,
                posterUrl = vod.posterUrl,
                routes = vod.routes,
                remarks = vod.remarks,
                isShortDrama = isShort
            )
        )
        return SearchResultEntry(
            id = id,
            title = vod.title,
            year = vod.year,
            kind = vod.kind,
            posterUrl = vod.posterUrl,
            remarks = vod.remarks,
            routeCount = vod.routes.size,
            isShortDrama = isShort,
            filterTag = kindToFilterTag(vod.kind, isShortDrama = isShort)
        )
    }

    private fun kindToFilterTag(kind: MediaKind, isShortDrama: Boolean): String = when {
        isShortDrama -> "短剧"
        kind == MediaKind.ANIME -> "动漫"
        kind == MediaKind.VARIETY -> "综艺"
        kind == MediaKind.MOVIE || kind == MediaKind.DOCUMENTARY -> "电影"
        else -> "剧集"
    }
}

@Composable
fun SearchScreen(
    scope: String = "home",
    onBack: () -> Unit,
    onOpenFilm: (String) -> Unit,
    viewModel: SearchViewModel = hiltViewModel()
) {
    LaunchedEffect(scope) { viewModel.setScope(scope) }
    val state by viewModel.state.collectAsState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (state.query.isBlank() && !state.searched) {
            delay(180L)
            runCatching { focusRequester.requestFocus() }
        }
    }
    val submitAndHideKeyboard: (String?) -> Unit = { override ->
        keyboard?.hide()
        viewModel.submit(override)
    }

    val filterTabs = remember(scope) {
        when (scope) {
            "library" -> listOf("全部", "剧集", "电影", "动漫", "综艺")
            "short_drama" -> emptyList()
            else -> listOf("全部", "剧集", "电影", "动漫", "综艺", "短剧")
        }
    }

    val placeholderText = when (scope) {
        "library" -> "搜索片库影视（已过滤短剧）"
        "short_drama" -> "搜索短剧名称"
        else -> "搜索片名、导演、演员"
    }

    val displayedResults = remember(state.results, state.activeFilter, filterTabs) {
        if (filterTabs.isEmpty() || state.activeFilter == "全部") {
            state.results
        } else {
            state.results.filter { it.filterTag == state.activeFilter }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
            .statusBarsPadding()
    ) {
        // Search Input Bar
        Row(
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .fillMaxWidth()
                .background(ReelColors.Ink2, RoundedCornerShape(24.dp))
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = ReelColors.Paper)
            }
            TextField(
                value = state.query,
                onValueChange = viewModel::updateQuery,
                placeholder = { Text(placeholderText, color = ReelColors.Faint, fontSize = 14.sp) },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = ReelColors.Paper,
                    unfocusedTextColor = ReelColors.Paper
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitAndHideKeyboard(null) }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester)
            )
            if (state.query.isNotBlank()) {
                IconButton(onClick = { viewModel.updateQuery("") }) {
                    Icon(Icons.Default.Close, contentDescription = "清除", tint = ReelColors.Dim, modifier = Modifier.size(18.dp))
                }
            }
            IconButton(onClick = { submitAndHideKeyboard(null) }) {
                Icon(Icons.Default.Search, contentDescription = "搜索", tint = ReelColors.Lamp)
            }
        }

        // Scoped type filter chips (when searched & results exist & scope supports filtering)
        if (state.searched && !state.searching && state.results.isNotEmpty() && filterTabs.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 10.dp)
            ) {
                items(filterTabs, key = { it }) { tag ->
                    val count = if (tag == "全部") state.results.size else state.results.count { it.filterTag == tag }
                    SourceChip(
                        label = tag,
                        detail = if (count > 0) "$count" else null,
                        selected = state.activeFilter == tag,
                        onClick = { viewModel.selectFilter(tag) }
                    )
                }
            }
        }

        if (state.searching && state.results.isNotEmpty()) {
            LinearProgressIndicator(
                color = ReelColors.Lamp,
                trackColor = ReelColors.Ink2,
                modifier = Modifier.fillMaxWidth().height(2.dp)
            )
        }

        when {
            state.searching && state.results.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ReelColors.Lamp)
                }
            }
            !state.searched && state.query.isNotBlank() -> {
                // Live Title Autocomplete Suggestions (hot titles ranked first)
                if (state.suggestions.isNotEmpty()) {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(state.suggestions, key = { "sug:${it.title}:${it.year}" }) { s ->
                            Row(
                                modifier = Modifier
                                    .animateItem()
                                    .fillMaxWidth()
                                    .clickable { submitAndHideKeyboard(s.title) }
                                    .padding(vertical = 12.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = null,
                                    tint = if (s.isLocalHot) ReelColors.Lamp else ReelColors.Dim,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = s.title,
                                    fontSize = 15.sp,
                                    color = ReelColors.Paper,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                if (s.isLocalHot) {
                                    Surface(
                                        color = ReelColors.Lamp.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(4.dp)
                                    ) {
                                        Text(
                                            text = "热播",
                                            fontSize = 10.sp,
                                            color = ReelColors.Lamp,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                if (s.tag.isNotBlank()) {
                                    Text(
                                        text = s.tag,
                                        fontSize = 11.5.sp,
                                        color = ReelColors.Dim
                                    )
                                }
                            }
                            HorizontalDivider(color = ReelColors.Line)
                        }
                    }
                } else {
                    Box(Modifier.fillMaxSize().padding(bottom = 80.dp), contentAlignment = Alignment.Center) {
                        Text("按回车或点击右侧搜索图标查找「${state.query.trim()}」", fontSize = 13.5.sp, color = ReelColors.Dim)
                    }
                }
            }
            !state.searched -> {
                // Manageable Search History
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    if (state.history.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("搜索历史", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ReelColors.Paper)
                            TextButton(onClick = { viewModel.clearHistory() }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = ReelColors.Dim, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("清空", fontSize = 12.sp, color = ReelColors.Dim)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.history, key = { it }) { kw ->
                                Surface(
                                    color = ReelColors.Ink2,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, ReelColors.Line),
                                    modifier = Modifier
                                        .animateItem()
                                        .fillMaxWidth()
                                        .lamplitPressable(scaleDown = 0.98f) { submitAndHideKeyboard(kw) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.History, contentDescription = null, tint = ReelColors.Dim, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(10.dp))
                                        Text(kw, fontSize = 14.sp, color = ReelColors.Paper, modifier = Modifier.weight(1f))
                                        IconButton(
                                            onClick = { viewModel.removeHistoryItem(kw) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "删除历史", tint = ReelColors.Faint, modifier = Modifier.size(15.dp))
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Box(Modifier.fillMaxSize().padding(bottom = 80.dp), contentAlignment = Alignment.Center) {
                            Text("输入关键词开始搜索", fontSize = 13.5.sp, color = ReelColors.Dim)
                        }
                    }
                }
            }
            displayedResults.isEmpty() -> {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (state.results.isNotEmpty()) {
                            "「${state.activeFilter}」分类下暂无匹配结果，可切换其他类型查看。"
                        } else {
                            "没有找到「${state.query}」。\n可换个片名，或在「我的 → 影视源设置」中启用更多站点。"
                        },
                        color = ReelColors.Dim,
                        fontSize = 14.sp
                    )
                }
            }
            else -> {
                LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                    item {
                        Text(
                            "找到 ${displayedResults.size} 部，同名线路已自动合并",
                            fontSize = 12.sp,
                            color = ReelColors.Dim,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    items(displayedResults, key = { "${it.id}_${it.year}" }) { entry ->
                        Row(
                            modifier = Modifier
                                .animateItem()
                                .fillMaxWidth()
                                .lamplitPressable(scaleDown = 0.98f) { onOpenFilm(entry.id) }
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            PosterImage(url = entry.posterUrl, contentDescription = entry.title, modifier = Modifier.width(64.dp))
                            Column(Modifier.weight(1f)) {
                                Text(entry.title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = ReelColors.Paper)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    listOfNotNull(
                                        entry.year?.toString(),
                                        entry.filterTag,
                                        entry.remarks.takeIf(String::isNotBlank)
                                    ).joinToString(" · "),
                                    fontSize = 12.5.sp,
                                    color = ReelColors.Dim
                                )
                                Spacer(Modifier.height(6.dp))
                                Text("${entry.routeCount} 个线路可播", fontSize = 12.sp, color = ReelColors.Lamp)
                            }
                        }
                        HorizontalDivider(color = ReelColors.Line)
                    }
                }
            }
        }
    }
}
