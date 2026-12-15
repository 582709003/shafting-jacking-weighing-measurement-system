CREATE TABLE IF NOT EXISTS sys_user (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '用户主键',
    username VARCHAR(64) NOT NULL COMMENT '登录用户名',
    password_hash VARCHAR(100) NOT NULL COMMENT '登录密码哈希值',
    display_name VARCHAR(64) NOT NULL COMMENT '用户显示名称',
    status TINYINT NOT NULL DEFAULT 1 COMMENT '账号状态：1启用，0停用',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    version INT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0未删除，1已删除',
    CONSTRAINT uk_sys_user_username UNIQUE (username)
);

CREATE TABLE IF NOT EXISTS sys_role (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '角色主键',
    role_code VARCHAR(32) NOT NULL COMMENT '角色编码',
    role_name VARCHAR(64) NOT NULL COMMENT '角色显示名称',
    CONSTRAINT uk_sys_role_code UNIQUE (role_code)
);

CREATE TABLE IF NOT EXISTS sys_user_role (
    user_id BIGINT NOT NULL COMMENT '关联用户主键',
    role_id BIGINT NOT NULL COMMENT '关联角色主键',
    PRIMARY KEY (user_id, role_id),
    CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    CONSTRAINT fk_user_role_role FOREIGN KEY (role_id) REFERENCES sys_role (id)
);

CREATE TABLE IF NOT EXISTS measurement_point (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '测量点主键',
    point_code VARCHAR(32) NOT NULL COMMENT '测量点稳定编码',
    point_name VARCHAR(32) NOT NULL COMMENT '页面显示的测量点名称',
    point_type VARCHAR(32) NOT NULL COMMENT '测量点分类：轴系或主机',
    sort_no INT NOT NULL COMMENT '页面显示顺序',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '启用标记：1启用，0停用',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    version INT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0未删除，1已删除',
    CONSTRAINT uk_measurement_point_code UNIQUE (point_code),
    CONSTRAINT uk_measurement_point_sort UNIQUE (sort_no)
);

CREATE TABLE IF NOT EXISTS test_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '参数方案主键',
    config_name VARCHAR(100) NOT NULL COMMENT '参数方案名称',
    config_version INT NOT NULL DEFAULT 1 COMMENT '参数方案业务版本，每次保存递增',
    status VARCHAR(16) NOT NULL COMMENT '参数方案状态，如DRAFT',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    version INT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0未删除，1已删除'
);

CREATE TABLE IF NOT EXISTS test_config_point (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '通道参数主键',
    config_id BIGINT NOT NULL COMMENT '所属参数方案主键',
    point_id BIGINT NOT NULL COMMENT '关联测量点主键',
    standard_force DECIMAL(12, 2) NOT NULL DEFAULT 0 COMMENT '标准顶升力，单位kN，精度0.01',
    total_value DECIMAL(12, 2) NOT NULL DEFAULT 0 COMMENT '通道总值，单位kN，精度0.01；仅记录，不参与计算',
    manual_target_displacement DECIMAL(10, 2) NOT NULL DEFAULT 0 COMMENT '历史手动目标位移，单位mm；当前控制不使用',
    jacking_coefficient DECIMAL(12, 4) NOT NULL DEFAULT 1 COMMENT '拟合截距换算为测量值的顶升系数，精度0.0001',
    max_displacement DECIMAL(10, 2) NOT NULL DEFAULT 0 COMMENT '自动测试目标位移兼安全上限，单位mm，精度0.01',
    motor_rpm INT NOT NULL DEFAULT 0 COMMENT '普通手动动作及自动测试转速，单位r/min',
    quick_motor_rpm INT NULL COMMENT '本通道手动快顶和快泄转速，r/min，空表示未配置',
    pressure_interval_mpa DECIMAL(12, 4) NOT NULL DEFAULT 0 COMMENT '自动顶升压力间隔，单位MPa',
    hold_seconds INT NOT NULL DEFAULT 0 COMMENT '到达目标位移后的保持时间，单位秒',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    version INT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0未删除，1已删除',
    CONSTRAINT uk_config_point UNIQUE (config_id, point_id),
    CONSTRAINT fk_config_point_config FOREIGN KEY (config_id) REFERENCES test_config (id),
    CONSTRAINT fk_config_point_point FOREIGN KEY (point_id) REFERENCES measurement_point (id)
);

