package com.reel.phone.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.designsystem.component.PosterCard
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.TrendingCardItem
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SectionMoreViewModel @Inject constructor(
    private val repository: MediaRepository
) : ViewModel() {
    private val _items = MutableStateFlow<List<TrendingCardItem>>(emptyList())
    val items: StateFlow<List<TrendingCardItem>> = _items.asStateFlow()
    private var loadJob: Job? = null

    fun bind(sectionKey: String) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            repository.observeSectionCards(sectionKey, limit = 1000).collect { list ->
                _items.value = list
            }
        }
    }
}

@Composable
fun SectionMoreScreen(
    sectionKey: String,
    title: String,
    onBack: () -> Unit,
    onOpenFilm: (String) -> Unit,
    viewModel: SectionMoreViewModel = hiltViewModel()
) {
    LaunchedEffect(sectionKey) { viewModel.bind(sectionKey) }
    val cards by viewModel.items.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReelColors.Ink)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = ReelColors.Paper)
            }
            Text(
                text = title,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 19.sp,
                color = ReelColors.Paper,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${cards.size} 部",
                fontSize = 12.sp,
                color = ReelColors.Dim,
                modifier = Modifier.padding(end = 16.dp)
            )
        }

        if (cards.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("暂无影片", fontSize = 14.sp, color = ReelColors.Dim)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 40.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(cards, key = { "more:$sectionKey:${it.media.id}" }) { card ->
                    val f = card.media
                    PosterCard(
                        title = f.title,
                        subtitle = listOfNotNull(f.year?.toString(), f.remarks.takeIf(String::isNotBlank)).joinToString(" · "),
                        posterUrl = f.posterUrl,
                        badge = card.badgeText.takeIf(String::isNotBlank),
                        cloudBadge = f.isCloudOnly,
                        referer = f.posterReferer,
                        width = 112.dp,
                        onClick = { onOpenFilm(f.id) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
    }
}
