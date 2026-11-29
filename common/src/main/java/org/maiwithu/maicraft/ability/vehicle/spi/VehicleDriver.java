// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.ability.vehicle.spi;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import org.maiwithu.maicraft.kernel.goal.Permissions;
import org.maiwithu.maicraft.kernel.goal.WorldPosition;
import org.maiwithu.maicraft.kernel.task.Action;

/**
 * 坐上载具开的一种办法：无线红石打字机、遥控器这类控制件怎么接管、怎么按、怎么松开。
 * 联动模组实现它；驾驶能力只认这个接口，不认具体是哪个模组。
 */
public interface VehicleDriver {

    /**
     * 按住一个输入几刻。
     *
     * @param control 哪个输入，联动自己认的名字：{@code 打字机:W}、{@code 遥控器:上}……
     * @param ticks   按住几刻
     */
    record Press(String control, int ticks) {
        public Press {
            Objects.requireNonNull(control, "control");
        }
    }

    /**
     * 一次试按的请求：逐条按住给定刻数，看载具怎么动，再松开。
     *
     * @param structureId      哪辆（结构身份）；只按遥控器、不指哪辆时为空串
     * @param near             它大概在哪（世界坐标）；不指哪辆时是角色脚下
     * @param inputs           逐条按的输入
     * @param permissions      这次的许可：载具不看是谁的，圈起来的区域与额外保护的地标照旧拦
     * @param extraFrequencies 结构上除无线红石收端外的合法频道频率（如飞控红石代理内置无线频道）
     */
    record TestRequest(String structureId, BlockPos near, List<Press> inputs, Permissions permissions,
                       Set<String> extraFrequencies) {
        public TestRequest {
            Objects.requireNonNull(structureId, "structureId");
            Objects.requireNonNull(near, "near");
            inputs = List.copyOf(inputs);
            Objects.requireNonNull(permissions, "permissions");
            extraFrequencies = extraFrequencies == null ? Set.of() : Set.copyOf(extraFrequencies);
        }

        /** 兼容不带额外代理频道频率的构造器。 */
        public TestRequest(String structureId, BlockPos near, List<Press> inputs, Permissions permissions) {
            this(structureId, near, inputs, permissions, Set.of());
        }
    }

    /**
     * 角色不在这辆载具上时先要走到哪（驾驶座旁、船上能站的一格，世界坐标）；
     * 已经在上面、或者不是这种办法开的载具为空。
     */
    Optional<WorldPosition> boardAt(String structureId);

    /**
     * 带本次目标控制件与飞控代理频道频率的上船选位查询：
     * 混装无线红石打字机与讲台遥控器时按本次实际控制件选位，纯手持遥控器绑定飞控代理频道时也可识别上船。
     */
    default Optional<WorldPosition> boardAt(String structureId, Collection<String> controls,
            Set<String> extraFrequencies) {
        return boardAt(structureId);
    }

    /**
     * 把人送到驾驶位旁：上船（走到船边迈上甲板）、在船上走几步。已经够得着驾驶位、或不是这种办法开的为空；
     * 上不去（甲板离地太高、船一直在动）时给的动作会以问题失败，写明原因。
     */
    default Optional<Action> board(String structureId, Permissions permissions) {
        return Optional.empty();
    }

    /** 带本次目标控制件与飞控代理频道频率的上船动作。 */
    default Optional<Action> board(String structureId, Permissions permissions, Collection<String> controls,
            Set<String> extraFrequencies) {
        return board(structureId, permissions);
    }

    /** 这辆载具能不能用这种办法试按：能就给一次运行（坐下、接管、逐条按、松开），不是这种办法开的为空。 */
    Optional<Run> test(TestRequest request);

