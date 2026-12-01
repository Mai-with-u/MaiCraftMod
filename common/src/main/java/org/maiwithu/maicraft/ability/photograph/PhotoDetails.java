// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.photograph;

import org.maiwithu.maicraft.kernel.result.ResultDetails;

/**
 * 拍照能力的结果细节：本地保存的干净 JPEG 绝对路径、画面尺寸、实际使用的镜头视角、是否发生降级、入画情况与是否含界面。
 *
 * @param savedPath      落盘后的本地 JPEG 文件绝对路径
 * @param width          图片宽度（像素）
 * @param height         图片高度（像素）
 * @param cameraUsed     实际拍下时使用的视角代号（first_person / third_person_back / third_person_front / vehicle）
 * @param degradedReason 请求视角因条件不满足而降级时的原因；未降级为 null
 * @param framed         指定了主体时的入画结论（whole / partly / hidden / outside）；拍当前画面时为 null
 * @param menuIncluded   这一张画面里是否连同开着的游戏界面一起拍入
 * @param targetLabel    拍摄主体的展示名；拍当前画面时为 null
 */
public record PhotoDetails(
        String savedPath,
        int width,
        int height,
        String cameraUsed,
        String degradedReason,
        String framed,
        boolean menuIncluded,
        String targetLabel) implements ResultDetails {}
