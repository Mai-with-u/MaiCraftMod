// SPDX-License-Identifier: GPL-3.0-only
/**
 * 服务端角色的运行时宿主与接线：按服务端实例挂角色现场（世界作用域、感知、移动输入、
 * 聊天与日志同步、每刻巡检），并把拿东西、建造、出行、生存需求这些能力接到服务端执行端上。
 *
 * <p>客户是启动登记（包根的 {@code ServerStartup} 经 {@code ServerBotHosts} 按服务端实例
 * 挂接与收尾）和服务端管理路由（{@code server.control} 的 {@code /control/*} 经
 * {@code ServerBotHost} 读写角色现场）。
 *
 * <p>可以依赖：全部层。不可以被依赖：任何层都不得引用本包。
 */
package org.maiwithu.maicraft.bootstrap.serverbot;
