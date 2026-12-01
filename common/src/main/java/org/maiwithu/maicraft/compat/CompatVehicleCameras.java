// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.Objects;

import org.maiwithu.maicraft.ability.photograph.spi.VehicleCameras;
import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 联动模组交来的载具镜头，登记表给它包的一层：模组停用或接口对不上时回答不可用，
 * 拍照能力自动降级为原版第三人称后背视角，不变成内部错误。
 */
final class CompatVehicleCameras implements VehicleCameras {

    private final CompatModule module;
    private final VehicleCameras cameras;

    CompatVehicleCameras(CompatModule module, VehicleCameras cameras) {
        this.module = Objects.requireNonNull(module, "module");
        this.cameras = Objects.requireNonNull(cameras, "cameras");
    }

    @Override public boolean available(TickContext context) {
        return DegradedAnswer.ask(module, () -> cameras.available(context), false);
    }

    @Override public boolean switchToVehicleCamera(boolean unlocked) {
        return DegradedAnswer.ask(module, () -> cameras.switchToVehicleCamera(unlocked), false);
    }
}
