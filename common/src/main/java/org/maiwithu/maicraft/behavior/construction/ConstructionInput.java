// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.behavior.construction;

import java.util.Objects;

import org.maiwithu.maicraft.game.interaction.DigTool;
import org.maiwithu.maicraft.kernel.goal.Permissions;

/**
 * 一次施工的输入：绝对坐标的蓝图、这次任务的许可、用途标签（备料与临时方块记账都带着它）。
 *
 * @param blueprint       要变成现实的蓝图
 * @param permissions     能拆改到什么程度
 * @param purpose         用途，例如"施工"或"照明"
 * @param fixturesSkipped 结构文件里没装的摆设实体数；不是从结构文件来的为空，结果里不写
 * @param recorder        收场时记账的那一步（盖房子记建筑档案）；不记账传 {@link RecordsConstruction#NONE}
 * @param digTool         目标里点名的挖方块工具：清障要挖方块时只用那一件，身上没有就直接失败；null 自动挑
 */
public record ConstructionInput(Blueprint blueprint, Permissions permissions, String purpose, Integer fixturesSkipped,
                                RecordsConstruction recorder, DigTool digTool, SurveyRequest survey) {

    /** 内部动作沿用各自挑好的落点，主动建造在入口附上勘查请求。 */
    public ConstructionInput(Blueprint blueprint, Permissions permissions, String purpose, Integer fixturesSkipped,
            RecordsConstruction recorder, DigTool digTool) {
        this(blueprint, permissions, purpose, fixturesSkipped, recorder, digTool, null);
    }

    public ConstructionInput {
        Objects.requireNonNull(blueprint, "blueprint");
        Objects.requireNonNull(permissions, "permissions");
        if (purpose == null || purpose.isBlank()) throw new IllegalArgumentException("施工要写用途");
        recorder = recorder == null ? RecordsConstruction.NONE : recorder;
    }

    /** 没有点名挖方块工具的施工。 */
    public ConstructionInput(Blueprint blueprint, Permissions permissions, String purpose, Integer fixturesSkipped,
            RecordsConstruction recorder) {
        this(blueprint, permissions, purpose, fixturesSkipped, recorder, null);
    }

    /** 收场不记账的施工：照明、机器的普通格这些。 */
    public ConstructionInput(Blueprint blueprint, Permissions permissions, String purpose, Integer fixturesSkipped) {
        this(blueprint, permissions, purpose, fixturesSkipped, RecordsConstruction.NONE);
    }

    /** 不是从结构文件来的施工：没有摆设实体这回事。 */
    public ConstructionInput(Blueprint blueprint, Permissions permissions, String purpose) {
        this(blueprint, permissions, purpose, null, RecordsConstruction.NONE);
    }
}
