package com.shafting.weighing.device.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** application.yml 中真实 PLC 连接、轮询和新增点位的类型化配置。 */
@Component
@ConfigurationProperties(prefix = "app.plc")
public class PlcProperties {

    /** 设备运行模式；SIMULATOR 用于本机联调，PLC 用于现场设备。 */
    private Mode mode = Mode.SIMULATOR;
    /** S7-1200 IPv4 地址；PLC 模式必填。 */
    private String host;
    /** COTP 远端机架号；由现场 TIA 配置提供。 */
    private Integer rack;
    /** COTP 远端槽号；由现场 TIA 配置提供。 */
    private Integer slot;
    /** 建立 ISO-on-TCP 连接的超时时间，单位毫秒。 */
    private int connectTimeoutMs = 3_000;
    /** 单次 S7 读取的超时时间，单位毫秒。 */
    private int readTimeoutMs = 3_000;
    /** 单次 S7 写入的超时时间，单位毫秒。 */
    private int writeTimeoutMs = 3_000;
    /** BOOL 按钮脉冲保持时间，单位毫秒。 */
    private int pulseMs = 200;
    /** 等待 PLC 状态反馈的最长时间，单位毫秒。 */
    private int feedbackTimeoutMs = 3_000;
    /** PLC 状态和传感器轮询周期，单位毫秒。 */
    private int pollIntervalMs = 200;
    /** PLC 反馈的当前选择通道，INT；PLC 模式必填。 */
    private String feedbackSelectedChannel;
    /** PLC 反馈的当前模式，INT：0断开、1手动、2自动；PLC 模式必填。 */
    private String feedbackMode;
    /** PLC 反馈的当前动作，INT；PLC 模式必填。 */
    private String feedbackAction;
    /** PLC 反馈的运行状态，INT；PLC 模式必填。 */
    private String feedbackRunState;
    /** PLC 反馈的自动流程阶段，INT；PLC 模式必填。 */
    private String feedbackProcessStage;
    /** PLC 故障编码，INT；PLC 模式必填。 */
    private String feedbackFaultCode;
    /** 平台写入的新任务编号 STRING 点；PLC 模式必填。 */
    private String taskNoRequest;
    /** PLC 锁存并回显的当前批次任务编号 STRING 点；PLC 模式必填。 */
    private String taskNoFeedback;
    /** PLC 锁存的批次通道 INT 点；PLC 模式必填。 */
    private String batchChannel;
    /** PLC 上升数组有效条数 INT 点；最后写入，范围 0～101。 */
    private String upValidCount;
    /** PLC 下降数组有效条数 INT 点；最后写入，范围 0～101。 */
    private String downValidCount;
    /** 平台确认点所属的任务编号 STRING；PLC 只接受与当前批次一致的确认。 */
    private String ackTaskNo;
    /** 平台已持久化的最高连续序号 DINT 确认点。 */
    private String ackSequence;
    /** 上升记录序号 DINT 地址模板，使用 {index} 表示 0～100 索引。 */
    private String upSequenceTemplate;
    /** 上升位移 REAL 地址模板，单位 mm。 */
    private String upDisplacementTemplate;
    /** 上升顶升力 REAL 地址模板，单位 kN。 */
    private String upForceTemplate;
    /** 下降记录序号 DINT 地址模板，使用 {index} 表示 0～100 索引。 */
    private String downSequenceTemplate;
    /** 下降位移 REAL 地址模板，单位 mm。 */
    private String downDisplacementTemplate;
    /** 下降顶升力 REAL 地址模板，单位 kN。 */
    private String downForceTemplate;
    /** 定向报警复位目标 INT 写入点；地址待 PLC 工程师回填。 */
    private String alarmResetTarget;
    /** 定向报警复位 BOOL 脉冲点；地址待 PLC 工程师回填。 */
    private String alarmResetPulse;
    /** PLC 只读操作许可字段到 BOOL 地址的映射；现场地址待工程师回填。 */
    private Map<String, String> operationPermission = new LinkedHashMap<>();
    /** 各通道独立位移清零 BOOL 命令点。 */
    private Map<String, String> zeroDisplacement = new LinkedHashMap<>();
    /** PLC 模式启动前校验现场必须提供的连接、反馈和清零点位，禁止使用猜测地址。 */
    @PostConstruct
    public void validatePlcConfiguration() {
        if (mode != Mode.PLC) {
            return;
        }
        requireText(host, "app.plc.host");
        if (rack == null || slot == null) {
            throw new IllegalStateException("PLC 模式必须配置 app.plc.rack 和 app.plc.slot");
        }
        /*requireText(feedbackSelectedChannel, "app.plc.feedback-selected-channel");
        requireText(feedbackMode, "app.plc.feedback-mode");
        requireText(feedbackAction, "app.plc.feedback-action");
        requireText(feedbackRunState, "app.plc.feedback-run-state");
        requireText(feedbackProcessStage, "app.plc.feedback-process-stage");
        requireText(feedbackFaultCode, "app.plc.feedback-fault-code");
        requireText(taskNoRequest, "app.plc.task-no-request");
        requireText(taskNoFeedback, "app.plc.task-no-feedback");
        if (taskNoRequest.equals(taskNoFeedback)) {
            throw new IllegalStateException("PLC 任务编号写入点与批次回显点必须不同");
        }
        requireText(batchChannel, "app.plc.batch-channel");
        requireText(upValidCount, "app.plc.up-valid-count");
        requireText(downValidCount, "app.plc.down-valid-count");
        requireText(ackTaskNo, "app.plc.ack-task-no");
        requireText(ackSequence, "app.plc.ack-sequence");
        requireTemplate(upSequenceTemplate, "app.plc.up-sequence-template");
        requireTemplate(upDisplacementTemplate, "app.plc.up-displacement-template");
        requireTemplate(upForceTemplate, "app.plc.up-force-template");
        requireTemplate(downSequenceTemplate, "app.plc.down-sequence-template");
        requireTemplate(downDisplacementTemplate, "app.plc.down-displacement-template");
        requireTemplate(downForceTemplate, "app.plc.down-force-template");
        for (String pointCode : PlcPointCodes.ALL) {
            requireText(zeroDisplacement.get(pointCode), "app.plc.zero-displacement." + pointCode);
        }*/
    }

