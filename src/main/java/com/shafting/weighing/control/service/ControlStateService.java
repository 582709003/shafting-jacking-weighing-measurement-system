package com.shafting.weighing.control.service;

import com.shafting.weighing.control.dto.ControlDto;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 保存工作页控制状态并执行不涉及数据库和设备的状态流转校验。
 *
 * <p>状态仅保存在单机内存中，应用启动时模式和动作均为断开状态。
 * 所有修改方法同步执行，保证同一进程内全局动作互斥。</p>
 */
@Service
public class ControlStateService {

    private static final Duration PERMISSION_MAX_AGE = Duration.ofSeconds(3);

    private final Map<String, MutableChannelState> channels = new LinkedHashMap<>();
    private boolean alarmLocked;
    private ControlDto.GlobalAction globalAction = ControlDto.GlobalAction.IDLE;
    private boolean globalPaused;
    private ControlDto.PlcRunState plcRunState;
    private Map<String, Boolean> plcPermissions = Map.of();
    private Instant plcPermissionAt;

    public ControlStateService() {
        addChannel("TAIL_SHAFT", "尾轴");
        addChannel("INTERMEDIATE_1", "中轴1");
        addChannel("INTERMEDIATE_2", "中轴2");
        addChannel("FLYWHEEL", "飞轮");
        addChannel("MAIN_ENGINE_1", "1#");
        addChannel("MAIN_ENGINE_2", "2#");
    }

    /** 返回前端渲染所需的不可变状态快照。 */
    public synchronized ControlDto.ControlStateResponse snapshot() {
        boolean fresh = plcPermissionAt != null && !Instant.now().isAfter(plcPermissionAt.plus(PERMISSION_MAX_AGE))
                && plcPermissions.size() == ControlDto.PlcPermission.values().length;
        return new ControlDto.ControlStateResponse(alarmLocked, globalAction, globalPaused,
                plcRunState == null ? null : plcRunState.code(),
                channels.values().stream().map(MutableChannelState::snapshot).toList(),
                false, fresh ? plcPermissions : Map.of(), fresh);
    }

    /** 保存一次完整 PLC 许可快照；缺字段或异常值时丢弃整批，避免部分许可被误用。 */
    public synchronized void updatePlcPermissions(Map<String, Boolean> permissions, Instant capturedAt) {
        if (permissions == null || permissions.size() != ControlDto.PlcPermission.values().length
                || java.util.Arrays.stream(ControlDto.PlcPermission.values())
                .anyMatch(permission -> permissions.get(permission.key()) == null)) {
            invalidatePlcPermissions();
            return;
        }
        plcPermissions = Map.copyOf(permissions);
        plcPermissionAt = capturedAt;
    }

    /** PLC 通讯或许可读数失效时立即清空许可。 */
    public synchronized void invalidatePlcPermissions() {
        plcPermissions = Map.of();
        plcPermissionAt = null;
    }

    /** 真实 PLC 模式下按现场许可拦截普通控制命令。 */
    public synchronized void requirePlcPermission(ControlDto.PlcPermission permission) {
        ControlDto.ControlStateResponse state = snapshot();
        if (!state.plcPermissionFresh()) {
            throw conflict("PLC 操作许可缺失或过期，不能执行控制命令");
        }
        if (!Boolean.TRUE.equals(state.operationPermission().get(permission.key()))) {
            throw conflict("PLC 操作许可禁止当前命令：" + permission.key());
        }
    }

    /** 返回指定通道的不可变状态，主要供业务编排和测试使用。 */
    public synchronized ControlDto.ChannelState channel(String pointCode) {
        return requireChannel(pointCode).snapshot();
    }

    /**
     * 安全复位全部模式、动作、清零标记和运行关联。
     * 仅供服务启动、测试清理或调用方已经停止设备会话后使用。
     */
    public synchronized void resetControls() {
        resetChannels();
    }

    /** 报警触发后的强制复位；锁定会一直保持到全部报警关闭。 */
    public synchronized void alarmStop() {
        alarmLocked = true;
        resetChannels();
    }

    /** 全部报警关闭后只解除锁定，不自动恢复任何模式或动作。 */
    public synchronized void clearAlarmLock() {
        alarmLocked = false;
    }

