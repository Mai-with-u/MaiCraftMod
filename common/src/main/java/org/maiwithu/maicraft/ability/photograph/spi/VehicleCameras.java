// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph.spi;

import org.maiwithu.maicraft.kernel.task.TickContext;

/**
 * 载具镜头扩展点：由提供专属载具外视角的联动模组（如 Sable 航空学物理子世界）实现。
 *
 * <p>拍照能力本身不依赖任何模组类；当角色坐在物理结构载具上并请求载具视角时，
 * 依次询问已登记的载具镜头，命中后由它切进模组视角，拍完由客户端拍照机位统一还原原始视角。
 */
public interface VehicleCameras {

    /** 角色此刻是否正坐在这个模组接管的载具上，适合切进它的专属载具视角。 */
    boolean available(TickContext context);

    /**
     * 切进这个模组的载具视角。
     *
     * @param unlocked 为真时切进可自由转头构图的解锁视角，为假时切进随车跟随视角
     * @return 成功切换返回真
     */
    boolean switchToVehicleCamera(boolean unlocked);
}
