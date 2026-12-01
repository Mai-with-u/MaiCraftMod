// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.maiwithu.maicraft.kernel.ability.AbilityDoc;
import org.maiwithu.maicraft.kernel.ability.AbilityModule;
import org.maiwithu.maicraft.kernel.ability.AbilitySpec;
import org.maiwithu.maicraft.kernel.ability.ExecutionMode;
import org.maiwithu.maicraft.kernel.ability.Listing;
import org.maiwithu.maicraft.kernel.ability.RuntimeSide;
import org.maiwithu.maicraft.kernel.goal.StepContext;
import org.maiwithu.maicraft.kernel.goal.StepDecision;
import org.maiwithu.maicraft.kernel.goal.TargetKind;
import org.maiwithu.maicraft.kernel.param.ParamSpec;
import org.maiwithu.maicraft.kernel.param.ParamSpecs;
import org.maiwithu.maicraft.kernel.param.ParamType;
import org.maiwithu.maicraft.kernel.param.ParamValues;
import org.maiwithu.maicraft.kernel.result.Problem;
import org.maiwithu.maicraft.kernel.result.TaskResult;
import org.maiwithu.maicraft.kernel.task.TaskFactories;

/**
 * 拍照能力 photograph：按语义构图参数对准目标（建筑、方块、玩家、载具或当前画面），
 * 必要时打开容器界面或走位退步，快速切换并还原第一人称 / F5 第三人称 / 载具外视角，
 * 拍摄一张干净无标注的游戏截图保存到本地截图目录。
 */
public final class PhotographModule implements AbilityModule {

    private final PhotoScene scene;

    PhotographModule(PhotoScene scene) {
        this.scene = Objects.requireNonNull(scene, "scene");
    }

    /** 生产入口：接在真实客户端现场与本地截图目录上。 */
    public static PhotographModule live(LivePhotoScene scene) {
        return new PhotographModule(scene);
    }

    @Override public AbilitySpec spec() {
        return new AbilitySpec(
                "maicraft:photograph",
                "构图、切视角并拍摄一张干净无标注的游戏截图保存到本地",
                AbilityDoc.forAbility("photograph"),
                ParamSpecs.of(
                        ParamSpec.of("with_menu", ParamType.BOOLEAN)
                                .doc("是否连同界面一起拍（默认 false）：指向箱子、机器或储物生物且为 true 时会先走近打开其界面，拍完后关闭").build(),
                        ParamSpec.of("camera", ParamType.CHOICE).choices(PhotoPlan.CameraChoice.wireNames())
                                .doc("镜头视角：auto（默认，坐物理载具时不拍界面优先载具视角，其余第一人称）/ first_person / third_person_back / third_person_front / vehicle（未坐物理载具时自动退回 third_person_back）").build(),
                        ParamSpec.of("framing", ParamType.CHOICE).choices(PhotoPlan.Framing.wireNames())
                                .doc("构图走位：auto（默认，大型建筑或物理结构自动退步拍全，其余原地）/ stay 原地不动 / whole 退步尽量拍全（最多退 12 格）/ close 走近特写").build(),
                        ParamSpec.of("elevation", ParamType.CHOICE).choices(PhotoPlan.Elevation.wireNames())
                                .doc("语义俯仰角：level 平视 / slightly_down 略俯拍 / high_angle 高角俯拍 / slightly_up 略仰拍 / low_angle 低角仰拍").build(),
                        ParamSpec.of("side", ParamType.CHOICE).choices(PhotoPlan.Side.wireNames())
                                .doc("语义机位方位：front / back / left / right / front_left / front_right / back_left / back_right").build()),
                Set.of(TargetKind.HERE, TargetKind.SEEN, TargetKind.LANDMARK, TargetKind.POSITION, TargetKind.PLAYER),
                ExecutionMode.CONTROLS_PLAYER,
                Set.of(),
                List.of(),
                Listing.LISTED,
                RuntimeSide.CLIENT_ONLY);
    }

    @Override public StepDecision decide(StepContext step) {
        ParamValues params = step.goal().params();
        boolean withMenu = params.has("with_menu") && params.bool("with_menu");
        PhotoPlan.CameraChoice camera = PhotoPlan.CameraChoice.AUTO;
        if (params.has("camera")) {
            Optional<PhotoPlan.CameraChoice> parsed = PhotoPlan.CameraChoice.of(params.text("camera"));
            if (parsed.isEmpty()) return refuse("不支持的视角档位：" + params.text("camera"));
            camera = parsed.get();
        }
        PhotoPlan.Framing framing = PhotoPlan.Framing.AUTO;
        if (params.has("framing")) {
            Optional<PhotoPlan.Framing> parsed = PhotoPlan.Framing.of(params.text("framing"));
            if (parsed.isEmpty()) return refuse("不支持的构图档位：" + params.text("framing"));
            framing = parsed.get();
        }
        PhotoPlan.Elevation elevation = null;
        if (params.has("elevation")) {
            Optional<PhotoPlan.Elevation> parsed = PhotoPlan.Elevation.of(params.text("elevation"));
            if (parsed.isEmpty()) return refuse("不支持的俯仰档位：" + params.text("elevation"));
            elevation = parsed.get();
        }
        PhotoPlan.Side side = null;
        if (params.has("side")) {
            Optional<PhotoPlan.Side> parsed = PhotoPlan.Side.of(params.text("side"));
            if (parsed.isEmpty()) return refuse("不支持的方位档位：" + params.text("side"));
            side = parsed.get();
        }
        PhotoInput input = new PhotoInput(
                step.goal().target(), withMenu, camera, framing, elevation, side, step.goal().permissions());
        return new StepDecision.Run(input);
    }

    private static StepDecision refuse(String why) {
        return new StepDecision.Finish(TaskResult.failed(why, Problem.of(Problem.Kind.INVALID_PARAMETER, why, null)));
    }

    @Override public void registerTasks(TaskFactories factories) {
        factories.register(PhotoInput.class, input -> new PhotographTask(input, scene));
    }
}