    /**
     * 一次开到某处的请求。
     *
     * @param structureId      哪辆（结构身份）
     * @param destination      开到哪（世界坐标；高度不知道时按那一柱的地面）
     * @param heightKnown      目的地的高度核实过
     * @param cruiseAltitude   飞艇巡航高度（船底的世界 y）；不给为 null，按"当前与目的地高的那个 + 32"
     * @param kind             载具种类：airship / plane / car / boat
     * @param forward          车头朝结构自己的哪根水平轴（+x / -x / +z / -z）
     * @param roles            操纵表：角色 → 输入（power → 打字机:W）
     * @param permissions      这次的许可
     * @param stabilized       装了能用的飞行稳定器时怎么用它开（设目标高度 + 给方向）；照旧按键开为 null
     * @param extraFrequencies 结构上除无线红石收端外的合法频道频率（如飞控红石代理内置无线频道）
     */
    record DriveRequest(String structureId, Vec3 destination, boolean heightKnown, Integer cruiseAltitude, String kind,
                        String forward, Map<String, String> roles, Permissions permissions, Stabilized stabilized,
                        Set<String> extraFrequencies) {
        public DriveRequest {
            Objects.requireNonNull(structureId, "structureId");
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(forward, "forward");
            roles = Map.copyOf(roles);
            Objects.requireNonNull(permissions, "permissions");
            extraFrequencies = extraFrequencies == null ? Set.of() : Set.copyOf(extraFrequencies);
        }

        /** 照旧按键开的请求。 */
        public DriveRequest(String structureId, Vec3 destination, boolean heightKnown, Integer cruiseAltitude, String kind,
                String forward, Map<String, String> roles, Permissions permissions) {
            this(structureId, destination, heightKnown, cruiseAltitude, kind, forward, roles, permissions, null, Set.of());
        }

        /** 兼容不带额外代理频道频率的稳定器请求。 */
        public DriveRequest(String structureId, Vec3 destination, boolean heightKnown, Integer cruiseAltitude, String kind,
                String forward, Map<String, String> roles, Permissions permissions, Stabilized stabilized) {
            this(structureId, destination, heightKnown, cruiseAltitude, kind, forward, roles, permissions, stabilized,
                    Set.of());
        }
    }

    /**
     * 用飞行稳定器开：高度交给高度稳定器（设它的目标高度），水平往哪走按键经飞控红石代理告诉线速度耦合器。
     *
     * @param stabilizers   读写这些稳定器的办法（设目标高度、打开、设速度、读回核对）
     * @param directions    沿机体的方向（+x / -x / +z / -z）→ 按哪个键（打字机:D）
     * @param altitudeHolds 要设目标高度的高度稳定器（地块格）
     * @param switchOn      开之前要打开的智能姿态稳定器、线速度耦合器
     * @param slowCouplers  最大水平目标速度还是 0、开之前要设速度的线速度耦合器
     */
    record Stabilized(FlightStabilizers stabilizers, Map<String, String> directions, List<BlockPos> altitudeHolds,
                      List<BlockPos> switchOn, List<BlockPos> slowCouplers) {
        public Stabilized {
            Objects.requireNonNull(stabilizers, "stabilizers");
            directions = Map.copyOf(directions);
            altitudeHolds = List.copyOf(altitudeHolds);
            switchOn = List.copyOf(switchOn);
            slowCouplers = List.copyOf(slowCouplers);
        }
    }

    /** 这辆能不能用这种办法开到某处：能就给一次运行（坐下、接管、开过去、停稳、交还），不是这种办法开的为空。 */
    default Optional<Run> drive(DriveRequest request) {
        return Optional.empty();
    }

    /** 一次驾驶运行：做完后读经过。 */
    interface Run extends Action {

        /** 到此为止的经过；没开始时为 null。 */
        Report report();
    }

    /**
     * 按住期间每 5 刻看一次载具：相对按下那一刻挪了多少（世界坐标）、绕结构自己的三根轴各转了多少度。
     *
     * @param tick  从按下起第几刻
     * @param held  这一刻还按着
     * @param dx    向东挪了多少格
     * @param dy    升了多少格
     * @param dz    向南挪了多少格
     * @param turnX 绕结构自己的 x 轴转了多少度
     * @param turnY 绕结构自己的 y 轴（立着时就是偏航）转了多少度
     * @param turnZ 绕结构自己的 z 轴转了多少度
     */
    record Sample(int tick, boolean held, double dx, double dy, double dz, double turnX, double turnY, double turnZ) {}