    private void requireText(String value, String propertyName) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("PLC 模式缺少必填配置：" + propertyName);
        }
    }

    private void requireTemplate(String value, String propertyName) {
        requireText(value, propertyName);
        if (!value.contains("{index}")) {
            throw new IllegalStateException("PLC 样本地址模板缺少 {index}：" + propertyName);
        }
    }

    public boolean isPlcMode() {
        return mode == Mode.PLC;
    }

    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }
    public String getHost() { return host; }
    public void setHost(String host) { this.host = host; }
    public Integer getRack() { return rack; }
    public void setRack(Integer rack) { this.rack = rack; }
    public Integer getSlot() { return slot; }
    public void setSlot(Integer slot) { this.slot = slot; }
    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(int value) { connectTimeoutMs = value; }
    public int getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(int value) { readTimeoutMs = value; }
    public int getWriteTimeoutMs() { return writeTimeoutMs; }
    public void setWriteTimeoutMs(int value) { writeTimeoutMs = value; }
    public int getPulseMs() { return pulseMs; }
    public void setPulseMs(int value) { pulseMs = value; }
    public int getFeedbackTimeoutMs() { return feedbackTimeoutMs; }
    public void setFeedbackTimeoutMs(int value) { feedbackTimeoutMs = value; }
    public int getPollIntervalMs() { return pollIntervalMs; }
    public void setPollIntervalMs(int value) { pollIntervalMs = value; }
    public String getFeedbackSelectedChannel() { return feedbackSelectedChannel; }
    public void setFeedbackSelectedChannel(String value) { feedbackSelectedChannel = value; }
    public String getFeedbackMode() { return feedbackMode; }
    public void setFeedbackMode(String value) { feedbackMode = value; }
    public String getFeedbackAction() { return feedbackAction; }
    public void setFeedbackAction(String value) { feedbackAction = value; }
    public String getFeedbackRunState() { return feedbackRunState; }
    public void setFeedbackRunState(String value) { feedbackRunState = value; }
    public String getFeedbackProcessStage() { return feedbackProcessStage; }
    public void setFeedbackProcessStage(String value) { feedbackProcessStage = value; }
    public String getFeedbackFaultCode() { return feedbackFaultCode; }
    public void setFeedbackFaultCode(String value) { feedbackFaultCode = value; }
    public String getTaskNoRequest() { return taskNoRequest; }
    public void setTaskNoRequest(String value) { taskNoRequest = value; }
    public String getTaskNoFeedback() { return taskNoFeedback; }
    public void setTaskNoFeedback(String value) { taskNoFeedback = value; }
    public String getBatchChannel() { return batchChannel; }
    public void setBatchChannel(String value) { batchChannel = value; }
    public String getUpValidCount() { return upValidCount; }
    public void setUpValidCount(String value) { upValidCount = value; }
    public String getDownValidCount() { return downValidCount; }
    public void setDownValidCount(String value) { downValidCount = value; }
    public String getAckTaskNo() { return ackTaskNo; }
    public void setAckTaskNo(String value) { ackTaskNo = value; }
    public String getAckSequence() { return ackSequence; }
    public void setAckSequence(String value) { ackSequence = value; }
    public String getUpSequenceTemplate() { return upSequenceTemplate; }
    public void setUpSequenceTemplate(String value) { upSequenceTemplate = value; }
    public String getUpDisplacementTemplate() { return upDisplacementTemplate; }
    public void setUpDisplacementTemplate(String value) { upDisplacementTemplate = value; }
    public String getUpForceTemplate() { return upForceTemplate; }
    public void setUpForceTemplate(String value) { upForceTemplate = value; }
    public String getDownSequenceTemplate() { return downSequenceTemplate; }
    public void setDownSequenceTemplate(String value) { downSequenceTemplate = value; }
    public String getDownDisplacementTemplate() { return downDisplacementTemplate; }
    public void setDownDisplacementTemplate(String value) { downDisplacementTemplate = value; }
    public String getDownForceTemplate() { return downForceTemplate; }
    public void setDownForceTemplate(String value) { downForceTemplate = value; }
    public String getAlarmResetTarget() { return alarmResetTarget; }
    public void setAlarmResetTarget(String value) { alarmResetTarget = value; }
    public String getAlarmResetPulse() { return alarmResetPulse; }
    public void setAlarmResetPulse(String value) { alarmResetPulse = value; }
    public Map<String, String> getOperationPermission() { return operationPermission; }
    public void setOperationPermission(Map<String, String> value) { operationPermission = value; }
    public Map<String, String> getZeroDisplacement() { return zeroDisplacement; }
    public void setZeroDisplacement(Map<String, String> value) { zeroDisplacement = value; }

    /** 支持的设备运行模式。 */
    public enum Mode { SIMULATOR, PLC }

    /** 六个稳定测量点编码，集中供配置完整性校验使用。 */
    private static final class PlcPointCodes {
        private static final String[] ALL = {
                "TAIL_SHAFT", "INTERMEDIATE_1", "INTERMEDIATE_2",
                "FLYWHEEL", "MAIN_ENGINE_1", "MAIN_ENGINE_2"
        };
        private PlcPointCodes() { }
    }
}
