package com.reel.phone.ui.me

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reel.core.data.MediaRepository
import com.reel.core.designsystem.theme.ReelColors
import com.reel.core.model.HomeSectionDefaults
import com.reel.core.model.HomeSectionPref
import com.reel.phone.ui.motion.lamplitStaggeredEntrance
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeSectionsSettingsViewModel @Inject constructor(
    private val repository: MediaRepository
) : ViewModel() {
    val sections: StateFlow<List<HomeSectionPref>> = repository.observeHomeSectionPrefs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeSectionDefaults.DEFAULT_SECTIONS)

    fun toggle(id: String, enabled: Boolean) {
        val updated = sections.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        viewModelScope.launch { repository.saveHomeSectionPrefs(updated) }
    }

    fun moveUp(index: Int) {
        val list = sections.value.toMutableList()
        if (index <= 0 || index >= list.size) return
        val item = list.removeAt(index)
        list.add(index - 1, item)
        viewModelScope.launch { repository.saveHomeSectionPrefs(list) }
    }

    fun moveDown(index: Int) {
        val list = sections.value.toMutableList()
        if (index < 0 || index >= list.lastIndex) return
        val item = list.removeAt(index)
        list.add(index + 1, item)
        viewModelScope.launch { repository.saveHomeSectionPrefs(list) }
    }

    fun resetDefaults() {
        viewModelScope.launch { repository.resetHomeSectionPrefs() }
    }
}

@Composable
fun HomeSectionsSettingsScreen(
    onBack: () -> Unit,
    viewModel: HomeSectionsSettingsViewModel = hiltViewModel()
) {
    val sections by viewModel.sections.collectAsState()
    val haptic = LocalHapticFeedback.current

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
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = ReelColors.Paper)
            }
            Text(
                text = "首页板块设置",
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                fontSize = 21.sp,
                color = ReelColors.Paper,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { viewModel.resetDefaults() }) {
                Text("恢复默认", color = ReelColors.Lamp, fontSize = 13.sp)
            }
        }

        Text(
            text = "开启/关闭首页各板块或调整上下展示顺序",
            fontSize = 12.sp,
            color = ReelColors.Dim,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
        )

        LazyColumn(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .weight(1f)
                .widthIn(max = 720.dp)
                .align(Alignment.CenterHorizontally)
        ) {
            itemsIndexed(sections, key = { _, s -> s.id }) { idx, sec ->
                Surface(
                    color = ReelColors.Ink2,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, ReelColors.Line),
                    modifier = Modifier
                        .animateItem()
                        .lamplitStaggeredEntrance(idx)
                        .fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = sec.title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (sec.enabled) ReelColors.Paper else ReelColors.Dim
                            )
                            Text(
                                text = if (sec.enabled) "已显示 · 第 ${idx + 1} 位" else "已隐藏",
                                fontSize = 11.5.sp,
                                color = ReelColors.Faint
                            )
                        }
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.moveUp(idx)
                            },
                            enabled = idx > 0
                        ) {
                            Icon(
                                Icons.Default.ArrowUpward,
                                contentDescription = "上移",
                                tint = if (idx > 0) ReelColors.Paper else ReelColors.Line,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.moveDown(idx)
                            },
                            enabled = idx < sections.lastIndex
                        ) {
                            Icon(
                                Icons.Default.ArrowDownward,
                                contentDescription = "下移",
                                tint = if (idx < sections.lastIndex) ReelColors.Paper else ReelColors.Line,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Switch(
                            checked = sec.enabled,
                            onCheckedChange = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggle(sec.id, it)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = ReelColors.LampInk,
                                checkedTrackColor = ReelColors.Lamp,
                                uncheckedThumbColor = ReelColors.Dim,
                                uncheckedTrackColor = ReelColors.Ink
                            )
                        )
                    }
                }
            }
        }
    }
}