    /**
     * 一条输入的经过。
     *
     * @param control  按的是哪个输入（原样）
     * @param ticks    按住了几刻
     * @param pressed  按下去了（输入发出去了）
     * @param released 松开了
     * @param response 一句话的反应：扣掉按之前的漂移，沿结构自己的轴挪了多少、转了多少；没按为空串
     * @param effect   同一件事的数：沿结构自己的轴挪了多少、绕它们转了多少度；没按为 null
     * @param note     没按或中途停的原因；照常为空串
     * @param samples  每 5 刻的样本
     */
    record Tried(String control, int ticks, boolean pressed, boolean released, String response, Effect effect,
                 String note, List<Sample> samples) {
        public Tried {
            samples = List.copyOf(samples);
        }
    }

    /**
     * 按一个输入的效果，已经扣掉按之前的漂移：沿结构自己的 x、y、z 轴挪了多少格，绕它们各转了多少度。
     * 结构自己的轴就是组装那一刻的世界轴。
     */
    record Effect(double x, double y, double z, double turnX, double turnY, double turnZ) {}

    /**
     * 开到某处的经过：开到没有、停稳没有分开写。
     *
     * @param phases        阶段怎么变的，一条一句
     * @param landing       落点（或目标）在哪、怎么选的
     * @param traveled      实际挪了多远（水平，格）
     * @param maxTilt       一路上最大倾斜（度）
     * @param arrived       停在目的地附近
     * @param distanceLeft  停下时离目的地还差多远（水平，格）
     * @param parked        停稳了：松开所有键后接地（船是浮着）、每秒挪不到 0.35 格、倾斜 &lt; 8°，连着 20 个样本
     * @param parkedSamples 停稳确认连着满足了几个样本
     * @param drivenBy      怎么开的：stabilizers 设目标高度 + 给方向 / keys 按键
     * @param takeoff       固定翼的起飞：滑了几格、离地速度、离没离地；别的载具为 null
     * @param goArounds     固定翼复飞了几次；别的载具为 null
     */
    record Drove(List<String> phases, String landing, double traveled, double maxTilt, boolean arrived,
                 double distanceLeft, boolean parked, int parkedSamples, String drivenBy, Takeoff takeoff,
                 Integer goArounds) {
        public Drove {
            phases = List.copyOf(phases);
        }

        /** 飞艇、车、船的经过：没有起飞滑跑与复飞。 */
        public Drove(List<String> phases, String landing, double traveled, double maxTilt, boolean arrived,
                double distanceLeft, boolean parked, int parkedSamples, String drivenBy) {
            this(phases, landing, traveled, maxTilt, arrived, distanceLeft, parked, parkedSamples, drivenBy, null, null);
        }

        /** 按键开的经过。 */
        public Drove(List<String> phases, String landing, double traveled, double maxTilt, boolean arrived,
                double distanceLeft, boolean parked, int parkedSamples) {
            this(phases, landing, traveled, maxTilt, arrived, distanceLeft, parked, parkedSamples, "keys");
        }
    }

    /**
     * 固定翼的起飞：从机头前方的地面滑跑，离地那一刻的速度就是这架的离地速度（量出来的，不是声明的）。
     *
     * @param distance     滑了几格
     * @param liftoffSpeed 离地那一刻每秒几格；没离地、空中接手为 null
     * @param leftGround   离地了
     */
    record Takeoff(double distance, Double liftoffSpeed, boolean leftGround) {}

    /**
     * 一次驾驶的经过：动作成没成（按了没有、松开没有）和载具怎么动分开写。
     *
     * @param structureId  开的是哪辆
     * @param seat         怎么坐的：坐在哪个座位上，或没有够得着的座位站着
     * @param tried        试按时每条输入的经过；开到某处时为空
     * @param released     本次按下的键都松开了
     * @param disconnected 控制件交还了（无线红石打字机断开连接）
     * @param note         经过一句话
     * @param drove        开到某处的经过；试按时为 null
     * @param flown        飞着看出来的：输入 → 实际的角色（固定翼的舵接反了的那几个）；没有为空表
     */
    record Report(String structureId, String seat, List<Tried> tried, boolean released, boolean disconnected,
                  String note, Drove drove, Map<String, String> flown) {
        public Report {
            tried = List.copyOf(tried);
            flown = Map.copyOf(flown);
        }

        /** 没有飞着看出来的角色。 */
        public Report(String structureId, String seat, List<Tried> tried, boolean released, boolean disconnected,
                String note, Drove drove) {
            this(structureId, seat, tried, released, disconnected, note, drove, Map.of());
        }
    }
}
