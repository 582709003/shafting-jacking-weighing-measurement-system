-- 既有数据库执行一次；新库直接使用 schema.sql。
ALTER TABLE sys_operation_log ADD COLUMN event_key VARCHAR(64) NULL;
ALTER TABLE sys_operation_log ADD COLUMN device_source VARCHAR(16) NULL;
ALTER TABLE sys_operation_log ADD COLUMN point_code VARCHAR(32) NULL;
CREATE UNIQUE INDEX uk_operation_event ON sys_operation_log (event_key);
CREATE INDEX idx_operation_time ON sys_operation_log (operated_at, id);
CREATE INDEX idx_operation_filters ON sys_operation_log (module, result, operated_at);

-- 历史报警动作按原始动作迁入统一查询表；重复执行不产生重复记录。
INSERT INTO sys_operation_log
    (event_key, user_id, module, operation, business_id, result, device_source, detail_json, operated_at)
SELECT CONCAT('ALARM_ACTION_', a.id), a.acted_by, 'ALARM', a.action_type, a.alarm_id,
       CASE WHEN a.action_type = 'RESET_FAILED' THEN 'FAILED'
            WHEN a.action_type = 'RESET_REQUEST' THEN 'UNCONFIRMED' ELSE 'SUCCESS' END,
       'LEGACY', CONCAT('{"legacyAlarmActionId":', a.id, '}'), a.acted_at
FROM alarm_action a
WHERE NOT EXISTS (SELECT 1 FROM sys_operation_log l WHERE l.event_key = CONCAT('ALARM_ACTION_', a.id));
