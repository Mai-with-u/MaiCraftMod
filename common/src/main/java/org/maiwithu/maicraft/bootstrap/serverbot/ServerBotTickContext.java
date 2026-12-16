// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.bootstrap.serverbot;

import org.maiwithu.maicraft.game.player.PlayerContext;
import org.maiwithu.maicraft.kernel.task.TickContext;

/** 服务端角色本刻的任务推进上下文：游戏刻数加上当刻的角色现场。 */
record ServerBotTickContext(long gameTick, PlayerContext player) implements TickContext {}