CREATE TABLE IF NOT EXISTS test_task (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '测量任务主键',
    task_no VARCHAR(40) NOT NULL COMMENT '系统生成的唯一任务编号',
    task_name VARCHAR(100) NOT NULL COMMENT '用户填写的任务名称',
    config_id BIGINT NOT NULL COMMENT '本任务使用的参数方案主键',
    operator_id BIGINT COMMENT '任务操作人主键，空表示未记录',
    task_status VARCHAR(16) NOT NULL COMMENT '任务状态，如RUNNING、COMPLETED或STOPPED',
    started_at TIMESTAMP(3) COMMENT '任务开始时间，未开始时为空',
    completed_at TIMESTAMP(3) COMMENT '任务结束时间，未结束时为空',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    version INT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0未删除，1已删除',
    CONSTRAINT uk_test_task_no UNIQUE (task_no),
    CONSTRAINT fk_task_config FOREIGN KEY (config_id) REFERENCES test_config (id),
    CONSTRAINT fk_task_operator FOREIGN KEY (operator_id) REFERENCES sys_user (id)
);

CREATE TABLE IF NOT EXISTS test_run (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '测量运行主键',
    task_id BIGINT NOT NULL COMMENT '所属测量任务主键',
    point_id BIGINT NOT NULL COMMENT '本次运行的测量点主键',
    run_no VARCHAR(48) NOT NULL COMMENT '系统生成的唯一运行编号',
    mode VARCHAR(16) NOT NULL COMMENT '运行模式：SIMULATED、MANUAL或AUTOMATIC',
    state VARCHAR(16) NOT NULL COMMENT '运行状态，如IDLE、RUNNING、PAUSED、COMPLETED或STOPPED',
    process_stage VARCHAR(24) NOT NULL DEFAULT 'WAITING' COMMENT '自动流程阶段，如PRECHECK、LIFTING、HOLDING或LOWERING',
    started_at TIMESTAMP(3) COMMENT '运行开始时间，未开始时为空',
    ended_at TIMESTAMP(3) COMMENT '运行结束时间，未结束时为空',
    fault_code VARCHAR(64) COMMENT '故障或停止原因编码，正常运行时为空',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    version INT NOT NULL DEFAULT 1 COMMENT '乐观锁版本号',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0未删除，1已删除',
    CONSTRAINT uk_test_run_no UNIQUE (run_no),
    CONSTRAINT fk_run_task FOREIGN KEY (task_id) REFERENCES test_task (id),
    CONSTRAINT fk_run_point FOREIGN KEY (point_id) REFERENCES measurement_point (id)
);

CREATE TABLE IF NOT EXISTS device_command (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '设备命令主键',
    command_no VARCHAR(64) NOT NULL COMMENT '唯一命令编号，用于幂等控制',
    run_id BIGINT NOT NULL COMMENT '命令所属运行主键',
    command_type VARCHAR(16) NOT NULL COMMENT '命令类型，如START、PAUSE、RESUME或STOP',
    payload_json TEXT COMMENT '命令附加参数的JSON内容，空表示无附加参数',
    status VARCHAR(16) NOT NULL COMMENT '命令执行状态',
    sent_at TIMESTAMP(3) NOT NULL COMMENT '命令发送时间',
    acked_at TIMESTAMP(3) COMMENT '命令确认时间，未确认时为空',
    CONSTRAINT uk_device_command_no UNIQUE (command_no),
    CONSTRAINT fk_command_run FOREIGN KEY (run_id) REFERENCES test_run (id)
);

