package com.shafting.weighing.control.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 工作页控制面板请求、响应和状态枚举。 */
public final class ControlDto {

    private ControlDto() {
    }

    /** 工作页提交的统一控制命令。 */
    public record CommandRequest(
            /** 客户端生成的唯一命令号，用于审计定位；不允许为空。 */
            @NotBlank String commandNo,
            /** 控制命令类型。 */
            @NotNull CommandType commandType,
            /** 测量点编码；除纯全局停止命令外不允许为空。 */
            String pointCode,
            /** 兼容旧客户端的目标位移；手动上升以数据库已保存值为准，其他命令为空。 */
            BigDecimal targetDisplacementMm,
            /** 使用的参数方案主键；为空时使用默认方案 1。 */
            @Positive Long configId) {
    }

    /** 控制面板完整状态，由前端据此决定按钮颜色和可用性。 */
    public record ControlStateResponse(
            /** 是否因仍有未关闭报警而锁定。 */
            boolean alarmLocked,
            /** 全局动作；IDLE 或 AUTO_QUICK_RELEASE。 */
            GlobalAction globalAction,
            /** 全局自动快泄是否暂停；没有全局动作时固定为 false。 */
            boolean globalPaused,
            /** PLC 全局 RunState 编码 0、10、20、25、30、40、50、60、70、80、90、100；模拟器或未收到反馈时为空。 */
            Integer plcRunStateCode,
            /** 按页面顺序返回的六个通道状态。 */
            List<ChannelState> channels,
            /** 是否为真实 PLC 模式；模拟器模式使用原有页面状态规则。 */
            boolean plcMode,
            /** PLC 当前操作许可，键为 PlcPermission.key；许可缺失或过期时为空。 */
            Map<String, Boolean> operationPermission,
            /** PLC 操作许可是否已完整读取且在有效期内。 */
            boolean plcPermissionFresh) {

        /** 模拟器及既有内部调用使用的五字段状态构造。 */
        public ControlStateResponse(boolean alarmLocked, GlobalAction globalAction, boolean globalPaused,
                                    Integer plcRunStateCode, List<ChannelState> channels) {
            this(alarmLocked, globalAction, globalPaused, plcRunStateCode, channels, false, Map.of(), false);
        }
    }

    /** PLC 按钮操作许可的固定字段名；平台只读取，不计算设备互锁。 */
    public enum PlcPermission {
        /** 选择轴系。 */ SELECT_AXIS("allowSelectAxis"),
        /** 切换手动模式。 */ MANUAL_MODE("allowManualMode"),
        /** 切换自动模式。 */ AUTO_MODE("allowAutoMode"),
        /** 启动。 */ START("allowStart"),
        /** 停止。 */ STOP("allowStop"),
        /** 上升。 */ RISE("allowRise"),
        /** 下降。 */ FALL("allowFall"),
        /** 手动快泄。 */ MANUAL_RELEASE("allowManualRelease"),
        /** 自动测试。 */ AUTO_TEST("allowAutoTest"),
        /** 自动快泄。 */ AUTO_RELEASE("allowAutoRelease"),
        /** 暂停。 */ PAUSE("allowPause"),
        /** 继续。 */ RESUME("allowResume"),
        /** 故障复位。 */ RESET("allowReset"),
        /** 位移清零。 */ ZERO("allowZero");

        private final String key;
        PlcPermission(String key) { this.key = key; }
        public String key() { return key; }

    }

    /** PLC 全局状态反馈编码；当前模式与动作另由对应反馈点表示。 */
    public enum PlcRunState {
        /** 系统初始化。 */ INIT(0),
        /** 待机，尚未启动。 */ IDLE(10),
        /** 正在执行启动准备。 */ STARTING(20),
        /** 已启动，可申请业务动作。 */ READY(25),
        /** 正在执行业务任务。 */ RUNNING(30),
        /** 正在进入暂停状态。 */ PAUSING(40),
        /** 已暂停。 */ PAUSED(50),
        /** 正在停止。 */ STOPPING(60),
        /** 已停止。 */ STOPPED(70),
        /** 业务任务完成。 */ COMPLETED(80),
        /** 设备故障。 */ FAULT(90),
        /** 紧急停止。 */ EMERGENCY_STOP(100);

        private final int code;

        PlcRunState(int code) { this.code = code; }

        public int code() { return code; }

        /** 拒绝未约定的反馈码，避免页面把未知设备状态误判为可操作。 */
        public static PlcRunState fromCode(int code) {
            for (PlcRunState state : values()) {
                if (state.code == code) {
                    return state;
                }
            }
            throw new IllegalStateException("未知 PLC RunState 编码：" + code);
        }
    }

