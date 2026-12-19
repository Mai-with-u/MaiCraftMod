// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.server.compat.ae2;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.maiwithu.maicraft.server.ServerOperationRegistry;
import org.maiwithu.maicraft.server.compat.ServerCompatRegistry;

/** AE2 的服务端联动入口：登记只读操作 ae2.network 与 ae2.device，回答键的写出按登记走 neoforge 读写实现。 */
class Ae2ServerCompatTest {

    @Test
    void 登记只读操作ae2点network与ae2点device() {
        ServerOperationRegistry operations = new ServerOperationRegistry();
        new ServerCompatRegistry(operations).add(new Ae2ServerCompat((level, at) -> Optional.empty()));
        assertTrue(operations.registered(Ae2ServerCompat.OPERATION));
        assertTrue(operations.registered(Ae2ServerCompat.DEVICE_OPERATION));
    }
}
