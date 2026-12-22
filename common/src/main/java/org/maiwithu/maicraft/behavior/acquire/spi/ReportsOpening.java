// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.acquire.spi;

import java.util.OptionalInt;

/** 搬动任何东西前同步到的主需求件数。没读到、另有机器留料或通报限制都不提供经验。 */
public interface ReportsOpening {
    default OptionalInt firstCount() { return OptionalInt.empty(); }
}
