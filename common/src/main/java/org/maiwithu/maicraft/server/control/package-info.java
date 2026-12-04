// SPDX-License-Identifier: GPL-3.0-only
/**
 * 服务端角色控制与安全策略：读写服务端配置文件中的 {@code serverBot} 配置段、判断允许时段与时长/空闲/TPS 限制、
 * 定义服务端角色生命周期窄接口，并提供 {@code /control/*} 管理路由分发。
 *
 * <p>定时排程主控权归独立的服务端侧 MaiCraft Agent；本包只负责服务端一侧的安全限制、状态查询与唤醒/休眠控制，
 * 不主动发起反向回调，也不依赖 MCP 传输层或客户端类。
 */
package org.maiwithu.maicraft.server.control;
