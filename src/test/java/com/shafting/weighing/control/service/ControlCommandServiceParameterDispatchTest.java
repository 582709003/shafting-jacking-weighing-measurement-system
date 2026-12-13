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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;

/** 控制命令触发参数下发时机测试。 */
class ControlCommandServiceParameterDispatchTest {

    private final ControlStateService stateService = new ControlStateService();
    private final MeasurementTaskService taskService = mock(MeasurementTaskService.class);
    private final DeviceCommandGateway deviceGateway = mock(DeviceCommandGateway.class);
    private final MeasurementPointMapper pointMapper = mock(MeasurementPointMapper.class);
    private final TestConfigPointMapper configPointMapper = mock(TestConfigPointMapper.class);
    private ControlCommandService service;

    @BeforeEach
    void setUp() {
        PlcProperties plcProperties = new PlcProperties();
        plcProperties.setMode(PlcProperties.Mode.PLC);
        MeasurementPoint point = mock(MeasurementPoint.class);
        when(point.getId()).thenReturn(1L);
        when(point.getPointCode()).thenReturn("TAIL_SHAFT");
        when(point.getPointName()).thenReturn("尾轴");
        when(point.getEnabled()).thenReturn(1);
        when(pointMapper.selectOne(any())).thenReturn(point);
        when(configPointMapper.selectOne(any())).thenReturn(configuration());
        AlarmEventMapper alarmEventMapper = mock(AlarmEventMapper.class);
        when(alarmEventMapper.countOpenAlarms()).thenReturn(0);
        OperationAuditService audit = mock(OperationAuditService.class);
        when(audit.capture(any(), any(), any(), any(), any(), any(), any(), anyBoolean(), any()))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(8)).get());
        service = new ControlCommandService(stateService, taskService, mock(DeviceSimulator.class),
                deviceGateway, plcProperties, pointMapper, configPointMapper, alarmEventMapper,
                audit);
    }

    @Test
    void shouldSelectAxisOnlyWithFreshPlcPermission() {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 0, 0, 10);
        allowAll();

        service.execute(command(ControlDto.CommandType.SELECT_AXIS), "operator");

        verify(deviceGateway).selectAxis("TAIL_SHAFT");
        verify(deviceGateway, never()).connectMode(anyString(), any());
        Map<String, Boolean> denied = new java.util.HashMap<>(allAllowed());
        denied.put("allowSelectAxis", false);
        stateService.updatePlcPermissions(denied, Instant.now());
        assertThatThrownBy(() -> service.execute(command(ControlDto.CommandType.SELECT_AXIS), "operator"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("PLC 操作许可");
    }

    @Test
    void shouldRejectPlcCommandBeforeFirstStateFeedback() {
        assertThatThrownBy(() -> service.execute(command(ControlDto.CommandType.MANUAL_CONNECT), "operator"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("尚未同步");
        verify(deviceGateway, never()).connectMode(anyString(), any());
    }

    @Test
    void shouldRejectNewControlCommandDuringPlcEmergencyStop() {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 0, 0, 100);

        assertThatThrownBy(() -> service.execute(command(ControlDto.CommandType.MANUAL_CONNECT), "operator"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("PLC 状态");
        verify(deviceGateway, never()).connectMode(anyString(), any());
    }

    @Test
    void shouldWriteManualTargetOnlyWhenAscending() {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 0, 0, 10);
        allowAll();
        service.execute(command(ControlDto.CommandType.MANUAL_CONNECT), "operator");
        service.execute(command(ControlDto.CommandType.MANUAL_ENABLE), "operator");
        service.execute(command(ControlDto.CommandType.ZERO_DISPLACEMENT), "operator");
        verify(deviceGateway, never()).writeManualTarget(anyString(), any());

        service.execute(command(ControlDto.CommandType.MANUAL_ASCEND), "operator");

        InOrder order = inOrder(deviceGateway);
        order.verify(deviceGateway).writeManualTarget("TAIL_SHAFT", new BigDecimal("0.40"));
        order.verify(deviceGateway).sendAscending("TAIL_SHAFT");
        verify(deviceGateway, never()).writeAutomaticConfiguration(anyString(), any());
    }

    @Test
    void shouldWriteAutomaticControlParametersBeforeStartingTask() {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 0, 0, 10);
        allowAll();
        TaskDto.TaskResponse idle = task("IDLE");
        TaskDto.TaskResponse running = task("RUNNING");
        when(taskService.createAutomaticControlTask(any(), anyString(), anyString(), anyString()))
                .thenReturn(idle);
        when(taskService.command(any(), any())).thenReturn(running);
        service.execute(command(ControlDto.CommandType.AUTO_CONNECT), "operator");
        service.execute(command(ControlDto.CommandType.AUTO_ENABLE), "operator");
        service.execute(command(ControlDto.CommandType.ZERO_DISPLACEMENT), "operator");

        service.execute(command(ControlDto.CommandType.AUTO_TEST_START), "operator");

        InOrder order = inOrder(deviceGateway, taskService);
        ArgumentCaptor<DeviceCommandGateway.AutomaticConfiguration> values =
                ArgumentCaptor.forClass(DeviceCommandGateway.AutomaticConfiguration.class);
        order.verify(deviceGateway).writeAutomaticConfiguration(anyString(), values.capture());
        order.verify(taskService).createAutomaticControlTask(any(), anyString(), anyString(), anyString());
        order.verify(taskService).command(any(), any());
        assertThat(values.getValue()).isEqualTo(new DeviceCommandGateway.AutomaticConfiguration(
                new BigDecimal("0.40"), new BigDecimal("1200"), 20, new BigDecimal("5")));
        verify(deviceGateway, never()).writeManualTarget(anyString(), any());
    }

    @Test
    void shouldRejectDisallowedOrStalePlcPermissionBeforeAnyPulse() {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 0, 0, 10);
        Map<String, Boolean> denied = new java.util.HashMap<>(allAllowed());
        denied.put("allowSelectAxis", false);
        stateService.updatePlcPermissions(denied, Instant.now());
        assertThatThrownBy(() -> service.execute(command(ControlDto.CommandType.MANUAL_CONNECT), "operator"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("PLC 操作许可");
        verify(deviceGateway, never()).connectMode(anyString(), any());

        stateService.updatePlcPermissions(allAllowed(), Instant.now().minusSeconds(10));
        assertThatThrownBy(() -> service.execute(command(ControlDto.CommandType.MANUAL_CONNECT), "operator"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("过期");
        verify(deviceGateway, never()).connectMode(anyString(), any());
    }

    @Test
    void shouldRejectRiseWhenPlcWithdrawsRisePermission() {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 0, 0, 10);
        allowAll();
        service.execute(command(ControlDto.CommandType.MANUAL_CONNECT), "operator");
        service.execute(command(ControlDto.CommandType.MANUAL_ENABLE), "operator");
        service.execute(command(ControlDto.CommandType.ZERO_DISPLACEMENT), "operator");
        Map<String, Boolean> denied = new java.util.HashMap<>(allAllowed());
        denied.put("allowRise", false);
        stateService.updatePlcPermissions(denied, Instant.now());

        assertThatThrownBy(() -> service.execute(command(ControlDto.CommandType.MANUAL_ASCEND), "operator"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("allowRise");
        verify(deviceGateway, never()).writeManualTarget(anyString(), any());
        verify(deviceGateway, never()).sendAscending(anyString());
    }

    @Test
    void shouldAllowStopWithExpiredPermissions() {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 1, 10, 30);
        stateService.updatePlcPermissions(allAllowed(), Instant.now().minusSeconds(10));
        service.execute(command(ControlDto.CommandType.MANUAL_STOP), "operator");
        verify(deviceGateway).sendStop("TAIL_SHAFT");

        stateService.synchronizePlcFeedback("TAIL_SHAFT", 1, 10, 30);
        Map<String, Boolean> denied = new java.util.HashMap<>(allAllowed());
        denied.put("allowStop", false);
        stateService.updatePlcPermissions(denied, Instant.now());
        service.execute(command(ControlDto.CommandType.MANUAL_STOP), "operator");
        org.mockito.Mockito.verify(deviceGateway, org.mockito.Mockito.times(2)).sendStop("TAIL_SHAFT");
    }

    @Test
    void shouldPulseStopBeforeWaitingForSlowOrdinaryCommand() throws Exception {
        stateService.synchronizePlcFeedback("TAIL_SHAFT", 0, 0, 10);
        allowAll();
        service.execute(command(ControlDto.CommandType.MANUAL_CONNECT), "operator");
        service.execute(command(ControlDto.CommandType.MANUAL_ENABLE), "operator");
        service.execute(command(ControlDto.CommandType.ZERO_DISPLACEMENT), "operator");
        CountDownLatch ascending = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            ascending.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(deviceGateway).sendAscending("TAIL_SHAFT");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var ordinary = executor.submit(() -> service.execute(command(ControlDto.CommandType.MANUAL_ASCEND), "operator"));
            assertThat(ascending.await(5, TimeUnit.SECONDS)).isTrue();
            var stop = executor.submit(() -> service.execute(command(ControlDto.CommandType.MANUAL_STOP), "operator"));
            org.mockito.Mockito.verify(deviceGateway, org.mockito.Mockito.timeout(1000)).pulseStop();
            release.countDown();
            ordinary.get(5, TimeUnit.SECONDS);
            stop.get(5, TimeUnit.SECONDS);
        }
        verify(deviceGateway).sendStop("TAIL_SHAFT");
    }

    private void allowAll() {
        stateService.updatePlcPermissions(allAllowed(), Instant.now());
    }

    private Map<String, Boolean> allAllowed() {
        return java.util.Arrays.stream(ControlDto.PlcPermission.values())
                .collect(java.util.stream.Collectors.toMap(ControlDto.PlcPermission::key, permission -> true));
    }

    private ControlDto.CommandRequest command(ControlDto.CommandType type) {
        return new ControlDto.CommandRequest(type.name(), type, "TAIL_SHAFT", null, 1L);
    }

    private TaskDto.TaskResponse task(String state) {
        return new TaskDto.TaskResponse(1L, 2L, "TASK-1", "尾轴自动测试", "TAIL_SHAFT", "尾轴",
                "AUTOMATIC", state, "WAITING");
    }

    private TestConfigPoint configuration() {
        TestConfigPoint config = new TestConfigPoint();
        config.setManualTargetDisplacement(new BigDecimal("0.20")); // 历史值不得覆盖轴系设置的自动目标
        config.setStandardForce(new BigDecimal("100"));
        config.setJackingCoefficient(BigDecimal.ONE);
        config.setMaxDisplacement(new BigDecimal("0.40"));
        config.setMotorRpm(1200);
        config.setPressureIntervalMpa(new BigDecimal("20"));
        config.setHoldSeconds(5);
        return config;
    }
}
