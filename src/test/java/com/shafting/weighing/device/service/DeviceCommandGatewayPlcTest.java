package com.shafting.weighing.device.service;

import com.shafting.weighing.control.dto.ControlDto;
import com.shafting.weighing.device.config.PlcProperties;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

/** PLC 模式命令顺序测试。 */
class DeviceCommandGatewayPlcTest {

    @Test
    void shouldSelectAxisAndAwaitCurrentChannelWithoutChangingMode() {
        PlcProperties properties = plcProperties();
        S7PlcClient client = mock(S7PlcClient.class);

        new DeviceCommandGateway(properties, client).selectAxis("INTERMEDIATE_1");

        InOrder order = inOrder(client);
        order.verify(client).pulse("%DB100.DBX2.2:BOOL");
        order.verify(client).awaitInt("%DB101.DBW0:INT", 3, properties.getFeedbackTimeoutMs());
        verifyNoMoreInteractions(client);
    }

    @Test
    void shouldSendUnconfirmedStopPulseWithoutWaitingForOrdinaryFeedback() {
        S7PlcClient client = mock(S7PlcClient.class);
        new DeviceCommandGateway(plcProperties(), client).pulseStop();
        verify(client).pulse("%DB100.DBX0.4:BOOL");
        verifyNoMoreInteractions(client);
    }

    @Test
    void shouldSelectChannelBeforeConnectingManualMode() {
        PlcProperties properties = plcProperties();
        S7PlcClient client = mock(S7PlcClient.class);
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        gateway.connectMode("INTERMEDIATE_1", ControlDto.ControlMode.MANUAL);

        InOrder order = inOrder(client);
        order.verify(client).pulse("%DB100.DBX2.2:BOOL");
        order.verify(client).awaitInt("%DB101.DBW0:INT", 3, properties.getFeedbackTimeoutMs());
        order.verify(client).pulse("%DB100.DBX0.0:BOOL");
        order.verify(client).awaitInt("%DB101.DBW2:INT", 1, properties.getFeedbackTimeoutMs());
        verify(client, never()).writeValues(anyMap());
        verify(client, never()).readValues(anyMap());
    }

    @Test
    void shouldDisconnectModeWithoutSelectingChannelAgain() {
        PlcProperties properties = plcProperties();
        S7PlcClient client = mock(S7PlcClient.class);
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        gateway.disconnectMode(ControlDto.ControlMode.AUTO);

        InOrder order = inOrder(client);
        order.verify(client).pulse("%DB100.DBX0.1:BOOL");
        order.verify(client).awaitInt("%DB101.DBW2:INT", 0, properties.getFeedbackTimeoutMs());
    }

