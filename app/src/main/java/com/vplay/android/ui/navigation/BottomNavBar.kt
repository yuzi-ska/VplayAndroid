/*
 * 创建时间：2026-06-28 10:30:00
 *
 * 底部导航栏：Material 3 NavigationBar，4 个顶级 tab（首页/媒体库/收藏/设置）。
 *
 * 为什么用 NavigationBar 而非旧 BottomNavigation：
 * - Material 3 Expressive 规范，Android 14-17 风格
 * - 对齐原项目 emby-play sidebar 的「主页+收藏」顶级导航语义，Android 用底栏适配移动端
 *
 * 底栏只在顶级 tab 屏（Home/Library/Favorites/Settings）显示，Detail/Person/Player/Search
 * 全屏隐藏，由 VplayApp 的 showBottomBar 判断，本组件只负责渲染。
 */

package com.vplay.android.ui.navigation

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private data class BottomTab(
    val route: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

private val bottomTabs = listOf(
    BottomTab(Routes.HOME, "首页", Icons.Filled.Home),
    BottomTab(Routes.LIBRARY, "媒体库", Icons.Filled.VideoLibrary),
    BottomTab(Routes.FAVORITES, "收藏", Icons.Filled.Favorite),
    BottomTab(Routes.SETTINGS, "设置", Icons.Filled.Settings),
)

@Composable
fun BottomNavBar(
    currentRoute: String?,
    onTabSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationBar(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
    ) {
        bottomTabs.forEach { tab ->
            // library 路由带可选 viewId 时 destination.route 为 "library?viewId={viewId}"，用前缀匹配命中底栏选中态
            val isSelected = currentRoute == tab.route ||
                (tab.route == Routes.LIBRARY && currentRoute?.startsWith("library") == true)
            NavigationBarItem(
                selected = isSelected,
                onClick = { onTabSelect(tab.route) },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

/** 宽屏/折叠屏展开态左侧导航栏，与 [BottomNavBar] 共用同一组顶级 tab 与选中语义。 */
@Composable
fun SideNavRail(
    currentRoute: String?,
    onTabSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    NavigationRail(
        modifier = modifier.fillMaxHeight(),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Spacer(modifier = Modifier.weight(1f))
        bottomTabs.forEach { tab ->
            val isSelected = currentRoute == tab.route ||
                (tab.route == Routes.LIBRARY && currentRoute?.startsWith("library") == true)
            NavigationRailItem(
                selected = isSelected,
                onClick = { onTabSelect(tab.route) },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label) },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
        Spacer(modifier = Modifier.weight(1f))
    }
}