    /** 单个测量点的控制状态。 */
    public record ChannelState(
            /** 测量点稳定编码。 */
            String pointCode,
            /** 页面显示名称。 */
            String pointName,
            /** 当前模式：OFF、MANUAL 或 AUTO。 */
            ControlMode mode,
            /** 当前通道动作；IDLE 表示未执行动作。 */
            ChannelAction action,
            /** 手动模式是否已经按下“启动”；停止动作不会清除此状态。 */
            boolean manualStarted,
            /** 自动模式是否已经按下“启动”；自动测试和全通道快泄启动前必须为 true。 */
            boolean automaticStarted,
            /** 当前动作是否暂停；恢复时继续暂停前的 action。 */
            boolean paused,
            /** 位移是否已清零且尚未被上升或自动测试消费。 */
            boolean zeroed,
            /** 手动上升目标位移取轴系设置中的自动目标，单位 mm、精度 0.01；无目标时为空。 */
            BigDecimal targetDisplacementMm,
            /** 当前关联的运行主键；没有已创建运行时为空。 */
            Long runId) {
    }

    /** 通道模式。 */
    public enum ControlMode {
        /** 手动和自动模式均断开。 */
        OFF,
        /** 手动模式接通。 */
        MANUAL,
        /** 自动模式接通。 */
        AUTO
    }

    /** 通道动作。 */
    public enum ChannelAction {
        /** 未执行动作。 */
        IDLE,
        /** 手动上升。 */
        ASCENDING,
        /** 手动下降。 */
        DESCENDING,
        /** 当前通道手动快泄。 */
        MANUAL_QUICK_RELEASE,
        /** 自动测试；是否暂停由 paused 字段表示。 */
        AUTO_TEST
    }

    /** 影响多个通道的动作。 */
    public enum GlobalAction {
        /** 没有全局动作。 */
        IDLE,
        /** 六个通道正在自动快泄。 */
        AUTO_QUICK_RELEASE
    }

    /** PLC 全局 CurrentAction 点改为任务类型反馈；0 表示已启动但尚无业务任务。 */
    public enum PlcTaskType {
        /** 无任务。 */ NONE(0),
        /** 手动上升。 */ MANUAL_RISE(10),
        /** 手动下降。 */ MANUAL_FALL(20),
        /** 手动快泄。 */ MANUAL_RELEASE(30),
        /** 自动测试。 */ AUTO_TEST(40),
        /** 全通道自动快泄。 */ AUTO_RELEASE(50);

        private final int code;

        PlcTaskType(int code) { this.code = code; }

        public int code() { return code; }

        /** 未知任务码不能映射为无任务，否则会误开放控制按钮。 */
        public static PlcTaskType fromCode(int code) {
            for (PlcTaskType task : values()) {
                if (task.code == code) {
                    return task;
                }
            }
            throw new IllegalStateException("未知 PLC CurrentAction 任务编码：" + code);
        }
    }

    /** 控制面板支持的全部命令类型。 */
    public enum CommandType {
        /** 选择 PLC 当前轴系，等待读回目标通道，不改变模式。 */
        SELECT_AXIS,
        /** 接通指定通道手动模式。 */
        MANUAL_CONNECT,
        /** 断开指定通道手动模式。 */
        MANUAL_DISCONNECT,
        /** 接通指定通道自动模式。 */
        AUTO_CONNECT,
        /** 断开指定通道自动模式。 */
        AUTO_DISCONNECT,
        /** 将指定通道位移显示清零。 */
        ZERO_DISPLACEMENT,
        /** 在手动模式下启动动作使能。 */
        MANUAL_ENABLE,
        /** 在自动模式下复用启动脉冲进入 READY，任务类型仍为 NONE。 */
        AUTO_ENABLE,
        /** 按目标位移执行手动上升。 */
        MANUAL_ASCEND,
        /** 执行当前通道手动下降。 */
        MANUAL_DESCEND,
        /** 执行当前通道手动快泄。 */
        MANUAL_QUICK_RELEASE,
        /** 暂停当前通道手动动作。 */
        MANUAL_PAUSE,
        /** 恢复当前通道暂停的手动动作。 */
        MANUAL_RESUME,
        /** 停止当前通道手动运行。 */
        MANUAL_STOP,
        /** 启动指定通道自动测试。 */
        AUTO_TEST_START,
        /** 启动六通道自动快泄。 */
        AUTO_QUICK_RELEASE,
        /** 暂停当前自动动作。 */
        AUTO_PAUSE,
        /** 恢复当前暂停的自动动作。 */
        AUTO_RESUME,
        /** 停止当前自动动作。 */
        AUTO_STOP
    }
}
