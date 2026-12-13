-- 仅用于演示；运行前须已执行 phase-15-operation-audit.sql。
-- DEMO_ 报警为模拟数据，不代表 PLC 故障；活动及处理中报警会触发平台报警联锁。
-- 每条数据均按固定编码防重，重复执行不会复制演示记录。

INSERT INTO alarm_event (alarm_code, alarm_level, source_name, message, status, occurred_at, updated_at)
SELECT 'DEMO_PRESSURE_HIGH', 'WARNING', '演示数据 / 尾轴', '演示：尾轴压力接近设定上限', 'ACTIVE', CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3)
WHERE NOT EXISTS (SELECT 1 FROM alarm_event WHERE alarm_code = 'DEMO_PRESSURE_HIGH');

INSERT INTO alarm_event (alarm_code, alarm_level, source_name, message, status, occurred_at, updated_at)
SELECT 'DEMO_VALVE_CHECK', 'CRITICAL', '演示数据 / 中轴2', '演示：液压阀动作超时，正在排查', 'ACKNOWLEDGED', CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3)
WHERE NOT EXISTS (SELECT 1 FROM alarm_event WHERE alarm_code = 'DEMO_VALVE_CHECK');

INSERT INTO alarm_event (alarm_code, alarm_level, source_name, message, status, occurred_at, updated_at)
SELECT 'DEMO_SENSOR_RECOVERED', 'WARNING', '演示数据 / 飞轮', '演示：位移传感器信号中断后已恢复', 'CLOSED', CURRENT_TIMESTAMP(3), CURRENT_TIMESTAMP(3)
WHERE NOT EXISTS (SELECT 1 FROM alarm_event WHERE alarm_code = 'DEMO_SENSOR_RECOVERED');

INSERT INTO alarm_action (alarm_id, action_type, from_status, to_status, remark, acted_by, acted_at)
SELECT a.id, 'ACKNOWLEDGE', 'ACTIVE', 'ACKNOWLEDGED', '演示：已标记并安排排查',
       (SELECT id FROM sys_user WHERE username = 'admin' AND deleted = 0 LIMIT 1), CURRENT_TIMESTAMP(3)
FROM alarm_event a WHERE a.alarm_code = 'DEMO_VALVE_CHECK'
  AND NOT EXISTS (SELECT 1 FROM alarm_action x WHERE x.alarm_id = a.id AND x.action_type = 'ACKNOWLEDGE');

INSERT INTO alarm_action (alarm_id, action_type, from_status, to_status, remark, acted_by, acted_at)
SELECT a.id, 'ACKNOWLEDGE', 'ACTIVE', 'ACKNOWLEDGED', '演示：已核对传感器信号',
       (SELECT id FROM sys_user WHERE username = 'admin' AND deleted = 0 LIMIT 1), CURRENT_TIMESTAMP(3)
FROM alarm_event a WHERE a.alarm_code = 'DEMO_SENSOR_RECOVERED'
  AND NOT EXISTS (SELECT 1 FROM alarm_action x WHERE x.alarm_id = a.id AND x.action_type = 'ACKNOWLEDGE');

INSERT INTO alarm_action (alarm_id, action_type, from_status, to_status, remark, acted_by, acted_at)
SELECT a.id, 'CLOSE', 'ACKNOWLEDGED', 'CLOSED', '演示：故障条件已消失',
       (SELECT id FROM sys_user WHERE username = 'admin' AND deleted = 0 LIMIT 1), CURRENT_TIMESTAMP(3)
FROM alarm_event a WHERE a.alarm_code = 'DEMO_SENSOR_RECOVERED'
  AND NOT EXISTS (SELECT 1 FROM alarm_action x WHERE x.alarm_id = a.id AND x.action_type = 'CLOSE');

INSERT INTO sys_operation_log
    (event_key, user_id, module, operation, business_id, device_source, point_code, result, detail_json)
SELECT 'DEMO_OP_MANUAL_ENABLE',
       (SELECT id FROM sys_user WHERE username = 'operator' AND deleted = 0 LIMIT 1),
       'CONTROL', 'MANUAL_ENABLE', NULL, 'SIMULATOR', 'TAIL_SHAFT', 'SUCCESS',
       '{"demo":true,"requestId":"DEMO-CMD-001","steps":[{"kind":"SIMULATOR","status":"CONFIRMED","values":{"mode":"MANUAL","runState":25}}]}'
WHERE NOT EXISTS (SELECT 1 FROM sys_operation_log WHERE event_key = 'DEMO_OP_MANUAL_ENABLE');

INSERT INTO sys_operation_log
    (event_key, user_id, module, operation, business_id, device_source, point_code, result, detail_json)
SELECT 'DEMO_OP_MANUAL_ASCEND_REJECTED',
       (SELECT id FROM sys_user WHERE username = 'operator' AND deleted = 0 LIMIT 1),
       'CONTROL', 'MANUAL_ASCEND', NULL, 'SIMULATOR', 'TAIL_SHAFT', 'REJECTED',
       '{"demo":true,"requestId":"DEMO-CMD-002","reason":"演示：当前通道尚未清零，动作未执行","steps":[{"kind":"VALIDATION","status":"REJECTED","values":{"pointCode":"TAIL_SHAFT"}}]}'
WHERE NOT EXISTS (SELECT 1 FROM sys_operation_log WHERE event_key = 'DEMO_OP_MANUAL_ASCEND_REJECTED');

INSERT INTO sys_operation_log
    (event_key, user_id, module, operation, business_id, device_source, point_code, result, detail_json)
SELECT 'DEMO_OP_AUTO_TEST_START',
       (SELECT id FROM sys_user WHERE username = 'admin' AND deleted = 0 LIMIT 1),
       'CONTROL', 'AUTO_TEST_START', NULL, 'SIMULATOR', 'INTERMEDIATE_1', 'SUCCESS',
       '{"demo":true,"requestId":"DEMO-CMD-003","steps":[{"kind":"SIMULATOR","status":"CONFIRMED","values":{"task":"自动测试","pointCode":"INTERMEDIATE_1"}}]}'
WHERE NOT EXISTS (SELECT 1 FROM sys_operation_log WHERE event_key = 'DEMO_OP_AUTO_TEST_START');

INSERT INTO sys_operation_log
    (event_key, user_id, module, operation, business_id, device_source, point_code, result, detail_json)
SELECT 'DEMO_OP_ALARM_CLOSE',
       (SELECT id FROM sys_user WHERE username = 'admin' AND deleted = 0 LIMIT 1),
       'ALARM', 'CLOSE', a.id, 'SIMULATOR', 'FLYWHEEL', 'SUCCESS',
       '{"demo":true,"steps":[{"kind":"SIMULATOR_RESET","status":"CONFIRMED","values":{"alarmCode":"DEMO_SENSOR_RECOVERED"}}]}'
FROM alarm_event a WHERE a.alarm_code = 'DEMO_SENSOR_RECOVERED'
  AND NOT EXISTS (SELECT 1 FROM sys_operation_log WHERE event_key = 'DEMO_OP_ALARM_CLOSE');