CREATE TABLE IF NOT EXISTS measurement_sample (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '测量样本主键',
    run_id BIGINT NOT NULL COMMENT '样本所属运行主键',
    point_id BIGINT NOT NULL COMMENT '样本所属测量点主键',
    stage VARCHAR(24) NOT NULL COMMENT '采样阶段：LIFTING上升或LOWERING下降',
    sequence_no BIGINT NOT NULL COMMENT '运行内唯一的样本序号',
    captured_at TIMESTAMP(3) NOT NULL COMMENT '样本采集时间',
    force_kn DECIMAL(12, 1) NOT NULL COMMENT '顶升力，单位kN，精度0.1',
    displacement_mm DECIMAL(10, 2) NOT NULL COMMENT '位移，单位mm，精度0.01',
    raw_payload_json TEXT COMMENT '设备原始数据的JSON内容，空表示未记录',
    valid TINYINT NOT NULL DEFAULT 1 COMMENT '样本有效标记：1有效，0无效',
    CONSTRAINT uk_sample_sequence UNIQUE (run_id, sequence_no),
    CONSTRAINT fk_sample_run FOREIGN KEY (run_id) REFERENCES test_run (id),
    CONSTRAINT fk_sample_point FOREIGN KEY (point_id) REFERENCES measurement_point (id)
);

CREATE TABLE IF NOT EXISTS curve_fit_revision (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '曲线拟合修订主键',
    run_id BIGINT NOT NULL COMMENT '所属测量运行主键',
    revision_no INT NOT NULL COMMENT '运行内递增的拟合修订号',
    source VARCHAR(16) NOT NULL COMMENT '拟合来源：AUTO自动拟合或MANUAL人工调整',
    lifting_x1 DECIMAL(12, 2) NOT NULL COMMENT '上升拟合线起点顶升力，单位kN',
    lifting_y1 DECIMAL(10, 2) NOT NULL COMMENT '上升拟合线起点位移，单位mm',
    lifting_x2 DECIMAL(12, 2) NOT NULL COMMENT '上升拟合线终点顶升力，单位kN',
    lifting_y2 DECIMAL(10, 2) NOT NULL COMMENT '上升拟合线终点位移，单位mm',
    lowering_x1 DECIMAL(12, 2) NOT NULL COMMENT '下降拟合线起点顶升力，单位kN',
    lowering_y1 DECIMAL(10, 2) NOT NULL COMMENT '下降拟合线起点位移，单位mm',
    lowering_x2 DECIMAL(12, 2) NOT NULL COMMENT '下降拟合线终点顶升力，单位kN',
    lowering_y2 DECIMAL(10, 2) NOT NULL COMMENT '下降拟合线终点位移，单位mm',
    lifting_intercept DECIMAL(12, 2) NOT NULL COMMENT '上升拟合线与力轴的截距，单位kN',
    lowering_intercept DECIMAL(12, 2) NOT NULL COMMENT '下降拟合线与力轴的截距，单位kN',
    mean_intercept DECIMAL(12, 2) NOT NULL COMMENT '上升和下降截距的平均值，单位kN',
    created_by BIGINT COMMENT '人工调整用户主键；自动拟合时为空',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '修订创建时间',
    CONSTRAINT uk_curve_revision UNIQUE (run_id, revision_no),
    CONSTRAINT fk_curve_run FOREIGN KEY (run_id) REFERENCES test_run (id),
    CONSTRAINT fk_curve_user FOREIGN KEY (created_by) REFERENCES sys_user (id)
);

