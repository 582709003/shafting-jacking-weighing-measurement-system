package com.shafting.weighing.control.service;

import com.shafting.weighing.audit.service.OperationAuditService;
import com.shafting.weighing.alarm.mapper.AlarmEventMapper;
import com.shafting.weighing.control.dto.ControlDto;
import com.shafting.weighing.device.config.PlcProperties;
import com.shafting.weighing.device.service.DeviceCommandGateway;
import com.shafting.weighing.device.service.DeviceSimulator;
import com.shafting.weighing.measurement.entity.MeasurementPoint;
import com.shafting.weighing.measurement.entity.TestConfigPoint;
import com.shafting.weighing.measurement.mapper.MeasurementPointMapper;
import com.shafting.weighing.measurement.mapper.TestConfigPointMapper;
import com.shafting.weighing.task.dto.TaskDto;
import com.shafting.weighing.task.service.MeasurementTaskService;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 编排工作页控制命令、任务持久化、PLC/模拟器设备边界和报警联锁。
 *
 * <p>前端不参与状态判定；每条命令必须先通过本服务校验，再修改内存状态和设备会话。
 * PLC 模式只转发原子命令并等待反馈，自动顶升时序和硬件安全联锁由 PLC 控制程序负责。</p>
 */
@Service
public class ControlCommandService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ControlCommandService.class);
    private static final Long DEFAULT_CONFIG_ID = 1L;

    private final ControlStateService stateService;
    private final MeasurementTaskService taskService;
    private final DeviceSimulator deviceSimulator;
    private final DeviceCommandGateway deviceGateway;
    private final PlcProperties plcProperties;
    private final MeasurementPointMapper pointMapper;
    private final TestConfigPointMapper configPointMapper;
    private final AlarmEventMapper alarmEventMapper;
    private final OperationAuditService auditService;
    private final ReentrantLock commandLock = new ReentrantLock(true);

    public ControlCommandService(ControlStateService stateService,
                                 MeasurementTaskService taskService,
                                 DeviceSimulator deviceSimulator,
                                 DeviceCommandGateway deviceGateway,
                                 PlcProperties plcProperties,
                                 MeasurementPointMapper pointMapper,
                                 TestConfigPointMapper configPointMapper,
                                 AlarmEventMapper alarmEventMapper,
                                 OperationAuditService auditService) {
        this.stateService = stateService;
        this.taskService = taskService;
        this.deviceSimulator = deviceSimulator;
        this.deviceGateway = deviceGateway;
        this.plcProperties = plcProperties;
        this.pointMapper = pointMapper;
        this.configPointMapper = configPointMapper;
        this.alarmEventMapper = alarmEventMapper;
        this.auditService = auditService;
    }

    /** 应用重启后若数据库仍有未关闭报警，保持控制系统报警锁定。 */
    @PostConstruct
    public void initializeAlarmLock() {
        if (alarmEventMapper.countOpenAlarms() > 0) {
            stateService.alarmStop();
        }
    }

    /** 返回控制面板状态；同步外部入库或关闭的报警，避免页面沿用过期许可。 */
    public ControlDto.ControlStateResponse state() {
        ControlDto.ControlStateResponse snapshot = stateService.snapshot();
        int openAlarms = alarmEventMapper.countOpenAlarms();
        if (openAlarms > 0 && !snapshot.alarmLocked()) {
            // 外部写入的报警未经过 AlarmService，首次发现时仍须停机并撤销启动许可。
            emergencyStop("ACTIVE_ALARM");
            snapshot = stateService.snapshot();
        } else if (openAlarms == 0 && snapshot.alarmLocked()) {
            clearAlarmLockWhenSafe();
            snapshot = stateService.snapshot();
        }
        return new ControlDto.ControlStateResponse(snapshot.alarmLocked(), snapshot.plcRunStateCode(),
                snapshot.channels(),
                plcProperties.isPlcMode(), snapshot.operationPermission(), snapshot.plcPermissionFresh());
    }

    /**
     * 工作页控制命令的统一入口：记录独立审计，再将命令交给串行控制流程。
     * 普通命令在审计不可用时不触设备；停止命令为安全例外，仍尝试执行并补偿审计。
     *
     * @param request 页面提交的命令、通道及幂等命令号
     * @param username 当前登录账号，用于审计和自动任务归属
     * @return 命令执行并同步报警后的控制状态
     */
    public ControlDto.ControlStateResponse execute(ControlDto.CommandRequest request, String username) {
        // 停止命令既可绕过普通审计失败阻断，也可在其他命令等待 PLC 应答时抢先发出脉冲。
        boolean stop = request.commandType() == ControlDto.CommandType.MANUAL_STOP
                || request.commandType() == ControlDto.CommandType.AUTO_STOP;
        return auditService.capture(username, "CONTROL", request.commandType().name(), null,
                plcProperties.isPlcMode() ? "PLC" : "SIMULATOR", request.pointCode(), request.commandNo(),
                stop, () -> executeWithLock(request, username, stop));
    }

    /** 串行化命令和报警停机，避免并发请求同时改变通道状态或交错下发设备指令。 */
    private ControlDto.ControlStateResponse executeWithLock(ControlDto.CommandRequest request, String username,
                                                             boolean stop) {
        if (!commandLock.tryLock()) {
            if (stop && plcProperties.isPlcMode()) {
                // 普通命令等待 PLC 应答时先给现场一个停止脉冲；锁内再确认并最终停止。
                deviceGateway.pulseStop();
            }
            commandLock.lock();
        }
        try {
            return executeLocked(request, username);
        } finally {
            commandLock.unlock();
        }
    }

    /** 在持锁状态下完成联锁校验和命令分派；普通命令失败时不进入对应设备动作。 */
    private ControlDto.ControlStateResponse executeLocked(ControlDto.CommandRequest request, String username) {
        boolean stop = request.commandType() == ControlDto.CommandType.MANUAL_STOP
                || request.commandType() == ControlDto.CommandType.AUTO_STOP;
        // 每次发命令前重新查数据库，覆盖其他入口直接入库但尚未同步到内存的报警。
        if (!stop && alarmEventMapper.countOpenAlarms() > 0) {
            if (!stateService.snapshot().alarmLocked()) {
                emergencyStopLocked("ACTIVE_ALARM");
            }
            throw conflict("存在未关闭报警，不能执行控制命令");
        }
        if (plcProperties.isPlcMode()) {
            Integer stateCode = stateService.snapshot().plcRunStateCode();
            // 现场状态未知或处于故障、急停、切换过渡期时禁止普通操作；停止始终保留入口。
            if (stateCode == null && !stop) {
                throw conflict("PLC 状态尚未同步，不能下发控制命令");
            }
            if (!stop) {
                ControlDto.PlcRunState plcState = ControlDto.PlcRunState.fromCode(stateCode);
                if (plcState == ControlDto.PlcRunState.INIT || plcState == ControlDto.PlcRunState.FAULT
                        || plcState == ControlDto.PlcRunState.EMERGENCY_STOP
                        || plcState == ControlDto.PlcRunState.STARTING
                        || plcState == ControlDto.PlcRunState.PAUSING
                        || plcState == ControlDto.PlcRunState.STOPPING) {
                    throw conflict("PLC 状态未就绪，不能执行当前命令：" + plcState);
                }
                checkPlcPermissions(request.commandType());
            }
        }
        // 未指定方案时使用当前约定的默认方案；动作方法仍按通道查找并校验具体参数。
        Long configId = request.configId() == null ? DEFAULT_CONFIG_ID : request.configId();
        switch (request.commandType()) {
            case SELECT_AXIS -> selectAxis(requirePointCode(request));
            case MANUAL_CONNECT -> connectMode(requirePointCode(request), ControlDto.ControlMode.MANUAL);
            case MANUAL_DISCONNECT -> disconnectMode(requirePointCode(request), ControlDto.ControlMode.MANUAL);
            case AUTO_CONNECT -> connectMode(requirePointCode(request), ControlDto.ControlMode.AUTO);
            case AUTO_DISCONNECT -> disconnectMode(requirePointCode(request), ControlDto.ControlMode.AUTO);
            case ZERO_DISPLACEMENT -> {
                String pointCode = requirePointCode(request);
                // 先校验控制状态，再向 PLC 写零；写零失败时不得把通道标记为已清零。
                stateService.assertZeroAllowed(pointCode);
                if (plcProperties.isPlcMode()) {
                    deviceGateway.sendDisplacementZero(pointCode);
                } else {
                    deviceSimulator.zeroDisplacement(pointCode);
                }
                stateService.markZeroed(pointCode);
            }
            case MANUAL_ENABLE -> startManualControl(requirePointCode(request));
            case AUTO_ENABLE -> startAutomaticControl(requirePointCode(request));
            case MANUAL_ASCEND -> startManual(request, configId, ControlDto.ChannelAction.ASCENDING);
            case MANUAL_QUICK_ASCEND -> startManual(request, configId, ControlDto.ChannelAction.MANUAL_QUICK_ASCEND);
            case MANUAL_DESCEND -> startManual(request, configId, ControlDto.ChannelAction.DESCENDING);
            case MANUAL_QUICK_RELEASE -> startManual(request, configId,
                    ControlDto.ChannelAction.MANUAL_QUICK_RELEASE);
            case MANUAL_PAUSE -> pauseManual(requirePointCode(request));
            case MANUAL_RESUME -> resumeManual(requirePointCode(request));
            case MANUAL_STOP -> stopManual(requirePointCode(request));
            case AUTO_TEST_START -> startAutoTest(request, configId, username);
            case AUTO_PAUSE -> pauseAutomatic(requirePointCode(request), request.commandNo());
            case AUTO_RESUME -> resumeAutomatic(requirePointCode(request), request.commandNo());
            case AUTO_STOP -> stopAutomatic(requirePointCode(request), request.commandNo());
        }
        return state();
    }

    /** 将页面命令映射为 PLC 操作许可；缺失、过期或为假时由状态服务拒绝下发。 */
    private void checkPlcPermissions(ControlDto.CommandType command) {
        List<ControlDto.PlcPermission> required = switch (command) {
            case SELECT_AXIS -> List.of(ControlDto.PlcPermission.SELECT_AXIS);
            case MANUAL_CONNECT -> List.of(ControlDto.PlcPermission.SELECT_AXIS, ControlDto.PlcPermission.MANUAL_MODE);
            case AUTO_CONNECT -> List.of(ControlDto.PlcPermission.SELECT_AXIS, ControlDto.PlcPermission.AUTO_MODE);
            case MANUAL_DISCONNECT -> List.of(ControlDto.PlcPermission.MANUAL_MODE);
            case AUTO_DISCONNECT -> List.of(ControlDto.PlcPermission.AUTO_MODE);
            case ZERO_DISPLACEMENT -> List.of(ControlDto.PlcPermission.ZERO);
            case MANUAL_ENABLE, AUTO_ENABLE -> List.of(ControlDto.PlcPermission.START);
            case MANUAL_ASCEND, MANUAL_QUICK_ASCEND -> List.of(ControlDto.PlcPermission.RISE);
            case MANUAL_DESCEND -> List.of(ControlDto.PlcPermission.FALL);
            case MANUAL_QUICK_RELEASE -> List.of(ControlDto.PlcPermission.MANUAL_RELEASE);
            case AUTO_TEST_START -> List.of(ControlDto.PlcPermission.AUTO_TEST);
            case MANUAL_PAUSE, AUTO_PAUSE -> List.of(ControlDto.PlcPermission.PAUSE);
            case MANUAL_RESUME, AUTO_RESUME -> List.of(ControlDto.PlcPermission.RESUME);
            case MANUAL_STOP, AUTO_STOP -> List.of(); // 停止不依赖 PLC 普通操作许可。
        };
        required.forEach(stateService::requirePlcPermission);
    }

    /** 报警发生时停止全部运行并锁定控制，故障码保存报警编码。 */
    public void emergencyStop(String alarmCode) {
        commandLock.lock();
        try {
            emergencyStopLocked(alarmCode);
        } finally {
            commandLock.unlock();
        }
    }

    /** 报警停机的持锁实现：先尽力停设备，再结束运行并锁定所有控制入口。 */
    private void emergencyStopLocked(String alarmCode) {
        if (plcProperties.isPlcMode()) {
            String activePointCode = stateService.activePointCode();
            if (activePointCode != null && !"PLC_COMMUNICATION".equals(alarmCode)) {
                try {
                    // DB12 设备报警时补发停止脉冲；即使 PLC 未确认，也必须继续完成软件侧锁定。
                    deviceGateway.sendStop(activePointCode);
                } catch (RuntimeException exception) {
                    LOGGER.warn("PLC 报警停机指令未确认，报警编码={}，原因={}", alarmCode, exception.getMessage());
                }
            }
        } else {
            deviceSimulator.stopAllManual();
        }
        stopAllRuns(alarmCode);
        stateService.alarmStop();
    }

    /** 全部报警关闭后解除锁定，但不恢复任何模式或动作。 */
    public void clearAlarmLockWhenSafe() {
        commandLock.lock();
        try {
            if (alarmEventMapper.countOpenAlarms() == 0) {
                stateService.clearAlarmLock();
            }
        } finally {
            commandLock.unlock();
        }
    }

    /** 待机切换通道时先校验控制状态，再等待设备确认所选通道。 */
    private void selectAxis(String pointCode) {
        stateService.assertSelectAxisAllowed(pointCode);
        deviceGateway.selectAxis(pointCode);
    }

    /** 接通模式前处理上次遗留运行，设备确认后才更新页面控制状态。 */
    private void connectMode(String pointCode, ControlDto.ControlMode mode) {
        ControlDto.ChannelState channel = stateService.channel(pointCode);
        if (channel.mode() != mode && channel.action() == ControlDto.ChannelAction.IDLE
                && channel.runId() != null) {
            // 自动运行停止后可能短暂保留关联主键，切换模式前先关闭，避免遗留设备会话。
            taskService.forceStop(channel.runId(), null);
        }
        stateService.assertConnectModeAllowed(pointCode, mode);
        deviceGateway.connectMode(pointCode, mode);
        stateService.connectMode(pointCode, mode);
    }

    /** 断开模式时先停当前动作和关联运行，设备断开成功后再清理控制状态。 */
    private void disconnectMode(String pointCode, ControlDto.ControlMode mode) {
        ControlDto.ChannelState channel = stateService.channel(pointCode);
        stateService.assertDisconnectModeAllowed(pointCode, mode);
        if (mode == ControlDto.ControlMode.MANUAL && channel.action() != ControlDto.ChannelAction.IDLE) {
            if (plcProperties.isPlcMode()) {
                deviceGateway.sendStop(pointCode);
            } else {
                deviceSimulator.stopManual(pointCode);
            }
        }
        if (channel.runId() != null) {
            taskService.forceStop(channel.runId(), null);
        }
        deviceGateway.disconnectMode(mode);
        stateService.disconnectMode(pointCode, mode);
    }

    /** 校验成功后向 PLC 发送启动脉冲；模拟模式只更新既有内存状态。 */
    private void startManualControl(String pointCode) {
        stateService.assertManualStartAllowed(pointCode);
        deviceGateway.sendManualStart(pointCode);
        stateService.startManual(pointCode);
    }

    /** 自动启动复用 PLC 手动启动点，但只在 PLC 确认 READY/NONE 后更新页面许可。 */
    private void startAutomaticControl(String pointCode) {
        stateService.assertAutomaticStartAllowed(pointCode);
        deviceGateway.sendAutomaticStart(pointCode);
        stateService.startAutomatic(pointCode);
    }

    /**
     * 手动动作读取当前通道已保存参数；上升与快顶使用自动目标位移，快动作使用独立转速。
     * PLC 先写入并回读参数，再复核状态与许可，设备确认动作后才更新页面状态。
     * 模拟器先占用通道状态；启动失败时撤销该状态，避免页面卡在运行中。
     */
    private void startManual(ControlDto.CommandRequest request, Long configId,
                             ControlDto.ChannelAction action) {
        String pointCode = requirePointCode(request);
        MeasurementPoint point = requirePoint(pointCode);
        stateService.assertActionAllowed(pointCode, action, action.isAscent());
        TestConfigPoint config = requireConfigPoint(configId, point.getId());
        BigDecimal target = action.isAscent() ? validateAscent(config.getMaxDisplacement()) : null;
        Integer rpm = action.isQuick() ? config.getQuickMotorRpm() : config.getMotorRpm();
        if (rpm == null || rpm <= 0) {
            throw conflict("请先在轴系设置中配置" + (action.isQuick() ? "快顶快泄速度" : "顶升速度"));
        }
        if (plcProperties.isPlcMode()) {
            // 普通动作也重写转速，避免沿用快顶或快泄留下的高速设定。
            deviceGateway.writeManualConfiguration(pointCode, target, rpm);
            stateService.assertActionAllowed(pointCode, action, action.isAscent());
            checkPlcPermissions(request.commandType());
            sendManualPlcAction(pointCode, action);
            stateService.confirmManualAction(pointCode, action, target);
        } else {
            stateService.beginAction(pointCode, action, target, action.isAscent());
            try {
                deviceSimulator.startManualAction(pointCode, action, target, rpm);
            } catch (RuntimeException exception) {
                stateService.finishAction(pointCode, null);
                throw exception;
            }
        }
    }

    /** 手动动作到 PLC 原子命令的映射；快顶复用上升脉冲，快泄只作用于当前通道。 */
    private void sendManualPlcAction(String pointCode, ControlDto.ChannelAction action) {
        switch (action) {
            case ASCENDING, MANUAL_QUICK_ASCEND -> deviceGateway.sendAscending(pointCode);
            case DESCENDING -> deviceGateway.sendDescending(pointCode);
            case MANUAL_QUICK_RELEASE -> deviceGateway.sendQuickRelease(pointCode);
            case IDLE, AUTO_TEST -> throw new IllegalArgumentException("不是手动 PLC 动作：" + action);
        }
    }

    /** 只停止当前通道正在执行的手动动作；设备停止后清理页面运行状态。 */
    private void stopManual(String pointCode) {
        ControlDto.ChannelState channel = stateService.channel(pointCode);
        boolean manualAction = channel.action().isAscent()
                || channel.action() == ControlDto.ChannelAction.DESCENDING
                || channel.action() == ControlDto.ChannelAction.MANUAL_QUICK_RELEASE;
        if (channel.mode() != ControlDto.ControlMode.MANUAL || !manualAction) {
            throw conflict("当前通道没有可停止的手动运行");
        }
        if (plcProperties.isPlcMode()) {
            deviceGateway.sendStop(pointCode);
        } else {
            deviceSimulator.stopManual(pointCode);
        }
        stateService.finishAction(pointCode, null);
    }

    /** 确认手动动作正在运行，设备暂停成功后才标记通道暂停。 */
    private void pauseManual(String pointCode) {
        requireManualAction(pointCode, false);
        if (plcProperties.isPlcMode()) {
            deviceGateway.sendPause(pointCode);
        } else {
            deviceSimulator.pauseManual(pointCode);
        }
        stateService.pauseChannelAction(pointCode);
    }

    /** 确认手动动作已暂停，设备继续成功后才恢复通道运行状态。 */
    private void resumeManual(String pointCode) {
        requireManualAction(pointCode, true);
        if (plcProperties.isPlcMode()) {
            deviceGateway.sendResume(pointCode);
        } else {
            deviceSimulator.resumeManual(pointCode);
        }
        stateService.resumeChannelAction(pointCode);
    }

    /** 校验当前通道存在指定暂停状态的手动动作，避免暂停或继续作用于错误任务。 */
    private ControlDto.ChannelState requireManualAction(String pointCode, boolean paused) {
        ControlDto.ChannelState channel = stateService.channel(pointCode);
        boolean manualAction = channel.action().isAscent()
                || channel.action() == ControlDto.ChannelAction.DESCENDING
                || channel.action() == ControlDto.ChannelAction.MANUAL_QUICK_RELEASE;
        if (!manualAction || channel.paused() != paused) {
            throw conflict(paused ? "当前通道没有暂停的手动动作" : "当前通道没有可暂停的手动动作");
        }
        return channel;
    }

    /**
     * 自动测试先校验并下发通道参数，再创建持久化任务并启动运行。
     * PLC 模式的自动时序由设备执行；任务创建后若启动失败，记录失败状态并释放通道。
     */
    private void startAutoTest(ControlDto.CommandRequest request, Long configId, String username) {
        String pointCode = requirePointCode(request);
        MeasurementPoint point = requirePoint(pointCode);
        TestConfigPoint config = requireConfigPoint(configId, point.getId());
        DeviceCommandGateway.AutomaticConfiguration automaticConfiguration =
                automaticConfiguration(config);
        if (alarmEventMapper.countOpenAlarms() > 0) {
            emergencyStop("ACTIVE_ALARM");
            throw conflict("存在未关闭报警，不能启动自动测试");
        }
        stateService.assertActionAllowed(pointCode, ControlDto.ChannelAction.AUTO_TEST, true);
        TaskDto.TaskResponse task = null;
        try {
            if (plcProperties.isPlcMode()) {
                // 参数回读全部一致后才创建运行并发送自动测量脉冲。
                deviceGateway.writeAutomaticConfiguration(pointCode, automaticConfiguration);
            }
            task = taskService.createAutomaticControlTask(configId, pointCode,
                    point.getPointName() + "自动测试", username);
            TaskDto.TaskResponse running = taskService.command(task.runId(),
                    new TaskDto.CommandRequest(request.commandNo(), TaskDto.CommandType.START));
            stateService.beginAction(pointCode, ControlDto.ChannelAction.AUTO_TEST, null, true);
            stateService.attachRun(pointCode, running.runId());
        } catch (RuntimeException exception) {
            if (task != null) {
                // 任务创建已单独提交；PLC 未确认启动时也必须留下明确的失败状态和故障码。
                taskService.stopFromPlc(task.runId(), "PLC_COMMAND_FAILED");
            }
            stateService.finishAction(pointCode, null);
            throw exception;
        }
    }

    /** 确认通道关联着指定暂停状态的自动运行，供暂停和继续命令复用。 */
    private ControlDto.ChannelState requireAutoRun(String pointCode, boolean paused) {
        ControlDto.ChannelState channel = stateService.channel(pointCode);
        if (channel.action() != ControlDto.ChannelAction.AUTO_TEST
                || channel.paused() != paused || channel.runId() == null) {
            throw conflict("当前通道自动测试状态不允许该操作");
        }
        return channel;
    }

    /** 先由任务服务持久化并转发暂停命令，成功后同步控制面板状态。 */
    private void pauseAutomatic(String pointCode, String commandNo) {
        ControlDto.ChannelState channel = requireAutoRun(pointCode, false);
        taskService.command(channel.runId(), new TaskDto.CommandRequest(commandNo, TaskDto.CommandType.PAUSE));
        stateService.pauseChannelAction(pointCode);
    }

    /** 先由任务服务持久化并转发继续命令，成功后同步控制面板状态。 */
    private void resumeAutomatic(String pointCode, String commandNo) {
        ControlDto.ChannelState channel = requireAutoRun(pointCode, true);
        taskService.command(channel.runId(), new TaskDto.CommandRequest(commandNo, TaskDto.CommandType.RESUME));
        stateService.resumeChannelAction(pointCode);
    }

    /** 只停止当前通道关联的自动运行；任务服务确认后结束页面动作。 */
    private void stopAutomatic(String pointCode, String commandNo) {
        ControlDto.ChannelState channel = stateService.channel(pointCode);
        if (channel.mode() != ControlDto.ControlMode.AUTO
                || channel.action() != ControlDto.ChannelAction.AUTO_TEST || channel.runId() == null) {
            throw conflict("当前通道没有可停止的自动动作");
        }
        taskService.command(channel.runId(), new TaskDto.CommandRequest(commandNo, TaskDto.CommandType.STOP));
        stateService.finishAction(pointCode, channel.runId());
    }

    /** 手动上升和快顶要求正的自动目标位移，并按 PLC 参数精度保留两位小数。 */
    private BigDecimal validateAscent(BigDecimal target) {
        if (target == null || target.signum() <= 0) {
            throw conflict("请先在轴系设置中配置大于 0 mm 的自动目标位移");
        }
        return target.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /**
     * 从已保存的通道参数构造 PLC 自动测试参数；缺项或压力间隔超出 INT 正整数范围时拒绝启动。
     * 标准力和顶升系数在此校验，实际下发项为目标位移、转速、压力间隔和保持时间。
     */
    private DeviceCommandGateway.AutomaticConfiguration automaticConfiguration(TestConfigPoint config) {
        if (config.getStandardForce() == null || config.getStandardForce().signum() <= 0
                || config.getJackingCoefficient() == null || config.getJackingCoefficient().signum() <= 0
                || config.getMaxDisplacement() == null || config.getMaxDisplacement().signum() <= 0
                || config.getMotorRpm() == null || config.getMotorRpm() <= 0
                || config.getPressureIntervalMpa() == null || config.getPressureIntervalMpa().signum() <= 0
                || config.getHoldSeconds() == null || config.getHoldSeconds() <= 0) {
            throw conflict("当前通道自动测量参数未完整配置");
        }
        int pressureInterval;
        try {
            pressureInterval = config.getPressureIntervalMpa().intValueExact();
        } catch (ArithmeticException exception) {
            throw conflict("压力间隔必须是 1～32767 MPa 的整数");
        }
        if (pressureInterval > Short.MAX_VALUE) {
            throw conflict("压力间隔必须是 1～32767 MPa 的整数");
        }
        return new DeviceCommandGateway.AutomaticConfiguration(config.getMaxDisplacement(),
                BigDecimal.valueOf(config.getMotorRpm()), pressureInterval,
                BigDecimal.valueOf(config.getHoldSeconds()));
    }

    /** 按方案和测量点取得本次动作参数，缺失时返回请求参数错误。 */
    private TestConfigPoint requireConfigPoint(Long configId, Long pointId) {
        TestConfigPoint config = configPointMapper.selectOne(Wrappers.<TestConfigPoint>lambdaQuery()
                .eq(TestConfigPoint::getConfigId, configId)
                .eq(TestConfigPoint::getPointId, pointId));
        if (config == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "测量点参数不存在");
        }
        return config;
    }

    /** 只允许对仍启用的测量点执行控制命令。 */
    private MeasurementPoint requirePoint(String pointCode) {
        MeasurementPoint point = pointMapper.selectOne(Wrappers.<MeasurementPoint>lambdaQuery()
                .eq(MeasurementPoint::getPointCode, pointCode)
                .eq(MeasurementPoint::getEnabled, 1));
        if (point == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "测量点不存在或已停用");
        }
        return point;
    }

    /** 通道级命令必须明确指定测量点，避免将空通道传给设备层。 */
    private String requirePointCode(ControlDto.CommandRequest request) {
        if (request.pointCode() == null || request.pointCode().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "该命令必须指定测量点");
        }
        return request.pointCode();
    }

    /** 报警停机时按运行号去重停止已关联任务，保留故障编码用于事后追溯。 */
    private void stopAllRuns(String faultCode) {
        stateService.snapshot().channels().stream()
                .map(ControlDto.ChannelState::runId)
                .filter(Objects::nonNull)
                .distinct()
                .forEach(runId -> taskService.forceStop(runId, faultCode));
    }

    /** 将当前控制状态不允许的操作统一返回 HTTP 409。 */
    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

}
