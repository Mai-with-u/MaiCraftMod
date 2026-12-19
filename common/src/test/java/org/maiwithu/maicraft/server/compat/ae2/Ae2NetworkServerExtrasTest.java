// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.ae2;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** AE2 服务端网络扩展明细接口：没接扩展实现时的空实现不追加任何扩展字段。 */
class Ae2NetworkServerExtrasTest {

    @Test
    void 空扩展实现永远返回空() {
        assertTrue(Ae2NetworkServerExtras.NONE.detail(null, null).isEmpty());
    }
}
