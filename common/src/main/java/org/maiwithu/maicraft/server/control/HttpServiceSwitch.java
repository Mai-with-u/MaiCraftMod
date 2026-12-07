// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.control;

/**
 * 服务端 HTTP 服务的搬移能力：由运行现场实现并登记到控制宿主，宿主自己不持有 HTTP 服务。
 */
public interface HttpServiceSwitch {

    /** 停旧起新把监听搬到给定端口；失败时实现方自行回退原端口，并把现场如实记进结果。 */
    ListeningSocketSwitchResult switchTo(int socketNumber);
}
