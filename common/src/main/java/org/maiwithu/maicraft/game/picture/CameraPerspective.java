// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.game.picture;

/**
 * 拍照用的镜头视角档位：第一人称、第三人称后背、第三人称正面，以及物理载具视角。
 *
 * <p>对外接口与能力规划层只认这四个语义档位，不直接暴露 Minecraft 客户端的 {@code CameraType}，
 * 让能力层保持双端解耦且离线可测。
 */
public enum CameraPerspective {
    /** 第一人称视角。 */
    FIRST_PERSON("first_person"),
    /** 第三人称后背视角（原版 F5 一次）。 */
    THIRD_PERSON_BACK("third_person_back"),
    /** 第三人称正面自拍视角（原版 F5 两次）。 */
    THIRD_PERSON_FRONT("third_person_front"),
    /** 物理载具外视角（如 Sable 航空学子世界载具镜头）。 */
    VEHICLE("vehicle");

    private final String wireName;

    CameraPerspective(String wireName) {
        this.wireName = wireName;
    }

    /** 写进结果与日志的视角代号。 */
    public String wireName() {
        return wireName;
    }
}
