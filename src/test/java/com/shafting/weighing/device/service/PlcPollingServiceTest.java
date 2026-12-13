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
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.eq;

/** PLC 轮询保存稳定采样及完成顺序测试。 */
class PlcPollingServiceTest {

    @Test
    void shouldReportBatchHeaderReadFailureAsCommunicationAlarm() {
        DeviceCommandGateway gateway = mock(DeviceCommandGateway.class);
        AlarmService alarmService = mock(AlarmService.class);
        when(gateway.readFeedback(anyMap())).thenReturn(completedValues());
        when(gateway.readBatchHeader()).thenThrow(new IllegalStateException("PLC 批次头读取超时"));

        new PlcPollingService(properties(), gateway, new ControlStateService(),
                mock(PlcBatchImporter.class), mock(TestRunMapper.class), mock(MeasurementTaskService.class),
                mock(RealtimeStateStore.class), mock(RealtimePublisher.class), alarmService).poll();

        verify(alarmService).updatePlcSignal(eq("PLC_COMMUNICATION"), eq(true), eq("S7-1200"),
                org.mockito.ArgumentMatchers.anyString());
        verify(alarmService, never()).updatePlcSignal(eq("PLC_DATA_PROCESSING"), eq(true),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void shouldReadCompletePermissionSnapshotAndInvalidateOnCommunicationFailure() {
        PlcProperties properties = properties();
        for (ControlDto.PlcPermission permission : ControlDto.PlcPermission.values()) {
            properties.getOperationPermission().put(permission.key(), "address." + permission.key() + ":BOOL");
        }
        Map<String, BigDecimal> values = completedValues();
        for (ControlDto.PlcPermission permission : ControlDto.PlcPermission.values()) {
            values.put("permission." + permission.key(), BigDecimal.ONE);
        }
        Map<String, BigDecimal> incomplete = new LinkedHashMap<>(values);
        incomplete.remove("permission.allowRise");
        DeviceCommandGateway gateway = mock(DeviceCommandGateway.class);
        when(gateway.readFeedback(anyMap())).thenReturn(values).thenReturn(incomplete)
                .thenThrow(new IllegalStateException("通讯中断"));
        when(gateway.readBatchHeader()).thenReturn(new PlcBatchDto.Header("", 0, 0, 0));
        ControlStateService stateService = new ControlStateService();
        RealtimeStateStore stateStore = mock(RealtimeStateStore.class);
        PlcPollingService service = new PlcPollingService(properties, gateway, stateService,
                mock(PlcBatchImporter.class), mock(TestRunMapper.class), mock(MeasurementTaskService.class),
                stateStore, mock(RealtimePublisher.class), mock(AlarmService.class));

        service.poll();
        verify(stateStore, times(6)).savePoint(org.mockito.ArgumentMatchers.any(RealtimeSnapshot.class));
        assertThat(stateService.snapshot().plcPermissionFresh()).isTrue();
        assertThat(stateService.snapshot().operationPermission().get("allowRise")).isTrue();
        service.poll();
        assertThat(stateService.snapshot().plcPermissionFresh()).isFalse();
        service.poll();
        assertThat(stateService.snapshot().plcPermissionFresh()).isFalse();
    }

    @Test
    void shouldImportAllPublishedSamplesBeforeCompletingRunWhenPlcResetsMode() {
        PlcProperties properties = properties();
        DeviceCommandGateway gateway = mock(DeviceCommandGateway.class);
        ControlStateService stateService = activeAutomaticState();
        PlcBatchImporter importer = mock(PlcBatchImporter.class);
        TestRunMapper runMapper = mock(TestRunMapper.class);
        MeasurementTaskService taskService = mock(MeasurementTaskService.class);
        AlarmService alarmService = mock(AlarmService.class);
        TestRun run = run();
        when(gateway.readFeedback(anyMap())).thenReturn(completedValues());
        PlcBatchDto.Header header = new PlcBatchDto.Header("TASK-A", 1, 3, 2);
        PlcBatchDto.Header finalHeader = new PlcBatchDto.Header("TASK-A", 1, 3, 3);
        when(gateway.readBatchHeader()).thenReturn(header, finalHeader);
        when(runMapper.selectById(8L)).thenReturn(run);
        when(taskService.getTask(3L)).thenReturn(task());
        when(importer.importPublished(run, "TASK-A", 1, header, true)).thenReturn(true);
        when(importer.importPublished(run, "TASK-A", 1, finalHeader, true)).thenReturn(true);

        PlcPollingService service = new PlcPollingService(properties, gateway, stateService,
                importer, runMapper, taskService, mock(RealtimeStateStore.class),
                mock(RealtimePublisher.class), alarmService);

        service.poll();

        InOrder order = inOrder(importer, taskService);
        order.verify(importer).importPublished(run, "TASK-A", 1, header, true);
        order.verify(importer).importPublished(run, "TASK-A", 1, finalHeader, true);
        order.verify(taskService).completeFromPlc(8L);
        verify(gateway, times(2)).readBatchHeader();
        assertThat(stateService.channel("TAIL_SHAFT").action()).isEqualTo(ControlDto.ChannelAction.IDLE);
    }

    @Test
    void shouldRecoverSampleImportByPlcTaskNumberAfterServiceRestart() {
        DeviceCommandGateway gateway = mock(DeviceCommandGateway.class);
        PlcBatchImporter importer = mock(PlcBatchImporter.class);
        TestRunMapper runMapper = mock(TestRunMapper.class);
        MeasurementTaskService taskService = mock(MeasurementTaskService.class);
        PlcBatchDto.Header header = new PlcBatchDto.Header("TASK-A", 1, 3, 2);
        TestRun run = run();
        when(gateway.readFeedback(anyMap())).thenReturn(completedValues());
        when(gateway.readBatchHeader()).thenReturn(header);
        when(taskService.findRecoverableByTaskNo("TASK-A")).thenReturn(task());
        when(runMapper.selectById(8L)).thenReturn(run);
        when(importer.importPublished(run, "TASK-A", 1, header, true)).thenReturn(true);
        ControlStateService stateService = new ControlStateService();

        new PlcPollingService(properties(), gateway, stateService, importer, runMapper, taskService,
                mock(RealtimeStateStore.class), mock(RealtimePublisher.class), mock(AlarmService.class)).poll();

        verify(taskService).completeFromPlc(8L);
        assertThat(stateService.channel("TAIL_SHAFT").action()).isEqualTo(ControlDto.ChannelAction.IDLE);
    }

    @Test
    void shouldKeepRunOpenWhenFinalBackfillIsNotYetStable() {
        DeviceCommandGateway gateway = mock(DeviceCommandGateway.class);
        PlcBatchImporter importer = mock(PlcBatchImporter.class);
        TestRunMapper runMapper = mock(TestRunMapper.class);
        MeasurementTaskService taskService = mock(MeasurementTaskService.class);
        PlcBatchDto.Header header = new PlcBatchDto.Header("TASK-A", 1, 3, 2);
        TestRun run = run();
        when(gateway.readFeedback(anyMap())).thenReturn(completedValues());
        when(gateway.readBatchHeader()).thenReturn(header);
        when(runMapper.selectById(8L)).thenReturn(run);
        when(taskService.getTask(3L)).thenReturn(task());
        when(importer.importPublished(run, "TASK-A", 1, header, true)).thenReturn(true, false);

        new PlcPollingService(properties(), gateway, activeAutomaticState(), importer, runMapper, taskService,
                mock(RealtimeStateStore.class), mock(RealtimePublisher.class), mock(AlarmService.class)).poll();

        verify(importer, times(2)).importPublished(run, "TASK-A", 1, header, true);
        verify(taskService, never()).completeFromPlc(8L);
    }

    @Test
    void shouldBackfillStoppedCommunicationTaskWithoutRestoringCompletionOrControl() {
        DeviceCommandGateway gateway = mock(DeviceCommandGateway.class);
        PlcBatchImporter importer = mock(PlcBatchImporter.class);
        TestRunMapper runMapper = mock(TestRunMapper.class);
        MeasurementTaskService taskService = mock(MeasurementTaskService.class);
        PlcBatchDto.Header header = new PlcBatchDto.Header("TASK-A", 1, 3, 2);
        TestRun run = run();
        when(gateway.readFeedback(anyMap())).thenReturn(completedValues());
        when(gateway.readBatchHeader()).thenReturn(header);
        when(taskService.findRecoverableByTaskNo("TASK-A")).thenReturn(new TaskDto.TaskResponse(
                3L, 8L, "TASK-A", "尾轴自动测试", "TAIL_SHAFT", "尾轴",
                "AUTOMATIC", "STOPPED", "STOPPED"));
        when(runMapper.selectById(8L)).thenReturn(run);
        when(importer.importPublished(run, "TASK-A", 1, header, true)).thenReturn(true);
        ControlStateService stateService = new ControlStateService();

        new PlcPollingService(properties(), gateway, stateService, importer, runMapper, taskService,
                mock(RealtimeStateStore.class), mock(RealtimePublisher.class), mock(AlarmService.class)).poll();

        verify(importer, times(2)).importPublished(run, "TASK-A", 1, header, true);
        verify(taskService, never()).completeFromPlc(8L);
        assertThat(stateService.channel("TAIL_SHAFT").action()).isEqualTo(ControlDto.ChannelAction.IDLE);
    }

    private TaskDto.TaskResponse task() {
        return new TaskDto.TaskResponse(3L, 8L, "TASK-A", "尾轴自动测试", "TAIL_SHAFT", "尾轴",
                "AUTOMATIC", "RUNNING", "LIFTING");
    }

    private PlcProperties properties() {
        PlcProperties properties = new PlcProperties();
        properties.setMode(PlcProperties.Mode.PLC);
        properties.setFeedbackSelectedChannel("selected");
        properties.setFeedbackMode("mode");
        properties.setFeedbackAction("action");
        properties.setFeedbackRunState("runState");
        properties.setFeedbackProcessStage("stage");
        properties.setFeedbackFaultCode("fault");
        return properties;
    }

    private ControlStateService activeAutomaticState() {
        ControlStateService stateService = new ControlStateService();
        stateService.connectMode("TAIL_SHAFT", ControlDto.ControlMode.AUTO);
        stateService.markZeroed("TAIL_SHAFT");
        stateService.startAutomatic("TAIL_SHAFT");
        stateService.beginAction("TAIL_SHAFT", ControlDto.ChannelAction.AUTO_TEST, null, true);
        stateService.attachRun("TAIL_SHAFT", 8L);
        return stateService;
    }

    private TestRun run() {
        TestRun run = mock(TestRun.class);
        when(run.getId()).thenReturn(8L);
        when(run.getTaskId()).thenReturn(3L);
        when(run.getPointId()).thenReturn(1L);
        return run;
    }

    private Map<String, BigDecimal> completedValues() {
        Map<String, BigDecimal> values = new LinkedHashMap<>();
        values.put("selectedChannel", BigDecimal.ZERO);
        values.put("mode", BigDecimal.ZERO);
        values.put("action", BigDecimal.ZERO);
        values.put("runState", BigDecimal.valueOf(80));
        values.put("processStage", BigDecimal.valueOf(5));
        values.put("faultCode", BigDecimal.ZERO);
        for (String pointCode : PlcPointCatalog.pointCodes()) {
            values.put(pointCode + ".displacement", BigDecimal.ZERO);
            values.put(pointCode + ".force", BigDecimal.ZERO);
            values.put(pointCode + ".motorRpm", BigDecimal.ZERO);
        }
        for (PlcAlarmCatalog.AlarmTag tag : PlcAlarmCatalog.tags()) {
            values.put("alarm." + tag.code(), BigDecimal.ZERO);
        }
        return values;
    }
}
