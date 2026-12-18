/*
 * 创建时间：2026-06-27 14:30:00
 *
 * 演职人员 ViewModel：管理 Person 页加载状态，并行加载人员详情和三类作品。
 *
 * 状态机设计：
 * - Loading：正在加载中
 * - Success：加载成功，持有 PersonDetail + Movie/Series/Episode 三类作品
 * - Error：加载失败，持有错误消息
 *
 * 并行加载策略：
 * - 使用 coroutineScope + async/await 并发请求 detail + 三类作品（Movie/Series/Episode）
 * - 对齐桌面端 Person 页性能，避免串行请求
 *
 * 空 section 移除：
 * - 某类作品为空时，UI 不显示该 section（Movie/Series/Episode）
 *
 * 边界纪律：
 * - UI 只依赖 domain 接口，不直接使用 data 层实现
 * - 不吞异常，加载失败时传递错误消息给 UI 层
 * - init 不自动 load()，等待 UI 层传入 personId 后手动触发
 */

package com.vplay.android.ui.person

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vplay.android.core.network.errorDetail
import com.vplay.android.core.network.userFacingErrorMessage
import com.vplay.android.domain.model.BaseItem
import com.vplay.android.domain.model.EmbySession
import com.vplay.android.domain.model.PersonDetail
import com.vplay.android.domain.model.PersonWorkType
import com.vplay.android.domain.repository.EmbyRepository
import com.vplay.android.domain.repository.SessionRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface PersonUiState {
    data object Loading : PersonUiState
    data class Success(val data: PersonUiData) : PersonUiState
    data class Error(val message: String, val detail: String? = null) : PersonUiState
}

data class PersonUiData(
    val detail: PersonDetail,
    val movieWorks: List<BaseItem>,
    val seriesWorks: List<BaseItem>,
    val episodeWorks: List<BaseItem>,
    val session: EmbySession,
)

class PersonViewModel(
    private val embyRepository: EmbyRepository,
    private val sessionRepository: SessionRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow<PersonUiState>(PersonUiState.Loading)
    val uiState: StateFlow<PersonUiState> = _uiState.asStateFlow()

    /**
     * 最后加载的 personId，用于重试
     */
    private var lastPersonId: String? = null
    private var loadJob: Job? = null

    /**
     * 加载人员详情和作品列表
     *
     * @param personId 人员 ID
     *
     * 并行加载：
     * - detail：人员基本信息
     * - movieWorks：电影作品
     * - seriesWorks：剧集作品
     * - episodeWorks：单集作品
     */
    fun load(personId: String) {
        lastPersonId = personId

        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val previous = (_uiState.value as? PersonUiState.Success)?.data
            if (previous?.detail?.id != personId) _uiState.value = PersonUiState.Loading
            try {
                val session = sessionRepository.loadSession()
                    ?: throw IllegalStateException("未登录，请先登录")
                // 从单集返回时保留同一会话的作品列表，避免重新加载时丢失滚动位置。
                if (previous?.session != session) _uiState.value = PersonUiState.Loading

                // 子任务失败在局部作用域内收敛，由外层转换成页面错误。
                val data = coroutineScope {
                    val detailDeferred = async {
                        embyRepository.getPersonDetail(session, personId)
                    }
                    val movieWorksDeferred = async {
                        embyRepository.getPersonWorks(
                            session, personId, PersonWorkType.Movie, 0, 24
                        ).items
                    }
                    val seriesWorksDeferred = async {
                        embyRepository.getPersonWorks(
                            session, personId, PersonWorkType.Series, 0, 24
                        ).items
                    }
                    val episodeWorksDeferred = async {
                        embyRepository.getPersonWorks(
                            session, personId, PersonWorkType.Episode, 0, 24
                        ).items
                    }

                    val detail = detailDeferred.await()
                    val movieWorks = movieWorksDeferred.await()
                    val seriesWorks = seriesWorksDeferred.await()
                    val episodeWorks = episodeWorksDeferred.await().distinctBy { it.id }

                    PersonUiData(
                        detail = detail,
                        movieWorks = movieWorks,
                        seriesWorks = seriesWorks,
                        episodeWorks = episodeWorks,
                        session = session,
                    )
                }
                _uiState.value = PersonUiState.Success(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = PersonUiState.Error(
                    message = userFacingErrorMessage(e, fallback = "加载失败，请重试"),
                    detail = errorDetail(e),
                )
            }
        }
    }

    /**
     * 重试加载（使用最后一次的 personId）
     */
    fun retry() {
        lastPersonId?.let { load(it) }
    }
}
