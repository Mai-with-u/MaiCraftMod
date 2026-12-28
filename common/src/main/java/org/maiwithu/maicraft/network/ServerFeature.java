// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.network;

import com.google.gson.JsonObject;
import java.util.function.Predicate;

/** 协商时的版本和策略；实际执行前会重新检查实时策略。 */
public record ServerFeature(String operationId, int version, boolean mutating, boolean enabled,
                            JsonObject limits, Predicate<JsonObject> download) {
    // 下载判断只由服务端处理器登记，不信任客户端自行声明只读。普通写操作没有下载分支。
    public ServerFeature(String operationId, int version, boolean mutating, boolean enabled, JsonObject limits) {
        this(operationId, version, mutating, enabled, limits, body -> false);
    }

    public ServerFeature {
        if (operationId == null || !operationId.matches("[a-z][a-z0-9_.]{0,79}") || version < 1)
            throw new IllegalArgumentException("Invalid operation descriptor");
        limits = limits.deepCopy();
        ProtocolJson.encode(limits);
    }

    @Override public JsonObject limits() { return limits.deepCopy(); }

    JsonObject json() {
        JsonObject json = new JsonObject();
        json.addProperty("version", version);
        json.addProperty("mutating", mutating);
        json.addProperty("enabled", enabled);
        json.add("limits", limits());
        return json;
    }
}
