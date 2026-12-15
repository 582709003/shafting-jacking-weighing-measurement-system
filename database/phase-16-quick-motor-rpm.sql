-- 已有方案不推测设备速度，配置前禁止启动快顶和快泄。
SET @quick_rpm_sql = IF(
    EXISTS (SELECT 1 FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'test_config_point'
              AND COLUMN_NAME = 'quick_motor_rpm'),
    'SELECT 1',
    'ALTER TABLE test_config_point ADD COLUMN quick_motor_rpm INT NULL COMMENT ''本通道手动快顶和快泄转速，r/min，空表示未配置'' AFTER motor_rpm'
);
PREPARE quick_rpm_statement FROM @quick_rpm_sql;
EXECUTE quick_rpm_statement;
DEALLOCATE PREPARE quick_rpm_statement;
