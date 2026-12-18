/*
 * 创建时间：2026-06-23 12:00:00
 *
 * 设备能力 profile 标记接口：用于保持分层边界。
 *
 * 设计原则：
 * - domain 层只定义标记接口，不依赖具体实现
 * - data 层的 DeviceProfileDto 实现此接口
 * - 实际构造由 playback 层提供（AndroidDeviceProfile）
 *
 * 注意：此设计避免 domain 层依赖 data 层，
 *       同时保持类型安全。
 */

package com.vplay.android.domain.model

interface DeviceProfile
