// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.mcp.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Properties;
import org.junit.jupiter.api.Test;

/** 构建版本标识的拼装测试：正常构建、脏工作区、取不到提交与资源缺失四种输入都不报空版本。 */
class BuildVersionIdentifierTest {

    @Test
    void normalBuildReportsVersionPlusCommitHash() {
        assertEquals("1.0.0-rc5+abc1234",
                new BuildVersionIdentifier("1.0.0-rc5", "abc1234", false).identifier());
    }

    @Test
    void dirtyWorkingTreeAppendsDirtySuffix() {
        assertEquals("1.0.0-rc5+abc1234.dirty",
                new BuildVersionIdentifier("1.0.0-rc5", "abc1234", true).identifier());
    }

    @Test
    void missingCommitReportsBareVersion() {
        assertEquals("1.0.0-rc5", new BuildVersionIdentifier("1.0.0-rc5", "", false).identifier());
        assertEquals("1.0.0-rc5", new BuildVersionIdentifier("1.0.0-rc5", null, true).identifier());
    }

    @Test
    void missingResourceFallsBackToUnknownButNeverBlank() {
        assertEquals("unknown", BuildVersionIdentifier.fromStream(null).identifier());
    }

    @Test
    void incompletePropertiesFallBackToUnknownVersion() {
        Properties empty = new Properties();
        assertEquals("unknown", BuildVersionIdentifier.fromProperties(empty).identifier());
        // 只有版本、没有构建信息时：报发布版本本身，构建提交按取不到处理。
        Properties versionOnly = new Properties();
        versionOnly.setProperty("version", "1.0.0-rc5");
        assertEquals("1.0.0-rc5", BuildVersionIdentifier.fromProperties(versionOnly).identifier());
    }

    @Test
    void classpathResourceYieldsNonBlankIdentifier() {
        // 测试类路径上有经资源处理展开的真实 maicraft-build.properties；这里只验证读得出非空标识。
        assertFalse(BuildVersionIdentifier.fromClasspath().identifier().isBlank());
    }
}