CREATE TABLE IF NOT EXISTS measurement_result (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '测量结果主键',
    run_id BIGINT NOT NULL COMMENT '结果所属运行主键',
    standard_force_kn DECIMAL(12, 2) NOT NULL COMMENT '参数方案的标准顶升力，单位kN',
    measured_force_kn DECIMAL(12, 2) NOT NULL COMMENT '截距平均值乘顶升系数得到的测量值，单位kN',
    deviation_kn DECIMAL(12, 2) NOT NULL COMMENT '测量值减标准值的偏差，单位kN',
    deviation_rate DECIMAL(12, 4) COMMENT '偏差占标准值的百分比；标准值为0时为空',
    adjustment_coefficient DECIMAL(12, 4) COMMENT '本次测量调整系数；未设置时为空',
    adjustment_amount_mm DECIMAL(10, 2) COMMENT '调整量，单位mm；公式未确认时为空',
    revision_no INT NOT NULL COMMENT '结果对应的曲线拟合修订号',
    result_status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' COMMENT '结果状态：DRAFT待保存，SAVED已保存',
    saved_by BIGINT COMMENT '保存确认用户主键；待保存时为空',
    saved_at TIMESTAMP(3) COMMENT '保存确认时间；待保存时为空',
    deleted TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记：0未删除，1已删除',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    CONSTRAINT uk_result_run UNIQUE (run_id),
    CONSTRAINT fk_result_run FOREIGN KEY (run_id) REFERENCES test_run (id),
    CONSTRAINT fk_result_saved_by FOREIGN KEY (saved_by) REFERENCES sys_user (id)
);

CREATE TABLE IF NOT EXISTS alarm_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '报警事件主键',
    alarm_code VARCHAR(64) NOT NULL COMMENT '报警类型编码',
    alarm_level VARCHAR(16) NOT NULL COMMENT '报警级别',
    source_name VARCHAR(100) NOT NULL COMMENT '报警来源名称',
    message VARCHAR(255) NOT NULL COMMENT '报警说明',
    status VARCHAR(24) NOT NULL COMMENT '报警状态：ACTIVE、ACKNOWLEDGED、RECOVERED或CLOSED',
    deduplication_key VARCHAR(64) COMMENT '未关闭报警的去重键；不参与去重时为空',
    occurred_at TIMESTAMP(3) NOT NULL COMMENT '报警发生时间',
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    CONSTRAINT uk_alarm_open_deduplication UNIQUE (deduplication_key)
);

CREATE TABLE IF NOT EXISTS alarm_action (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '报警处理记录主键',
    alarm_id BIGINT NOT NULL COMMENT '所属报警事件主键',
    action_type VARCHAR(24) NOT NULL COMMENT '处理动作类型，如标记、恢复或关闭',
    from_status VARCHAR(24) NOT NULL COMMENT '处理前的报警状态',
    to_status VARCHAR(24) NOT NULL COMMENT '处理后的报警状态',
    remark VARCHAR(255) COMMENT '处理说明，未填写时为空',
    acted_by BIGINT COMMENT '处理人主键；系统处理时为空',
    acted_at TIMESTAMP(3) NOT NULL COMMENT '处理发生时间',
    CONSTRAINT fk_alarm_action_event FOREIGN KEY (alarm_id) REFERENCES alarm_event (id),
    CONSTRAINT fk_alarm_action_user FOREIGN KEY (acted_by) REFERENCES sys_user (id)
);

CREATE TABLE IF NOT EXISTS sys_operation_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '操作日志主键',
    event_key VARCHAR(64) UNIQUE COMMENT '唯一审计事件号，用于补偿回灌去重；旧日志可为空',
    user_id BIGINT COMMENT '操作用户主键，系统操作时为空',
    module VARCHAR(32) NOT NULL COMMENT '操作所属功能模块',
    operation VARCHAR(64) NOT NULL COMMENT '执行的操作名称',
    business_id BIGINT COMMENT '关联业务记录主键，无关联时为空',
    device_source VARCHAR(16) COMMENT '设备来源，如PLC或SIMULATOR；不涉及设备时为空',
    point_code VARCHAR(32) COMMENT '关联测量点编码，无通道时为空',
    result VARCHAR(16) NOT NULL COMMENT '操作结果状态',
    detail_json TEXT COMMENT '操作步骤与结果详情的JSON内容，空表示未记录',
    operated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '操作发生时间',
    CONSTRAINT fk_operation_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    INDEX idx_operation_time (operated_at, id),
    INDEX idx_operation_filters (module, result, operated_at)
);

