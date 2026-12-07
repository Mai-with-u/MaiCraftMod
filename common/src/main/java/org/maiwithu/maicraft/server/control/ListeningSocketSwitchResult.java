// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

import org.jetbrains.annotations.Nullable;

/**
 * 一次监听端口切换的现场结论：服主命令与宿主都要如实知道搬到了哪、为什么失败、有没有回退。
 * 切换总是先停旧服务再起新的，旧连接断开不算失败；失败指的是新端口没能起来监听。
 *
 * @param requestedSocketNumber 要求搬过去的端口
 * @param previousSocketNumber  切换前实际监听的端口；原本无监听时为 -1
 * @param listeningSocketNumber 切换后实际监听的端口；切换后无监听时为 -1
 * @param failure               新端口没起来的结论句；搬移成功或无需搬移时为 null
 * @param persisted             最终实际监听的端口已写回配置文件
 * @param persistFailure        配置写不回的结论句；写回成功或没要求写回时为 null
 */
public record ListeningSocketSwitchResult(
        int requestedSocketNumber,
        int previousSocketNumber,
        int listeningSocketNumber,
        @Nullable String failure,
        boolean persisted,
        @Nullable String persistFailure) {

    /** 请求的端口本来就在监听，没有做任何搬移。 */
    public static ListeningSocketSwitchResult unchanged(int socketNumber, int previousSocketNumber) {
        return new ListeningSocketSwitchResult(socketNumber, previousSocketNumber, socketNumber, null, false, null);
    }

    /** 成功在给定端口监听。 */
    public static ListeningSocketSwitchResult moved(int requestedSocketNumber, int previousSocketNumber,
                                                    int actualSocketNumber) {
        return new ListeningSocketSwitchResult(requestedSocketNumber, previousSocketNumber, actualSocketNumber,
                null, false, null);
    }

    /** 请求端口非法，现服务没有动。 */
    public static ListeningSocketSwitchResult rejected(int requestedSocketNumber, int previousSocketNumber,
                                                       String reason) {
        return new ListeningSocketSwitchResult(requestedSocketNumber, previousSocketNumber, previousSocketNumber,
                reason, false, null);
    }

    /** 新端口没起来；actualSocketNumber 为恢复后的原端口（已回退），为 -1 表示当前无监听。 */
    public static ListeningSocketSwitchResult failed(int requestedSocketNumber, int previousSocketNumber,
                                                     int actualSocketNumber, String reason) {
        return new ListeningSocketSwitchResult(requestedSocketNumber, previousSocketNumber, actualSocketNumber,
                reason, false, null);
    }

    /** 附加"最终端口已写回配置"的结论。 */
    public ListeningSocketSwitchResult withPersisted() {
        return new ListeningSocketSwitchResult(requestedSocketNumber, previousSocketNumber, listeningSocketNumber,
                failure, true, null);
    }

    /** 附加"配置写不回"的结论。 */
    public ListeningSocketSwitchResult withPersistFailure(String persistFailure) {
        return new ListeningSocketSwitchResult(requestedSocketNumber, previousSocketNumber, listeningSocketNumber,
                failure, persisted, persistFailure);
    }
}