    /** 接通指定通道的手动或自动模式，同一通道两种模式互斥。 */
    public synchronized void connectMode(String pointCode, ControlDto.ControlMode mode) {
        assertConnectModeAllowed(pointCode, mode);
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.mode != mode) {
            // 切换同一通道的手动/自动模式时，清除上一模式的使能和清零状态。
            channel.reset();
            channel.mode = mode;
        }
    }

    /** 在向 PLC 选择通道、同步参数和发送模式脉冲前执行同样的状态校验。 */
    public synchronized void assertConnectModeAllowed(String pointCode, ControlDto.ControlMode mode) {
        requireUnlocked();
        if (mode == ControlDto.ControlMode.OFF) {
            throw new IllegalArgumentException("接通模式不能为 OFF");
        }
        requireChannel(pointCode);
        if (activeChannel() != null || globalAction != ControlDto.GlobalAction.IDLE) {
            throw conflict("动作执行期间不能切换模式");
        }
        for (MutableChannelState channel : channels.values()) {
            if ((channel.manualStarted || channel.automaticStarted)
                    && (!channel.pointCode.equals(pointCode) || channel.mode != mode)) {
                throw conflict("控制已启动，请先断开当前模式再切换通道");
            }
        }
    }

    /** 用户切换工作页通道前校验报警、动作及启动锁；PLC 许可由命令入口另行校验。 */
    public synchronized void assertSelectAxisAllowed(String pointCode) {
        requireUnlocked();
        requireChannel(pointCode);
        if (activeChannel() != null || globalAction != ControlDto.GlobalAction.IDLE
                || channels.values().stream().anyMatch(channel -> channel.manualStarted || channel.automaticStarted)) {
            throw conflict("控制已启动或动作执行中，不能切换通道");
        }
    }

    /** 断开指定模式；动作仍在执行时由业务层先停止运行。 */
    public synchronized void disconnectMode(String pointCode, ControlDto.ControlMode expectedMode) {
        assertDisconnectModeAllowed(pointCode, expectedMode);
        requireChannel(pointCode).reset();
    }

    /** 在向 PLC 发送模式断开脉冲前校验当前模式和全局动作。 */
    public synchronized void assertDisconnectModeAllowed(String pointCode, ControlDto.ControlMode expectedMode) {
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.mode != expectedMode) {
            throw conflict("当前通道未接通该模式");
        }
        if (globalAction != ControlDto.GlobalAction.IDLE) {
            throw conflict("请先停止自动快泄");
        }
    }

    /** 记录当前通道位移已清零；下一次手动上升或自动测试启动时消费。 */
    public synchronized void markZeroed(String pointCode) {
        assertZeroAllowed(pointCode);
        requireChannel(pointCode).zeroed = true;
    }

    /**
     * 在向 PLC 下发写零指令前校验当前状态，防止动作中误改位移传感器零点。
     *
     * @param pointCode 测量点稳定编码
     */
    public synchronized void assertZeroAllowed(String pointCode) {
        requireUnlocked();
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.mode == ControlDto.ControlMode.OFF) {
            throw conflict("请先选择手动或自动模式");
        }
        if (channel.action != ControlDto.ChannelAction.IDLE) {
            throw conflict("动作执行期间不能清零");
        }
    }

    /** 按下手动模式的启动按钮；之后可重复执行动作，直至模式断开或切换。 */
    public synchronized void startManual(String pointCode) {
        assertManualStartAllowed(pointCode);
        requireChannel(pointCode).manualStarted = true;
    }

    /** 在发送 PLC 手动启动脉冲前校验模式和动作状态。 */
    public synchronized void assertManualStartAllowed(String pointCode) {
        requireUnlocked();
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.mode != ControlDto.ControlMode.MANUAL) {
            throw conflict("请先接通手动模式");
        }
        if (channel.action != ControlDto.ChannelAction.IDLE) {
            throw conflict("当前通道动作尚未停止");
        }
    }

    /** 自动模式启动后获得执行自动测试或全通道快泄的许可。 */
    public synchronized void startAutomatic(String pointCode) {
        assertAutomaticStartAllowed(pointCode);
        requireChannel(pointCode).automaticStarted = true;
    }

    /** 在复用 PLC 启动脉冲前确认当前通道已接通自动模式且没有动作。 */
    public synchronized void assertAutomaticStartAllowed(String pointCode) {
        requireUnlocked();
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.mode != ControlDto.ControlMode.AUTO) {
            throw conflict("请先接通自动模式");
        }
        if (channel.action != ControlDto.ChannelAction.IDLE || channel.automaticStarted
                || globalAction != ControlDto.GlobalAction.IDLE) {
            throw conflict("自动控制已启动或正在执行动作");
        }
    }

    /**
     * 开始单通道动作，并执行报警锁定、模式、全局互斥和清零校验。
     *
     * @param consumesZero 是否要求并消费一次新鲜的位移清零标记
     */
    public synchronized void beginAction(String pointCode, ControlDto.ChannelAction action,
                                         BigDecimal targetDisplacementMm, boolean consumesZero) {
        assertActionAllowed(pointCode, action, consumesZero);
        MutableChannelState channel = requireChannel(pointCode);
        if (consumesZero) {
            // 清零只对一次上升或自动测试有效，设备确认启动成功后立即消费。
            channel.zeroed = false;
        }
        channel.action = action;
        channel.paused = false;
        channel.targetDisplacementMm = targetDisplacementMm;
    }

    /** 在向 PLC 发送动作脉冲前执行报警、模式、互斥和清零校验。 */
    public synchronized void assertActionAllowed(String pointCode, ControlDto.ChannelAction action,
                                                  boolean consumesZero) {
        requireUnlocked();
        if (globalAction != ControlDto.GlobalAction.IDLE || activeChannel() != null) {
            throw conflict("已有通道正在执行动作");
        }
        MutableChannelState channel = requireChannel(pointCode);
        requireMode(channel, action);
        if (channel.mode == ControlDto.ControlMode.MANUAL && !channel.manualStarted) {
            throw conflict("请先按下手动启动按钮");
        }
        if (channel.mode == ControlDto.ControlMode.AUTO && !channel.automaticStarted) {
            throw conflict("请先启动自动控制");
        }
        if (consumesZero && !channel.zeroed) {
            throw conflict("请先执行本通道位移清零");
        }
    }

    /** 关联动作创建的数据库运行。 */
    public synchronized void attachRun(String pointCode, Long runId) {
        requireChannel(pointCode).runId = runId;
    }

    /** 暂停当前单通道动作，保留原动作类型和运行关联供恢复使用。 */
    public synchronized void pauseChannelAction(String pointCode) {
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.action == ControlDto.ChannelAction.IDLE || channel.paused) {
            throw conflict("当前通道没有可暂停的动作");
        }
        channel.paused = true;
    }

    /** 恢复当前通道暂停的动作。 */
    public synchronized void resumeChannelAction(String pointCode) {
        requireUnlocked();
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.action == ControlDto.ChannelAction.IDLE || !channel.paused) {
            throw conflict("当前通道没有暂停的动作");
        }
        channel.paused = false;
    }

    /** 动作完成后恢复为空闲；runId 为空表示保留当前运行关联。 */
    public synchronized void finishAction(String pointCode, Long runId) {
        MutableChannelState channel = requireChannel(pointCode);
        channel.action = ControlDto.ChannelAction.IDLE;
        channel.paused = false;
        channel.targetDisplacementMm = null;
        if (runId != null && runId.equals(channel.runId)) {
            channel.runId = null;
        }
    }

    /** 启动六通道自动快泄；其他动作未停止时禁止启动。 */
    public synchronized void connectAutoQuickRelease(String pointCode) {
        requireUnlocked();
        MutableChannelState channel = requireChannel(pointCode);
        if (channel.mode != ControlDto.ControlMode.AUTO) {
            throw conflict("请先接通当前通道自动模式");
        }
        if (!channel.automaticStarted) {
            throw conflict("请先启动自动控制");
        }
        if (activeChannel() != null) {
            throw conflict("仍有通道动作未停止");
        }
        if (globalAction != ControlDto.GlobalAction.IDLE) {
            throw conflict("自动快泄已经启动");
        }
        globalAction = ControlDto.GlobalAction.AUTO_QUICK_RELEASE;
        globalPaused = false;
    }

    /** 暂停六通道自动快泄。 */
    public synchronized void pauseAutoQuickRelease() {
        if (globalAction != ControlDto.GlobalAction.AUTO_QUICK_RELEASE || globalPaused) {
            throw conflict("没有可暂停的自动快泄");
        }
        globalPaused = true;
    }

    /** 恢复六通道自动快泄。 */
    public synchronized void resumeAutoQuickRelease() {
        requireUnlocked();
        if (globalAction != ControlDto.GlobalAction.AUTO_QUICK_RELEASE || !globalPaused) {
            throw conflict("没有已暂停的自动快泄");
        }
        globalPaused = false;
    }

    /** 断开六通道自动快泄。 */
    public synchronized void disconnectAutoQuickRelease() {
        if (globalAction != ControlDto.GlobalAction.AUTO_QUICK_RELEASE) {
            throw conflict("自动快泄未接通");
        }
        globalAction = ControlDto.GlobalAction.IDLE;
        globalPaused = false;
    }

    /** 返回当前动作关联的运行主键，没有活动运行时为空。 */
    public synchronized Long activeRunId() {
        MutableChannelState active = activeChannel();
        return active == null ? null : active.runId;
    }

    /** 返回当前执行动作的通道编码，没有活动动作时为空。 */
    public synchronized String activePointCode() {
        MutableChannelState active = activeChannel();
        return active == null ? null : active.pointCode;
    }

    /**
     * 用 PLC 轮询反馈修正页面按钮状态。
     *
     * <p>清零标记和数据库运行关联由 Java 业务维护，反馈同步不会覆盖这两项；模式、动作和暂停状态
     * 始终以 PLC 为准。</p>
     *
     * @param pointCode PLC 当前选择通道；反馈无有效通道时为空
     * @param modeCode 0断开、1手动、2自动
     * @param actionCode 当前任务编码：0无任务、10手动上升、20手动下降、30手动快泄、40自动测试、50自动快泄
     * @param runStateCode 0初始化、10待机、20启动中、25就绪、30运行、40暂停中、50暂停、60停止中、70停止、80完成、90故障、100急停
     */
    public synchronized void synchronizePlcFeedback(String pointCode, int modeCode,
                                                     int actionCode, int runStateCode) {
        plcRunState = ControlDto.PlcRunState.fromCode(runStateCode);
        ControlDto.PlcTaskType taskType = ControlDto.PlcTaskType.fromCode(actionCode);
        if (alarmLocked) {
            // 报警后的安全复位优先级高于普通轮询反馈；必须由报警关闭流程显式解除锁定。
            return;
        }
        if (modeCode == 0) {
            channels.values().forEach(MutableChannelState::clearControlPreservingRun);
            globalAction = ControlDto.GlobalAction.IDLE;
            globalPaused = false;
            return;
        }
        MutableChannelState channel = requireChannel(pointCode);
        // PLC 只反馈一个当前通道；外部切换时不能保留旧通道的启动许可。
        channels.values().stream().filter(item -> item != channel)
                .forEach(MutableChannelState::clearControlPreservingRun);
        ControlDto.ControlMode mode = modeCode == 1
                ? ControlDto.ControlMode.MANUAL : ControlDto.ControlMode.AUTO;
        if (channel.mode != mode) {
            Long runId = channel.runId;
            boolean zeroed = channel.zeroed;
            channel.reset();
            channel.mode = mode;
            channel.runId = runId;
            channel.zeroed = zeroed;
        }
        boolean terminal = plcRunState == ControlDto.PlcRunState.INIT
                || plcRunState == ControlDto.PlcRunState.IDLE
                || plcRunState == ControlDto.PlcRunState.READY
                || plcRunState == ControlDto.PlcRunState.STOPPED
                || plcRunState == ControlDto.PlcRunState.COMPLETED
                || plcRunState == ControlDto.PlcRunState.FAULT
                || plcRunState == ControlDto.PlcRunState.EMERGENCY_STOP;
        globalAction = taskType == ControlDto.PlcTaskType.AUTO_RELEASE && !terminal
                ? ControlDto.GlobalAction.AUTO_QUICK_RELEASE : ControlDto.GlobalAction.IDLE;
        globalPaused = taskType == ControlDto.PlcTaskType.AUTO_RELEASE
                && (plcRunState == ControlDto.PlcRunState.PAUSING
                || plcRunState == ControlDto.PlcRunState.PAUSED);
        channel.manualStarted = mode == ControlDto.ControlMode.MANUAL
                && (plcRunState == ControlDto.PlcRunState.READY
                || plcRunState == ControlDto.PlcRunState.RUNNING
                || plcRunState == ControlDto.PlcRunState.PAUSING
                || plcRunState == ControlDto.PlcRunState.PAUSED);
        channel.automaticStarted = mode == ControlDto.ControlMode.AUTO
                && (plcRunState == ControlDto.PlcRunState.READY
                || plcRunState == ControlDto.PlcRunState.RUNNING
                || plcRunState == ControlDto.PlcRunState.PAUSING
                || plcRunState == ControlDto.PlcRunState.PAUSED);
        channel.action = terminal ? ControlDto.ChannelAction.IDLE : switch (taskType) {
            case MANUAL_RISE -> ControlDto.ChannelAction.ASCENDING;
            case MANUAL_FALL -> ControlDto.ChannelAction.DESCENDING;
            case MANUAL_RELEASE -> ControlDto.ChannelAction.MANUAL_QUICK_RELEASE;
            case AUTO_TEST -> ControlDto.ChannelAction.AUTO_TEST;
            default -> ControlDto.ChannelAction.IDLE;
        };
        channel.paused = channel.action != ControlDto.ChannelAction.IDLE
                && (plcRunState == ControlDto.PlcRunState.PAUSING
                || plcRunState == ControlDto.PlcRunState.PAUSED);
    }

    private void requireMode(MutableChannelState channel, ControlDto.ChannelAction action) {
        ControlDto.ControlMode required = switch (action) {
            case AUTO_TEST -> ControlDto.ControlMode.AUTO;
            case ASCENDING, DESCENDING, MANUAL_QUICK_RELEASE -> ControlDto.ControlMode.MANUAL;
            case IDLE -> throw new IllegalArgumentException("不能启动 IDLE 动作");
        };
        if (channel.mode != required) {
            throw conflict(required == ControlDto.ControlMode.AUTO ? "请先接通自动模式" : "请先接通手动模式");
        }
    }

    private void requireUnlocked() {
        if (alarmLocked) {
            throw conflict("存在未关闭报警，禁止执行控制操作");
        }
    }

    private MutableChannelState activeChannel() {
        return channels.values().stream()
                .filter(channel -> channel.action != ControlDto.ChannelAction.IDLE)
                .findFirst().orElse(null);
    }

    private MutableChannelState requireChannel(String pointCode) {
        MutableChannelState channel = channels.get(pointCode);
        if (channel == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "测量点不存在或未启用");
        }
        return channel;
    }

    private void resetChannels() {
        globalAction = ControlDto.GlobalAction.IDLE;
        globalPaused = false;
        channels.values().forEach(MutableChannelState::reset);
    }

    private void addChannel(String pointCode, String pointName) {
        channels.put(pointCode, new MutableChannelState(pointCode, pointName));
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private static final class MutableChannelState {

        private final String pointCode;
        private final String pointName;
        private ControlDto.ControlMode mode = ControlDto.ControlMode.OFF;
        private ControlDto.ChannelAction action = ControlDto.ChannelAction.IDLE;
        private boolean manualStarted;
        private boolean automaticStarted;
        private boolean paused;
        private boolean zeroed;
        private BigDecimal targetDisplacementMm;
        private Long runId;

        private MutableChannelState(String pointCode, String pointName) {
            this.pointCode = pointCode;
            this.pointName = pointName;
        }

        private ControlDto.ChannelState snapshot() {
            return new ControlDto.ChannelState(pointCode, pointName, mode, action, manualStarted, automaticStarted,
                    paused, zeroed,
                    targetDisplacementMm, runId);
        }

        private void reset() {
            mode = ControlDto.ControlMode.OFF;
            action = ControlDto.ChannelAction.IDLE;
            manualStarted = false;
            automaticStarted = false;
            paused = false;
            zeroed = false;
            targetDisplacementMm = null;
            runId = null;
        }

        private void clearControlPreservingRun() {
            Long currentRunId = runId;
            reset();
            runId = currentRunId;
        }
    }
}
