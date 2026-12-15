package com.shafting.weighing.device.service;

import com.shafting.weighing.control.dto.ControlDto;
import com.shafting.weighing.device.config.PlcProperties;
import com.shafting.weighing.device.dto.PlcBatchDto;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 工作页、设置页与现场 S7-1200 之间的设备命令边界。
 *
 * <p>SIMULATOR 模式只保留调用边界，由 {@link DeviceSimulator} 产生联调数据；PLC 模式下本类只负责
 * 写入点位、等待 PLC 反馈和读取传感器，不在 Java 中编排自动顶升动作。</p>
 */
@Component
public class DeviceCommandGateway {

    private static final BigDecimal ZERO_TOLERANCE_MM = new BigDecimal("0.01");
    private static final BigDecimal REAL_TOLERANCE = new BigDecimal("0.001");

    private final PlcProperties properties;
    private final S7PlcClient plcClient;

    public DeviceCommandGateway(PlcProperties properties, S7PlcClient plcClient) {
        this.properties = properties;
        this.plcClient = plcClient;
    }

    /**
     * 每次接通模式都重新选择页面当前通道并确认模式。
     *
     * <p>业务参数在手动动作或自动测量触发前写入，接通模式不写参数。</p>
     */
    public void connectMode(String pointCode, ControlDto.ControlMode mode) {
        if (!properties.isPlcMode()) {
            return;
        }
        selectAxis(pointCode);
        plcClient.pulse(PlcPointCatalog.control(modeControl(mode)));
        plcClient.awaitInt(properties.getFeedbackMode(), mode == ControlDto.ControlMode.MANUAL ? 1 : 2,
                properties.getFeedbackTimeoutMs());
    }

    /** 选择 PLC 轴系并等待读回目标通道；不发送模式或动作命令。 */
    public void selectAxis(String pointCode) {
        if (!properties.isPlcMode()) {
            return;
        }
        PlcPointCatalog.ChannelTags channel = PlcPointCatalog.channel(pointCode);
        plcClient.pulse(channel.selection());
        plcClient.awaitInt(properties.getFeedbackSelectedChannel(), channel.channelValue(),
                properties.getFeedbackTimeoutMs());
    }

    /** 断开当前模式时不重复选择通道，直接切换模式并等待 PLC 返回断开。 */
    public void disconnectMode(ControlDto.ControlMode mode) {
        if (!properties.isPlcMode()) {
            return;
        }
        plcClient.pulse(PlcPointCatalog.control(modeControl(mode)));
        plcClient.awaitInt(properties.getFeedbackMode(), 0, properties.getFeedbackTimeoutMs());
    }

    /** 向当前 PLC 已选通道发送手动启动命令。 */
    public void sendManualStart(String pointCode) {
        pulseAction(PlcPointCatalog.Control.START, ControlDto.PlcTaskType.NONE, ControlDto.PlcRunState.READY);
    }

    /** 自动模式复用同一启动脉冲，PLC 准备完成后回显 READY 和 NONE。 */
    public void sendAutomaticStart(String pointCode) {
        pulseAction(PlcPointCatalog.Control.START, ControlDto.PlcTaskType.NONE, ControlDto.PlcRunState.READY);
    }

    /** 向指定通道独立清零点发送脉冲，并确认位移达到 0.00±0.01 mm。 */
    public void sendDisplacementZero(String pointCode) {
        if (!properties.isPlcMode()) {
            return;
        }
        String zeroAddress = requireConfiguredAddress(properties.getZeroDisplacement(), pointCode, "位移清零");
        plcClient.pulse(zeroAddress);
        plcClient.awaitDecimal(PlcPointCatalog.channel(pointCode).displacement(), BigDecimal.ZERO,
                ZERO_TOLERANCE_MM, properties.getFeedbackTimeoutMs());
    }

    /** 向当前 PLC 已选通道下发上升脉冲并确认动作反馈。 */
    public void sendAscending(String pointCode) {
        pulseAction(PlcPointCatalog.Control.ASCEND, ControlDto.PlcTaskType.MANUAL_RISE,
                ControlDto.PlcRunState.RUNNING);
    }

    /** 向当前 PLC 已选通道下发暂停脉冲并确认暂停反馈。 */
    public void sendPause(String pointCode) {
        pulseRunState(PlcPointCatalog.Control.PAUSE, ControlDto.PlcRunState.PAUSED);
    }

