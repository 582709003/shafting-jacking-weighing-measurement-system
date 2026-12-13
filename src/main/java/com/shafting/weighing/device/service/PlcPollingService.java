package com.shafting.weighing.device.service;

import com.shafting.weighing.alarm.service.AlarmService;
import com.shafting.weighing.control.dto.ControlDto;
import com.shafting.weighing.control.service.ControlStateService;
import com.shafting.weighing.device.config.PlcProperties;
import com.shafting.weighing.device.dto.PlcBatchDto;
import com.shafting.weighing.device.dto.RealtimeSnapshot;
import com.shafting.weighing.task.dto.TaskDto;
import com.shafting.weighing.task.entity.TestRun;
import com.shafting.weighing.task.mapper.TestRunMapper;
import com.shafting.weighing.task.service.MeasurementTaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PLC 模式下的状态、传感器和稳定采样轮询服务。
 *
 * <p>S7-1200 不使用订阅。本服务轮询反馈和六通道实时值，按 PLC 批次有效数量补读历史样本；
 * 全部样本入库并确认后才处理自动测试完成状态。</p>
 */
@Component
public class PlcPollingService {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlcPollingService.class);
    private static final String COMMUNICATION_ALARM = "PLC_COMMUNICATION";
    private static final String PROCESSING_ALARM = "PLC_DATA_PROCESSING";

    private final PlcProperties properties;
    private final DeviceCommandGateway deviceGateway;
    private final ControlStateService stateService;
    private final PlcBatchImporter batchImporter;
    private final TestRunMapper runMapper;
    private final MeasurementTaskService taskService;
    private final RealtimeStateStore realtimeStateStore;
    private final RealtimePublisher realtimePublisher;
    private final AlarmService alarmService;

    public PlcPollingService(PlcProperties properties,
                             DeviceCommandGateway deviceGateway,
                             ControlStateService stateService,
                             PlcBatchImporter batchImporter,
                             TestRunMapper runMapper,
                             MeasurementTaskService taskService,
                             RealtimeStateStore realtimeStateStore,
                             RealtimePublisher realtimePublisher,
                             AlarmService alarmService) {
        this.properties = properties;
        this.deviceGateway = deviceGateway;
        this.stateService = stateService;
        this.batchImporter = batchImporter;
        this.runMapper = runMapper;
        this.taskService = taskService;
        this.realtimeStateStore = realtimeStateStore;
        this.realtimePublisher = realtimePublisher;
        this.alarmService = alarmService;
    }

    /** 按配置周期读取 PLC；模拟模式立即返回，不建立现场连接。 */
    @Scheduled(fixedDelayString = "${app.plc.poll-interval-ms:200}")
    public void poll() {
        if (!properties.isPlcMode()) {
            return;
        }
        Map<String, BigDecimal> values;
        PlcBatchDto.Header batch;
        Instant feedbackAt;
        try {
            values = deviceGateway.readFeedback(allPollingAddresses());
            feedbackAt = Instant.now();
            batch = deviceGateway.readBatchHeader();
            alarmService.updatePlcSignal(COMMUNICATION_ALARM, false, "S7-1200", "PLC 通讯已恢复");
        } catch (RuntimeException exception) {
            LOGGER.warn("PLC 轮询失败：{}", exception.getMessage());
            stateService.invalidatePlcPermissions();
            try {
                alarmService.updatePlcSignal(COMMUNICATION_ALARM, true, "S7-1200",
                        "PLC 通讯失败，请检查网络、连接参数和点位配置");
            } catch (RuntimeException alarmException) {
                LOGGER.error("记录 PLC 通讯报警失败", alarmException);
            }
            return;
        }
        try {
            handleValues(values, batch, feedbackAt);
            alarmService.updatePlcSignal(PROCESSING_ALARM, false, "Java 数据处理", "PLC 数据处理已恢复");
        } catch (RuntimeException exception) {
            LOGGER.error("PLC 反馈处理失败", exception);
            try {
                alarmService.updatePlcSignal(PROCESSING_ALARM, true, "Java 数据处理",
                        "PLC 反馈已读取，但状态同步或采样保存失败");
            } catch (RuntimeException alarmException) {
                LOGGER.error("记录 PLC 数据处理报警失败", alarmException);
            }
        }
    }

    private void handleValues(Map<String, BigDecimal> values, PlcBatchDto.Header batch, Instant feedbackAt) {
        int selectedChannel = intValue(values, "selectedChannel");
        int mode = intValue(values, "mode");
        int action = intValue(values, "action");
        int runState = intValue(values, "runState");
        ControlDto.PlcRunState plcRunState = ControlDto.PlcRunState.fromCode(runState);
        int processStage = intValue(values, "processStage");
        int faultCode = intValue(values, "faultCode");
        String selectedPoint = PlcPointCatalog.pointCode(selectedChannel);

        // 完成或故障反馈可能同时把 PLC 模式复位为断开，需先保留 Java 已关联的运行。
        Long previousRunId = stateService.activeRunId();
        String previousPointCode = stateService.activePointCode();
        stateService.synchronizePlcFeedback(selectedPoint, mode, action, runState);
        synchronizeAlarmSignals(values);
        synchronizePermissions(values, feedbackAt);
        Long activeRunId = previousRunId == null ? stateService.activeRunId() : previousRunId;
        String activePointCode = previousPointCode == null ? stateService.activePointCode() : previousPointCode;
        TaskDto.TaskResponse task = null;
        if (activeRunId == null && !batch.taskNo().isBlank()) {
            // 服务重启后只凭 PLC 锁存任务编号恢复采样关联，不恢复控制启动状态。
            task = taskService.findRecoverableByTaskNo(batch.taskNo());
            if (task != null) {
                activeRunId = task.runId();
                activePointCode = task.pointCode();
            }
        }
        TestRun activeRun = activeRunId == null ? null : runMapper.selectById(activeRunId);
        if (activeRun != null && task == null) {
            task = taskService.getTask(activeRun.getTaskId());
        }
        Instant capturedAt = Instant.now();

        publishRealtimeValues(values, activeRun, activePointCode,
                runState, processStage, capturedAt);
        boolean completeReady = activeRun != null && batchImporter.importPublished(activeRun,
                task.taskNo(), PlcPointCatalog.channel(task.pointCode()).channelValue(), batch,
                plcRunState == ControlDto.PlcRunState.COMPLETED);
        if (activeRun != null && plcRunState == ControlDto.PlcRunState.COMPLETED) {
            // 收到完成反馈后重新读取批次头，补齐末次公布的记录再决定能否结单。
            PlcBatchDto.Header finalBatch = deviceGateway.readBatchHeader();
            completeReady = batchImporter.importPublished(activeRun, task.taskNo(),
                    PlcPointCatalog.channel(task.pointCode()).channelValue(), finalBatch, true);
        }

        // PLC 完成反馈不能越过缓冲区补读、序号连续性校验和数据库确认。
        if (activeRunId != null && plcRunState == ControlDto.PlcRunState.COMPLETED
                && completeReady && !"STOPPED".equals(task.state())) {
            taskService.completeFromPlc(activeRunId);
            if (previousRunId != null) {
                stateService.finishAction(activePointCode, activeRunId);
            }
        } else if (activeRunId != null && (plcRunState == ControlDto.PlcRunState.FAULT
                || plcRunState == ControlDto.PlcRunState.EMERGENCY_STOP)) {
            String code = "PLC_FAULT_" + faultCode;
            taskService.stopFromPlc(activeRunId, code);
            alarmService.activateFromPlc(code, activePointCode, "PLC 自动测试反馈故障，故障码：" + faultCode);
        }
    }

    private void publishRealtimeValues(Map<String, BigDecimal> values,
                                                              TestRun activeRun,
                                                              String activePointCode,
                                                              int runState,
                                                              int processStage,
                                                              Instant capturedAt) {
        for (String pointCode : PlcPointCatalog.pointCodes()) {
            SensorReading reading = new SensorReading(decimal(values, pointCode + ".displacement"),
                    decimal(values, pointCode + ".force"),
                    intValue(values, pointCode + ".motorRpm"), capturedAt);
            boolean active = activeRun != null && pointCode.equals(activePointCode);
            RealtimeSnapshot snapshot = new RealtimeSnapshot(
                    active ? activeRun.getId() : null,
                    active ? activeRun.getTaskId() : null,
                    pointCode,
                    active ? runStateName(runState) : "IDLE",
                    active ? processStageName(processStage) : "WAITING",
                    reading.displacementMm().setScale(2, RoundingMode.HALF_UP),
                    reading.motorRpm(),
                    reading.forceKn().setScale(1, RoundingMode.HALF_UP),
                    capturedAt);
            if (active) {
                realtimeStateStore.save(snapshot);
            }
            realtimeStateStore.savePoint(snapshot);
            realtimePublisher.publish(snapshot);
        }
    }

    private Map<String, String> allPollingAddresses() {
        Map<String, String> addresses = new LinkedHashMap<>();
        addresses.put("selectedChannel", properties.getFeedbackSelectedChannel());
        addresses.put("mode", properties.getFeedbackMode());
        addresses.put("action", properties.getFeedbackAction());
        addresses.put("runState", properties.getFeedbackRunState());
        addresses.put("processStage", properties.getFeedbackProcessStage());
        addresses.put("faultCode", properties.getFeedbackFaultCode());
        for (String pointCode : PlcPointCatalog.pointCodes()) {
            PlcPointCatalog.ChannelTags tags = PlcPointCatalog.channel(pointCode);
            addresses.put(pointCode + ".displacement", tags.displacement());
            addresses.put(pointCode + ".force", tags.force());
            addresses.put(pointCode + ".motorRpm", tags.motorRpm());
        }
        for (PlcAlarmCatalog.AlarmTag tag : PlcAlarmCatalog.tags()) {
            addresses.put("alarm." + tag.code(), tag.address());
        }
        if (permissionAddressesConfigured()) {
            for (ControlDto.PlcPermission permission : ControlDto.PlcPermission.values()) {
                addresses.put("permission." + permission.key(),
                        properties.getOperationPermission().get(permission.key()));
            }
        }
        return addresses;
    }

    private boolean permissionAddressesConfigured() {
        return java.util.Arrays.stream(ControlDto.PlcPermission.values()).allMatch(permission -> {
            String address = properties.getOperationPermission().get(permission.key());
            return address != null && address.toUpperCase(java.util.Locale.ROOT).endsWith(":BOOL");
        });
    }

    /** 同一轮读取的所有 BOOL 许可必须完整且只含 0/1，否则整批失效。 */
    private void synchronizePermissions(Map<String, BigDecimal> values, Instant feedbackAt) {
        if (!permissionAddressesConfigured()) {
            stateService.invalidatePlcPermissions();
            return;
        }
        Map<String, Boolean> permissions = new LinkedHashMap<>();
        for (ControlDto.PlcPermission permission : ControlDto.PlcPermission.values()) {
            BigDecimal value = values.get("permission." + permission.key());
            if (value == null || value.compareTo(BigDecimal.ZERO) != 0
                    && value.compareTo(BigDecimal.ONE) != 0) {
                stateService.invalidatePlcPermissions();
                throw new IllegalStateException("PLC 操作许可缺失或不是 BOOL：" + permission.key());
            }
            permissions.put(permission.key(), value.compareTo(BigDecimal.ONE) == 0);
        }
        stateService.updatePlcPermissions(permissions, feedbackAt);
    }

    private void synchronizeAlarmSignals(Map<String, BigDecimal> values) {
        for (PlcAlarmCatalog.AlarmTag tag : PlcAlarmCatalog.tags()) {
            alarmService.updatePlcSignal(tag.code(), intValue(values, "alarm." + tag.code()) != 0,
                    "S7-1200 DB12", tag.message());
        }
    }

    private BigDecimal decimal(Map<String, BigDecimal> values, String key) {
        BigDecimal value = values.get(key);
        if (value == null) {
            throw new IllegalStateException("PLC 批量读取缺少字段：" + key);
        }
        return value;
    }

    private int intValue(Map<String, BigDecimal> values, String key) {
        return decimal(values, key).intValue();
    }

    private String runStateName(int state) {
        return switch (ControlDto.PlcRunState.fromCode(state)) {
            case RUNNING -> "RUNNING";
            case PAUSING, PAUSED -> "PAUSED";
            case COMPLETED -> "COMPLETED";
            case FAULT, EMERGENCY_STOP, STOPPING, STOPPED -> "STOPPED";
            default -> "IDLE";
        };
    }

    private String processStageName(int stage) {
        return switch (stage) {
            case 1 -> "LIFTING";
            case 2 -> "LIFTING_HOLDING";
            case 3 -> "LOWERING";
            case 4 -> "LOWERING_HOLDING";
            case 5 -> "COMPLETED";
            default -> "WAITING";
        };
    }
}
