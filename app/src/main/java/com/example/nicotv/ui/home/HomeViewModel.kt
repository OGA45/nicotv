package com.example.nicotv.ui.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nicotv.data.model.NicoException
import com.example.nicotv.data.model.RankingTerm
import com.example.nicotv.data.model.VideoSummary
import com.example.nicotv.data.remote.NicoEndpoints
import com.example.nicotv.data.repo.VideoRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface RowStatus {
    data object Idle : RowStatus
    data object Loading : RowStatus
    data class Loaded(val items: List<VideoSummary>) : RowStatus
    data class Error(val message: String) : RowStatus
}

data class HomeRow(val title: String, val genre: String, val term: RankingTerm, val status: RowStatus = RowStatus.Idle)

/** Holds ranking rows for the process lifetime of the back stack entry; rows load one after another. */
class HomeViewModel(private val repo: VideoRepository) : ViewModel() {

    private val genreNames = NicoEndpoints.RANKING_GENRES.toMap()
    private val popularGenres = listOf("game", "anime", "music_sound", "entertainment", "sports")

    var rows by mutableStateOf(
        buildList {
            add(HomeRow("総合 24時間", "all", RankingTerm.Day))
            add(HomeRow("総合 毎時", "all", RankingTerm.Hour))
            popularGenres.forEach { add(HomeRow("${genreNames[it] ?: it} 24時間", it, RankingTerm.Day)) }
        },
    )
        private set

    private var job: Job? = null

    init { loadPending() }

    fun retry(index: Int) {
        update(index, RowStatus.Idle)
        loadPending()
    }

    private fun update(index: Int, status: RowStatus) {
        rows = rows.toMutableList().also { it[index] = it[index].copy(status = status) }
    }

    private fun loadPending() {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            while (true) {
                val i = rows.indexOfFirst { it.status is RowStatus.Idle }
                if (i < 0) break
                val row = rows[i]
                update(i, RowStatus.Loading)
                try {
                    update(i, RowStatus.Loaded(repo.ranking(row.genre, row.term)))
                } catch (e: NicoException) {
                    update(i, RowStatus.Error(e.message ?: "読み込みに失敗しました"))
                }
                delay(200) // be gentle with the server
            }
        }
    }
}