    /** 再次发送暂停/继续脉冲，并确认恢复运行。 */
    public void sendResume(String pointCode) {
        pulseRunState(PlcPointCatalog.Control.PAUSE, ControlDto.PlcRunState.RUNNING);
    }

    /** 向当前 PLC 已选通道下发下降脉冲并确认动作反馈。 */
    public void sendDescending(String pointCode) {
        pulseAction(PlcPointCatalog.Control.DESCEND, ControlDto.PlcTaskType.MANUAL_FALL,
                ControlDto.PlcRunState.RUNNING);
    }

    /** 向当前 PLC 已选通道下发手动快泄脉冲并确认动作反馈。 */
    public void sendQuickRelease(String pointCode) {
        pulseAction(PlcPointCatalog.Control.QUICK_RELEASE, ControlDto.PlcTaskType.MANUAL_RELEASE,
                ControlDto.PlcRunState.RUNNING);
    }

    /** 下发自动测试脉冲；PLC 确认运行后 Java 才把命令视为成功。 */
    public void sendAutomaticTest(String pointCode, String taskNo) {
        if (!properties.isPlcMode()) {
            return;
        }
        // PLC 必须在确认运行前锁存任务编号和通道；不允许用上一批样本继续本次运行。
        plcClient.writeValues(Map.of(properties.getTaskNoRequest(), taskNo));
        Map<String, Object> requestBack = plcClient.readObjects(Map.of("taskNo", properties.getTaskNoRequest()));
        if (!taskNo.equals(textValue(requestBack.get("taskNo")))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "PLC 任务编号写入回读不一致");
        }
        try {
            plcClient.pulse(PlcPointCatalog.control(PlcPointCatalog.Control.AUTO_TEST));
            plcClient.awaitInt(properties.getFeedbackRunState(), ControlDto.PlcRunState.RUNNING.code(),
                    properties.getFeedbackTimeoutMs());
            plcClient.awaitInt(properties.getFeedbackAction(), ControlDto.PlcTaskType.AUTO_TEST.code(),
                    properties.getFeedbackTimeoutMs());
            PlcBatchDto.Header header = readBatchHeader();
            if (taskNo.equals(header.taskNo())
                    && header.channelValue() == PlcPointCatalog.channel(pointCode).channelValue()
                    && header.upCount() == 0 && header.downCount() == 0) {
                return;
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "PLC 自动测试批次确认失败");
        } catch (RuntimeException exception) {
            try {
                sendStop(pointCode);
            } catch (RuntimeException ignored) {
                // PLC 未按本批次接收命令时仍优先向页面报告批次错误。
            }
            throw exception;
        }
    }

    /** 同时读取任务编号、通道和两阶段有效数量，供分段补读前后校验。 */
    public PlcBatchDto.Header readBatchHeader() {
        Map<String, Object> values = plcClient.readObjects(Map.of(
                "taskNo", properties.getTaskNoFeedback(),
                "channel", properties.getBatchChannel(),
                "upCount", properties.getUpValidCount(),
                "downCount", properties.getDownValidCount()));
        return new PlcBatchDto.Header(textValue(values.get("taskNo")),
                numeric(values, "channel").intValueExact(),
                numeric(values, "upCount").intValueExact(),
                numeric(values, "downCount").intValueExact());
    }

    /** 按阶段和零基索引读取一条 PLC 已公布的历史记录。 */
    public PlcBatchDto.Sample readBatchSample(String stage, int index) {
        if (index < 0 || index > 100) {
            throw new IllegalArgumentException("PLC 历史记录索引越界");
        }
        String sequenceTemplate = "LIFTING".equals(stage) ? properties.getUpSequenceTemplate()
                : requireLowering(stage, properties.getDownSequenceTemplate());
        String displacementTemplate = "LIFTING".equals(stage) ? properties.getUpDisplacementTemplate()
                : properties.getDownDisplacementTemplate();
        String forceTemplate = "LIFTING".equals(stage) ? properties.getUpForceTemplate()
                : properties.getDownForceTemplate();
        Map<String, BigDecimal> values = plcClient.readValues(Map.of(
                "sequence", address(sequenceTemplate, index),
                "displacement", address(displacementTemplate, index),
                "force", address(forceTemplate, index)));
        return new PlcBatchDto.Sample(values.get("sequence").longValueExact(),
                values.get("displacement"), values.get("force"));
    }

    /** 数据库成功保存后向 PLC 确认本批次最高连续序号，允许断线后重复确认。 */
    public void ackBatch(String taskNo, long sequence) {
        if (!taskNo.equals(readBatchHeader().taskNo())) {
            throw new IllegalStateException("PLC 批次变化，拒绝确认历史样本");
        }
        // 两个独立点位不是原子写入；先清零旧序号，避免 PLC 短暂看见新编号配旧序号。
        plcClient.writeValues(Map.of(properties.getAckSequence(), 0));
        plcClient.writeValues(Map.of(properties.getAckTaskNo(), taskNo));
        plcClient.writeValues(Map.of(properties.getAckSequence(), Math.toIntExact(sequence)));
        Map<String, Object> readBack = plcClient.readObjects(Map.of(
                "taskNo", properties.getAckTaskNo(), "sequence", properties.getAckSequence()));
        if (!taskNo.equals(textValue(readBack.get("taskNo")))
                || numeric(readBack, "sequence").longValueExact() != sequence) {
            throw new IllegalStateException("PLC 历史样本确认点回读不一致");
        }
    }

    private BigDecimal numeric(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value == null) {
            throw new IllegalStateException("PLC 批次反馈缺少字段：" + key);
        }
        return new BigDecimal(value.toString());
    }

    private String textValue(Object value) {
        return value == null ? "" : value.toString().trim();
    }

    private String address(String template, int index) {
        return template.replace("{index}", Integer.toString(index));
    }

    private String requireLowering(String stage, String value) {
        if (!"LOWERING".equals(stage)) {
            throw new IllegalArgumentException("未知 PLC 采样阶段：" + stage);
        }
        return value;
    }

    /** 下发停止脉冲并确认 PLC 进入已停止状态。 */
    public void sendStop(String pointCode) {
        if (!properties.isPlcMode()) {
            return;
        }
        pulseStop();
        plcClient.awaitInt(properties.getFeedbackRunState(), ControlDto.PlcRunState.STOPPED.code(),
                properties.getFeedbackTimeoutMs());
        plcClient.awaitInt(properties.getFeedbackAction(), ControlDto.PlcTaskType.NONE.code(),
                properties.getFeedbackTimeoutMs());
    }

    /** 普通命令正在等待应答时先发送停止请求，不等待 Java 控制状态锁。 */
    public void pulseStop() {
        if (properties.isPlcMode()) {
            plcClient.pulse(PlcPointCatalog.control(PlcPointCatalog.Control.STOP));
        }
    }

    /** 同时读取指定通道的位移、顶升力和电机转速即时值。 */
    public SensorReading readSensorValues(String pointCode) {
        if (!properties.isPlcMode()) {
            return null;
        }
        PlcPointCatalog.ChannelTags channel = PlcPointCatalog.channel(pointCode);
        Map<String, BigDecimal> values = plcClient.readValues(Map.of(
                "displacement", channel.displacement(),
                "force", channel.force(),
                "motorRpm", channel.motorRpm()));
        return new SensorReading(values.get("displacement"), values.get("force"),
                values.get("motorRpm").intValue(), Instant.now());
    }

    /** 手动动作前写入并核对当前通道的转速（r/min）。上升和快顶同时写入目标位移（mm），由 PLC 到位停机。 */
    public void writeManualConfiguration(String pointCode, BigDecimal targetDisplacementMm, int rpm) {
        if (!properties.isPlcMode()) {
            return;
        }
        PlcPointCatalog.ChannelTags tags = PlcPointCatalog.channel(pointCode);
        Map<String, BigDecimal> expected = new LinkedHashMap<>();
        expected.put(tags.configuredMotorRpm(), BigDecimal.valueOf(rpm));
        if (targetDisplacementMm != null) {
            expected.put(tags.maxDisplacement(), targetDisplacementMm);
        }
        Map<String, Object> writes = new LinkedHashMap<>();
        expected.forEach((address, value) -> writes.put(address, value.floatValue()));
        writeAndVerify(writes, expected);
    }

    /** 自动测量前下发 PLC 控制需要的四项参数并逐项回读。 */
    public void writeAutomaticConfiguration(String pointCode, AutomaticConfiguration values) {
        if (!properties.isPlcMode()) {
            return;
        }
        PlcPointCatalog.ChannelTags tags = PlcPointCatalog.channel(pointCode);
        Map<String, Object> writes = new LinkedHashMap<>();
        writes.put(tags.maxDisplacement(), values.maxDisplacement().floatValue());
        writes.put(tags.configuredMotorRpm(), values.motorRpm().floatValue());
        writes.put(tags.pressureInterval(), values.pressureIntervalMpa());
        writes.put(tags.holdSeconds(), values.holdSeconds().floatValue());

        Map<String, BigDecimal> expected = new LinkedHashMap<>();
        expected.put(tags.maxDisplacement(), values.maxDisplacement());
        expected.put(tags.configuredMotorRpm(), values.motorRpm());
        expected.put(tags.pressureInterval(), BigDecimal.valueOf(values.pressureIntervalMpa()));
        expected.put(tags.holdSeconds(), values.holdSeconds());
        writeAndVerify(writes, expected);
    }

    /** PLC 轮询服务读取反馈点时使用。 */
    public Map<String, BigDecimal> readFeedback(Map<String, String> addresses) {
        if (!properties.isPlcMode()) {
            return Map.of();
        }
        return plcClient.readValues(addresses);
    }

    private void writeAndVerify(Map<String, Object> writes, Map<String, BigDecimal> expectedValues) {
        plcClient.writeValues(writes);
        Map<String, String> reads = new LinkedHashMap<>();
        expectedValues.keySet().forEach(address -> reads.put(address, address));
        Map<String, BigDecimal> actualValues = plcClient.readValues(reads);
        for (Map.Entry<String, BigDecimal> expected : expectedValues.entrySet()) {
            BigDecimal tolerance = expected.getKey().endsWith(":INT") ? BigDecimal.ZERO : REAL_TOLERANCE;
            BigDecimal actual = actualValues.get(expected.getKey());
            if (actual == null || actual.subtract(expected.getValue()).abs().compareTo(tolerance) > 0) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "PLC 参数回读不一致：" + expected.getKey());
            }
        }
    }

    private void pulseAction(PlcPointCatalog.Control control, ControlDto.PlcTaskType expectedTask,
                             ControlDto.PlcRunState expectedState) {
        if (!properties.isPlcMode()) {
            return;
        }
        plcClient.pulse(PlcPointCatalog.control(control));
        plcClient.awaitInt(properties.getFeedbackAction(), expectedTask.code(), properties.getFeedbackTimeoutMs());
        plcClient.awaitInt(properties.getFeedbackRunState(), expectedState.code(), properties.getFeedbackTimeoutMs());
    }

    private void pulseRunState(PlcPointCatalog.Control control, ControlDto.PlcRunState expectedState) {
        if (!properties.isPlcMode()) {
            return;
        }
        plcClient.pulse(PlcPointCatalog.control(control));
        plcClient.awaitInt(properties.getFeedbackRunState(), expectedState.code(), properties.getFeedbackTimeoutMs());
    }

    private PlcPointCatalog.Control modeControl(ControlDto.ControlMode mode) {
        return switch (mode) {
            case MANUAL -> PlcPointCatalog.Control.MANUAL;
            case AUTO -> PlcPointCatalog.Control.AUTO;
            case OFF -> throw new IllegalArgumentException("OFF 不是可发送的 PLC 模式命令");
        };
    }

    private String requireConfiguredAddress(Map<String, String> addresses, String pointCode, String businessName) {
        String address = addresses.get(pointCode);
        if (address == null || address.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "PLC 未配置" + businessName + "点位：" + pointCode);
        }
        return address;
    }

    /** 自动测量启动前写入 PLC 的控制参数。 */
    public record AutomaticConfiguration(
            /** 自动目标位移，单位 mm。 */ BigDecimal maxDisplacement,
            /** 顶升速度，单位 r/min。 */ BigDecimal motorRpm,
            /** 压力间隔，单位 MPa，范围 1～32767。 */ int pressureIntervalMpa,
            /** 间隔保持时间，单位秒。 */ BigDecimal holdSeconds) { }
}

/** 一次同时读取的通道即时值，用于工作页实时显示和 PLC 自动流程采样。 */
record SensorReading(
        /** 位移传感器读数，单位 mm、精度 0.01。 */ BigDecimal displacementMm,
        /** 称重传感器顶升力，单位 kN、精度 0.1。 */ BigDecimal forceKn,
        /** 电机转速即时值，单位 r/min。 */ int motorRpm,
        /** 各项读数的统一采集时间。 */ Instant capturedAt) { }