    @Test
    void shouldConfirmCommandsWithNewGlobalStateCodes() {
        PlcProperties properties = plcProperties();
        properties.setFeedbackRunState("run-state");
        properties.setFeedbackAction("action");
        S7PlcClient client = mock(S7PlcClient.class);
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        gateway.sendManualStart("TAIL_SHAFT");
        gateway.sendAutomaticStart("TAIL_SHAFT");
        gateway.sendAscending("TAIL_SHAFT");
        gateway.sendPause("TAIL_SHAFT");
        gateway.sendResume("TAIL_SHAFT");
        gateway.sendStop("TAIL_SHAFT");

        verify(client, times(2)).pulse("%DB100.DBX0.3:BOOL");
        InOrder order = inOrder(client);
        order.verify(client).awaitInt("action", 0, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("run-state", 25, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("action", 0, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("run-state", 25, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("action", 10, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("run-state", 30, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("run-state", 50, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("run-state", 30, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("run-state", 70, properties.getFeedbackTimeoutMs());
    }

    @Test
    void shouldConfirmRemainingTaskTypeCodes() {
        PlcProperties properties = plcProperties();
        properties.setFeedbackRunState("run-state");
        properties.setFeedbackAction("task-type");
        S7PlcClient client = mock(S7PlcClient.class);
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        gateway.sendDescending("TAIL_SHAFT");
        gateway.sendQuickRelease("TAIL_SHAFT");
        gateway.sendAutomaticQuickRelease("TAIL_SHAFT");
        gateway.sendStop("TAIL_SHAFT");

        verify(client).awaitInt("task-type", 20, properties.getFeedbackTimeoutMs());
        verify(client).awaitInt("task-type", 30, properties.getFeedbackTimeoutMs());
        verify(client).awaitInt("task-type", 50, properties.getFeedbackTimeoutMs());
        verify(client).awaitInt("task-type", 0, properties.getFeedbackTimeoutMs());
    }

    @Test
    void shouldNotSendModeCommandWhenChannelConfirmationTimesOut() {
        PlcProperties properties = plcProperties();
        S7PlcClient client = mock(S7PlcClient.class);
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.GATEWAY_TIMEOUT,
                "PLC 通道确认超时"))
                .when(client).awaitInt("%DB101.DBW0:INT", 3, properties.getFeedbackTimeoutMs());
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        assertThatThrownBy(() -> gateway.connectMode("INTERMEDIATE_1", ControlDto.ControlMode.MANUAL))
                .isInstanceOf(ResponseStatusException.class);

        verify(client, never()).pulse("%DB100.DBX0.0:BOOL");
    }

    @Test
    void shouldRejectAutomaticConfigurationWhenReadBackDiffers() {
        PlcProperties properties = plcProperties();
        S7PlcClient client = mock(S7PlcClient.class);
        when(client.readValues(anyMap())).thenReturn(Map.of(
                "%DB100.DBD256:REAL", new BigDecimal("0.99"),
                "%DB100.DBD260:REAL", new BigDecimal("1200"),
                "%DB100.DBW264:INT", new BigDecimal("20"),
                "%DB100.DBD266:REAL", new BigDecimal("5")));
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        assertThatThrownBy(() -> gateway.writeAutomaticConfiguration(
                "INTERMEDIATE_1", automaticConfiguration()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("PLC 参数回读不一致");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldWriteAndReadBackOnlyAutomaticControlFields() {
        PlcProperties properties = plcProperties();
        S7PlcClient client = mock(S7PlcClient.class);
        Map<String, BigDecimal> readBack = Map.of(
                "%DB100.DBD204:REAL", new BigDecimal("0.40"),
                "%DB100.DBD208:REAL", new BigDecimal("1200"),
                "%DB100.DBW212:INT", new BigDecimal("20"),
                "%DB100.DBD214:REAL", new BigDecimal("5"));
        when(client.readValues(anyMap())).thenReturn(readBack);
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        gateway.writeAutomaticConfiguration("TAIL_SHAFT", automaticConfiguration());

        ArgumentCaptor<Map<String, Object>> writes = ArgumentCaptor.forClass(Map.class);
        verify(client).writeValues(writes.capture());
        assertThat(writes.getValue()).hasSize(4)
                .containsEntry("%DB100.DBW212:INT", 20)
                .doesNotContainKeys("%DB100.DBD196:REAL", "%DB100.DBD200:REAL");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldReuseExistingLiftDistanceForManualTarget() {
        PlcProperties properties = plcProperties();
        S7PlcClient client = mock(S7PlcClient.class);
        when(client.readValues(anyMap())).thenReturn(
                Map.of("%DB100.DBD204:REAL", new BigDecimal("0.25")));
        DeviceCommandGateway gateway = new DeviceCommandGateway(properties, client);

        gateway.writeManualTarget("TAIL_SHAFT", new BigDecimal("0.25"));

        ArgumentCaptor<Map<String, Object>> writes = ArgumentCaptor.forClass(Map.class);
        verify(client).writeValues(writes.capture());
        assertThat(writes.getValue()).containsExactly(
                Map.entry("%DB100.DBD204:REAL", 0.25F));
    }

    @Test
    void shouldBindTaskNumberBeforeAutomaticTestPulse() {
        PlcProperties properties = plcProperties();
        properties.setTaskNoRequest("request-task");
        properties.setTaskNoFeedback("batch-task");
        properties.setBatchChannel("batch-channel");
        properties.setUpValidCount("up-count");
        properties.setDownValidCount("down-count");
        properties.setFeedbackRunState("run-state");
        properties.setFeedbackAction("action");
        S7PlcClient client = mock(S7PlcClient.class);
        when(client.readObjects(anyMap())).thenReturn(Map.of("taskNo", "TASK-A"),
                Map.of("taskNo", "TASK-A", "channel", 1, "upCount", 0, "downCount", 0));

        new DeviceCommandGateway(properties, client).sendAutomaticTest("TAIL_SHAFT", "TASK-A");

        InOrder order = inOrder(client);
        order.verify(client).writeValues(Map.of("request-task", "TASK-A"));
        order.verify(client).readObjects(anyMap());
        order.verify(client).pulse("%DB100.DBX1.0:BOOL");
        order.verify(client).awaitInt("run-state", 30, properties.getFeedbackTimeoutMs());
        order.verify(client).awaitInt("action", 40, properties.getFeedbackTimeoutMs());
        order.verify(client).readObjects(anyMap());
    }

    @Test
    void shouldRejectAutomaticTestWhenTaskNumberReadBackDiffers() {
        PlcProperties properties = plcProperties();
        properties.setTaskNoRequest("request-task");
        S7PlcClient client = mock(S7PlcClient.class);
        when(client.readObjects(anyMap())).thenReturn(Map.of("taskNo", "OLD-TASK"));

        assertThatThrownBy(() -> new DeviceCommandGateway(properties, client)
                .sendAutomaticTest("TAIL_SHAFT", "TASK-A"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("任务编号");
        verify(client, never()).pulse("%DB100.DBX1.0:BOOL");
    }

    @Test
    void shouldClearOldAcknowledgementBeforePublishingNewTaskAndSequence() {
        PlcProperties properties = plcProperties();
        properties.setTaskNoFeedback("batch-task");
        properties.setBatchChannel("batch-channel");
        properties.setUpValidCount("up-count");
        properties.setDownValidCount("down-count");
        properties.setAckTaskNo("ack-task");
        properties.setAckSequence("ack-sequence");
        S7PlcClient client = mock(S7PlcClient.class);
        when(client.readObjects(anyMap())).thenReturn(
                Map.of("taskNo", "TASK-A", "channel", 1, "upCount", 3, "downCount", 2),
                Map.of("taskNo", "TASK-A", "sequence", 5));

        new DeviceCommandGateway(properties, client).ackBatch("TASK-A", 5);

        InOrder order = inOrder(client);
        order.verify(client).readObjects(anyMap());
        order.verify(client).writeValues(Map.of("ack-sequence", 0));
        order.verify(client).writeValues(Map.of("ack-task", "TASK-A"));
        order.verify(client).writeValues(Map.of("ack-sequence", 5));
        order.verify(client).readObjects(anyMap());
    }

    private PlcProperties plcProperties() {
        PlcProperties properties = new PlcProperties();
        properties.setMode(PlcProperties.Mode.PLC);
        properties.setFeedbackSelectedChannel("%DB101.DBW0:INT");
        properties.setFeedbackMode("%DB101.DBW2:INT");
        return properties;
    }

    private DeviceCommandGateway.AutomaticConfiguration automaticConfiguration() {
        return new DeviceCommandGateway.AutomaticConfiguration(
                new BigDecimal("0.40"), new BigDecimal("1200"), 20, new BigDecimal("5"));
    }
}
