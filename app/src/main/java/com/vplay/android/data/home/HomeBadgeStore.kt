/*
 * 创建时间：2026-07-01 16:20:00
 *
 * 首页 NEW 徽标状态存储：跨重开保留每个媒体库当前有效的 NEW 条目集合。
 *
 * 业务规则：
 * - 首次打开首页只记录基线，不写 NEW。
 * - 刷新后只保留本轮新出现的条目。
 * - NEW 超过 24 小时自动失效。
 */

package com.vplay.android.data.home

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.vplay.android.core.serialization.AppJson
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.Serializable

private val Context.homeBadgeDataStore: DataStore<Preferences> by preferencesDataStore(name = "vplay_home_badges")

interface HomeBadgeStore {
    suspend fun loadActiveBadges(nowMillis: Long): Map<String, Set<String>>
    suspend fun replaceBadges(viewId: String, itemIds: Set<String>, nowMillis: Long)
}

class DataStoreHomeBadgeStore(
    private val context: Context,
) : HomeBadgeStore {
    private object PreferencesKeys {
        val BADGES_JSON = stringPreferencesKey("badges_json")
    }

    override suspend fun loadActiveBadges(nowMillis: Long): Map<String, Set<String>> {
        val persisted = loadPersisted()
        val validBadges = persisted.byView
            .filterValues { entry -> nowMillis - entry.markedAtMillis < HOME_BADGE_TTL_MILLIS }
            .mapValues { (_, entry) -> entry.ids.toSet() }
            .filterValues { it.isNotEmpty() }
        if (validBadges.keys != persisted.byView.keys) {
            savePersisted(
                PersistedHomeBadges(
                    byView = validBadges.mapValues { (_, ids) ->
                        PersistedBadgeEntry(
                            ids = ids.toList(),
                            markedAtMillis = nowMillis,
                        )
                    },
                ),
            )
        }
        return validBadges
    }

    override suspend fun replaceBadges(viewId: String, itemIds: Set<String>, nowMillis: Long) {
        val persisted = loadPersisted()
        val nextByView = persisted.byView.toMutableMap()
        if (itemIds.isEmpty()) {
            nextByView.remove(viewId)
        } else {
            nextByView[viewId] = PersistedBadgeEntry(
                ids = itemIds.toList(),
                markedAtMillis = nowMillis,
            )
        }
        savePersisted(PersistedHomeBadges(byView = nextByView))
    }

    private suspend fun loadPersisted(): PersistedHomeBadges {
        val raw = context.homeBadgeDataStore.data.firstOrNull()?.get(PreferencesKeys.BADGES_JSON)
            ?: return PersistedHomeBadges()
        return runCatching {
            AppJson.decodeFromString<PersistedHomeBadges>(raw)
        }.getOrDefault(PersistedHomeBadges())
    }

    private suspend fun savePersisted(state: PersistedHomeBadges) {
        context.homeBadgeDataStore.edit { preferences ->
            if (state.byView.isEmpty()) {
                preferences.remove(PreferencesKeys.BADGES_JSON)
            } else {
                preferences[PreferencesKeys.BADGES_JSON] = AppJson.encodeToString(state)
            }
        }
    }
}

@Serializable
private data class PersistedHomeBadges(
    val byView: Map<String, PersistedBadgeEntry> = emptyMap(),
)

@Serializable
private data class PersistedBadgeEntry(
    val ids: List<String> = emptyList(),
    val markedAtMillis: Long = 0L,
)

internal const val HOME_BADGE_TTL_MILLIS = 24L * 60L * 60L * 1000L
