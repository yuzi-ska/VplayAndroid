/*
 * 创建时间：2026-06-21 12:00:00
 *
 * 设备 ID 提供者：使用 DataStore Preferences 持久化稳定 UUID。
 *
 * 稳定性：设备 ID 首次生成后保持不变，应用卸载/重新安装会重置。
 * 用途：Emby 认证头 DeviceId 字段，用于服务端识别设备。
 * 同步策略：suspend 函数，内部通过 DataStore 确保 IO 操作在后台线程。
 */

package com.vplay.android.core.util

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.firstOrNull
import java.util.UUID

private val Context.deviceIdDataStore: DataStore<Preferences> by preferencesDataStore(name = "device_id")

object DeviceIdProvider {

    private val KEY_DEVICE_ID = stringPreferencesKey("device_id")

    suspend fun getOrCreate(context: Context): String {
        val dataStore = context.deviceIdDataStore

        // 先尝试读取已存在的 ID
        val existingId = dataStore.data.firstOrNull()?.get(KEY_DEVICE_ID)
        if (existingId != null) {
            return existingId
        }

        // 生成新 ID 并持久化
        val newId = UUID.randomUUID().toString()
        dataStore.edit { preferences ->
            preferences[KEY_DEVICE_ID] = newId
        }

        return newId
    }
}
