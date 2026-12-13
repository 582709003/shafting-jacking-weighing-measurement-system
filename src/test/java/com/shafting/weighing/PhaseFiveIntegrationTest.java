package com.shafting.weighing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shafting.weighing.alarm.service.AlarmService;
import com.shafting.weighing.alarm.service.AlarmResetService;
import com.shafting.weighing.device.config.PlcProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PhaseFiveIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private AlarmService alarmService;
    @Autowired private PlcProperties plcProperties;
    @MockitoBean private AlarmResetService alarmResetService;

    @Test
    void shouldBindAllPlcPermissionConfigurationKeys() {
        assertThat(plcProperties.getOperationPermission()).containsKeys("allowSelectAxis", "allowRise", "allowReset");
    }

    @Test
    @WithMockUser(username = "operator", roles = "OPERATOR")
    void shouldListRecordsAndExportUtf8Csv() throws Exception {
        long runId = createRun("记录测试");
        setRunModeAndState(runId, "AUTOMATIC", "COMPLETED");
        mockMvc.perform(get("/api/records")
                        .param("page", "1")
                        .param("size", "1")
                        .param("keyword", "记录测试"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records.length()").value(1))
                .andExpect(jsonPath("$.records[0].taskNo").isNotEmpty())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.pageSize").value(1))
                .andExpect(jsonPath("$.total").isNumber())
                .andExpect(jsonPath("$.totalPages").isNumber());
        mockMvc.perform(get("/api/records/export"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("任务编号")));
    }

    @Test
    @WithMockUser(username = "operator", roles = "OPERATOR")
    void shouldOnlyArchiveCompletedOrStoppedAutomaticTests() throws Exception {
        String prefix = "归档筛选" + UUID.randomUUID().toString().substring(0, 8);
        long completed = createRun(prefix + "完成");
        long stopped = createRun(prefix + "停止");
        long simulated = createRun(prefix + "模拟");
        long running = createRun(prefix + "运行");
        long manual = createRun(prefix + "手动");
        setRunModeAndState(completed, "AUTOMATIC", "COMPLETED");
        setRunModeAndState(stopped, "AUTOMATIC", "STOPPED");
        setRunModeAndState(simulated, "SIMULATED", "COMPLETED");
        setRunModeAndState(running, "AUTOMATIC", "RUNNING");
        setRunModeAndState(manual, "MANUAL", "STOPPED");

        mockMvc.perform(get("/api/records").param("keyword", prefix).param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.records[0].taskName").value(prefix + "停止"));
        mockMvc.perform(get("/api/records").param("keyword", prefix).param("size", "1").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.records[0].taskName").value(prefix + "完成"));
        mockMvc.perform(get("/api/records/export"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(prefix + "完成")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(prefix + "停止")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(prefix + "模拟"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(prefix + "运行"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(prefix + "手动"))));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void shouldDeleteStoppedAutomaticRecordWithoutResult() throws Exception {
        String taskName = "停止删除" + UUID.randomUUID().toString().substring(0, 8);
        long runId = createRun(taskName);
        long taskId = jdbcTemplate.queryForObject("SELECT task_id FROM test_run WHERE id = ?", Long.class, runId);
        setRunModeAndState(runId, "AUTOMATIC", "STOPPED");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/records/{taskId}", taskId).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject("SELECT deleted FROM test_task WHERE id=?", Integer.class, taskId))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT deleted FROM test_run WHERE id=?", Integer.class, runId))
                .isEqualTo(1);
        mockMvc.perform(get("/api/records").param("keyword", taskName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void shouldRejectDeletionOutsideArchivedAutomaticRecords() throws Exception {
        long runningRunId = createRun("运行中不可删除");
        long runningTaskId = jdbcTemplate.queryForObject(
                "SELECT task_id FROM test_run WHERE id=?", Long.class, runningRunId);
        setRunModeAndState(runningRunId, "AUTOMATIC", "RUNNING");
        long simulatedRunId = createRun("模拟任务不可删除");
        long simulatedTaskId = jdbcTemplate.queryForObject(
                "SELECT task_id FROM test_run WHERE id=?", Long.class, simulatedRunId);
        setRunModeAndState(simulatedRunId, "SIMULATED", "COMPLETED");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/records/{taskId}", runningTaskId).with(csrf()))
                .andExpect(status().isConflict());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/records/{taskId}", simulatedTaskId).with(csrf()))
                .andExpect(status().isConflict());
        assertThat(jdbcTemplate.queryForObject("SELECT deleted FROM test_task WHERE id=?",
                Integer.class, runningTaskId)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT deleted FROM test_task WHERE id=?",
                Integer.class, simulatedTaskId)).isZero();
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void shouldRequireCsrfForRecordDeletion() throws Exception {
        long runId = createRun("删除校验");
        long taskId = jdbcTemplate.queryForObject("SELECT task_id FROM test_run WHERE id=?", Long.class, runId);
        setRunModeAndState(runId, "AUTOMATIC", "STOPPED");

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/records/{taskId}", taskId))
                .andExpect(status().isForbidden());
        assertThat(jdbcTemplate.queryForObject("SELECT deleted FROM test_task WHERE id=?",
                Integer.class, taskId)).isZero();
    }

    @Test
    @WithMockUser(username = "viewer", roles = "VIEWER")
    void shouldForbidViewerFromChangingAlarmState() throws Exception {
        long alarmId = insertAlarm();
        mockMvc.perform(post("/api/alarms/{id}/acknowledge", alarmId).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/alarms/{id}/close", alarmId).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void shouldMarkThenCloseAlarmWithActionHistory() throws Exception {
        long alarmId = insertAlarm();
        action(alarmId, "acknowledge", "ACKNOWLEDGED");
        action(alarmId, "close", "CLOSED");
        mockMvc.perform(get("/api/alarms/{id}", alarmId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.actions.length()").value(3));
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void shouldMoveActiveAlarmToProcessingBeforeFailedReset() throws Exception {
        String code = "PLC_PRESSURE_SENSOR_FAULT";
        alarmService.activateFromPlc(code, "PLC", "定向复位测试");
        Long id = jdbcTemplate.queryForObject("SELECT id FROM alarm_event WHERE alarm_code = ? AND status = 'ACTIVE' ORDER BY id DESC LIMIT 1",
                Long.class, code);
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.GATEWAY_TIMEOUT, "故障位仍为 1"))
                .when(alarmResetService).reset(code);
        mockMvc.perform(post("/api/alarms/{id}/close", id).with(csrf()))
                .andExpect(status().isGatewayTimeout());
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM alarm_event WHERE id = ?", String.class, id))
                .isEqualTo("ACKNOWLEDGED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM alarm_action WHERE alarm_id = ? AND action_type = 'RESET_FAILED'",
                Integer.class, id)).isEqualTo(1);
        org.mockito.Mockito.reset(alarmResetService);
        action(id, "close", "CLOSED");
    }

    @Test
    @WithMockUser(username = "admin", roles = "ADMIN")
    void shouldCloseSystemAlarmOnlyAfterRecoveryWasObserved() throws Exception {
        String code = "PLC_DATA_PROCESSING";
        alarmService.updatePlcSignal(code, true, "Java 数据处理", "处理故障");
        Long id = jdbcTemplate.queryForObject("SELECT id FROM alarm_event WHERE alarm_code = ? AND status = 'ACTIVE' ORDER BY id DESC LIMIT 1",
                Long.class, code);
        mockMvc.perform(post("/api/alarms/{id}/close", id).with(csrf()))
                .andExpect(status().isConflict());
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM alarm_event WHERE id = ?", String.class, id))
                .isEqualTo("ACKNOWLEDGED");
        alarmService.updatePlcSignal(code, false, "Java 数据处理", "已恢复");
        action(id, "close", "CLOSED");
        org.mockito.Mockito.verifyNoInteractions(alarmResetService);
    }

    @Test
    void shouldSendOnlyOneResetForConcurrentCloseRequests() throws Exception {
        String code = "PLC_VALVE_7_1_NO_ACTION";
        alarmService.activateFromPlc(code, "PLC", "并发复位测试");
        Long id = jdbcTemplate.queryForObject("SELECT id FROM alarm_event WHERE alarm_code = ? AND status = 'ACTIVE' ORDER BY id DESC LIMIT 1",
                Long.class, code);
        CountDownLatch resetting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            resetting.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(alarmResetService).reset(code);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> alarmService.action(id, "close", null, "admin"));
            assertThat(resetting.await(5, TimeUnit.SECONDS)).isTrue();
            var second = executor.submit(() -> alarmService.action(id, "close", null, "admin"));
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).status()).isEqualTo("CLOSED");
            assertThatThrownBy(() -> second.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        }
        org.mockito.Mockito.verify(alarmResetService, org.mockito.Mockito.times(1)).reset(code);
    }

    @Test
    @WithMockUser(username = "operator", roles = "OPERATOR")
    void shouldPageAndFilterAlarmStatusGroups() throws Exception {
        String marker = "分页筛选-" + System.nanoTime();
        insertAlarm("ACTIVE", "ACTIVE_" + marker, "CRITICAL", "尾轴", marker + "活动报警");
        insertAlarm("ACKNOWLEDGED", "ACK_" + marker, "WARNING", "中轴1", marker + "处理中报警");
        insertAlarm("RECOVERED", "RECOVERED_" + marker, "WARNING", "中轴2", marker + "已恢复待关闭");
        insertAlarm("CLOSED", "CLOSED_" + marker, "CRITICAL", "飞轮", marker + "已关闭报警");

        mockMvc.perform(get("/api/alarms")
                        .param("statusGroup", "PROCESSING")
                        .param("keyword", marker)
                        .param("alarmLevel", "WARNING")
                        .param("startTime", "2020-01-01T00:00:00")
                        .param("endTime", "2030-01-01T00:00:00")
                        .param("page", "1")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()").value(1))
                .andExpect(jsonPath("$.events[0].status",
                        org.hamcrest.Matchers.isOneOf("ACKNOWLEDGED", "RECOVERED")))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.pageSize").value(1))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.activeCount").isNumber())
                .andExpect(jsonPath("$.processingCount").isNumber())
                .andExpect(jsonPath("$.closedCount").isNumber());
    }

    @Test
    void shouldDeduplicateOpenPlcAlarmAndAllowNewEventAfterClose() {
        String code = "PLC_PRESSURE_SENSOR_DISCONNECTED";
        alarmService.activateFromPlc(code, "S7-1200", "PLC去重测试");
        alarmService.activateFromPlc(code, "S7-1200", "PLC去重测试");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alarm_event WHERE alarm_code = ?", Integer.class, code)).isEqualTo(1);

        Long alarmId = jdbcTemplate.queryForObject(
                "SELECT id FROM alarm_event WHERE alarm_code = ?", Long.class, code);
        alarmService.action(alarmId, "close", "测试关闭", "admin");
        alarmService.activateFromPlc(code, "S7-1200", "PLC再次报警");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM alarm_event WHERE alarm_code = ?", Integer.class, code)).isEqualTo(2);
    }

    private long createRun(String taskName) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(Map.of(
                "taskName", taskName, "configId", 1, "pointCode", "MAIN_ENGINE_2"));
        String response = mockMvc.perform(post("/api/tasks").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).path("runId").asLong();
    }

    private void setRunModeAndState(long runId, String mode, String state) {
        jdbcTemplate.update("UPDATE test_run SET mode = ?, state = ? WHERE id = ?", mode, state, runId);
    }

    private long insertAlarm() {
        jdbcTemplate.update("""
                INSERT INTO alarm_event
                    (alarm_code, alarm_level, source_name, message, status, occurred_at)
                VALUES ('SIM_CONNECTION', 'WARNING', '设备模拟器', '模拟连接中断', 'ACTIVE', CURRENT_TIMESTAMP)
                """);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM alarm_event", Long.class);
    }

    private void insertAlarm(String status, String code, String level, String source, String message) {
        jdbcTemplate.update("""
                INSERT INTO alarm_event
                    (alarm_code, alarm_level, source_name, message, status, occurred_at)
                VALUES (?, ?, ?, ?, ?, CURRENT_TIMESTAMP)
                """, code, level, source, message, status);
    }

    private void action(long alarmId, String action, String expectedStatus) throws Exception {
        mockMvc.perform(post("/api/alarms/{id}/{action}", alarmId, action).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"remark\":\"集成测试\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(expectedStatus));
    }
}
