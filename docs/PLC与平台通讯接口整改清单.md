# PLC 与平台通讯接口整改清单

> 适用对象：PLC 程序工程师、平台联调工程师  
> PLC 工程基线：`TIA_V21_Offline_Export_2026-11-23`  
> 平台接口基线：2026-12-03 PLC 批次缓冲区补读
> 通讯方式：Siemens S7（ISO-on-TCP，TCP 102），平台使用 Apache PLC4X 1.0.0

PLC 程序修改的优先级、离线导出证据及双方交付要求见[PLC 控制程序优化需求（平台对接版）](PLC控制程序优化需求-平台对接版.md)。

## 1. 整改结论

PLC 工程师按以下范围修改并回填地址：

- [ ] 保留 DB100 现有控制、通道选择、实时数据和配方字段的绝对地址。
- [ ] 保留 DB12 现有 15 个报警位的绝对地址。
- [ ] 新增或明确一个供平台读取的通讯反馈区：当前通道、模式、任务类型、运行状态、自动阶段、故障码。
- [ ] 新增任务编号锁存/回显、上升和下降有效数量、逐条序号及平台确认点；新批次不得覆盖尚未确认的旧批次。
- [ ] 新增或明确六个独立的通道位移清零 BOOL 命令点。
- [ ] 使所有反馈值保持为当前状态，不得只输出一个扫描周期的脉冲。
- [ ] 确保 DB100 平台参数能进入实际控制逻辑，不能出现平台回读成功但 PLC 仍使用 DB16/HMI 旧值。
- [ ] 手动目标位移复用 DB100 各通道原有“顶升距离”字段，不新增手动目标地址。
- [ ] 自动测量完整时序、安全联锁、稳定点判定和完成判定继续由 PLC 负责。
- [ ] 新增按单条 DB12 报警定向复位的目标 INT 点和脉冲 BOOL 点；不能使用全故障通用复位代替。
- [ ] 增加 13 个只读 `OperationPermission` BOOL 点并回填地址，PLC 在命令执行时再次校验，反馈需持续保持实际许可状态。

所有未确定地址在本清单中留空，由 PLC 工程师分配后回传。平台不得猜测地址。

## 报警定向复位接口（待回填）

| 项目 | 数据类型 | PLC 工程师回填地址 | 验收要求 |
|---|---|---|---|
| `PLC_ALARM_RESET_TARGET` | INT |  | 平台写入 1～15，回读一致 |
| `PLC_ALARM_RESET_PULSE` | BOOL |  | 目标确认后接收 200 ms 脉冲，仅处理指定报警 |

目标 1～15 依次对应 DB12 的 `%DB12.DBX0.0`～`0.7`、`1.0`～`1.6`，与平台 `PlcAlarmCatalog` 顺序一致。复位后平台读取目标报警位，只有该位为 0 才关闭数据库事件；位保持 1、通信中断、地址未回填均保持处理中。现场核对其他报警位不被该命令复位，并测试并发点击只触发一次脉冲。`PLC_COMMUNICATION`、`PLC_DATA_PROCESSING` 无 DB12 定向复位目标，须在对应故障条件恢复后由管理员关闭。

## 操作许可反馈（地址待回填）

| 许可字段 | 数据类型 | 环境变量 | PLC 工程师回填地址 |
|---|---|---|---|
| AllowSelectAxis | BOOL | `PLC_ALLOW_SELECT_AXIS` |  |
| AllowManualMode | BOOL | `PLC_ALLOW_MANUAL_MODE` |  |
| AllowAutoMode | BOOL | `PLC_ALLOW_AUTO_MODE` |  |
| AllowStart | BOOL | `PLC_ALLOW_START` |  |
| AllowStop | BOOL | `PLC_ALLOW_STOP` |  |
| AllowRise | BOOL | `PLC_ALLOW_RISE` |  |
| AllowFall | BOOL | `PLC_ALLOW_FALL` |  |
| AllowManualRelease | BOOL | `PLC_ALLOW_MANUAL_RELEASE` |  |
| AllowAutoTest | BOOL | `PLC_ALLOW_AUTO_TEST` |  |
| AllowPause | BOOL | `PLC_ALLOW_PAUSE` |  |
| AllowResume | BOOL | `PLC_ALLOW_RESUME` |  |
| AllowReset | BOOL | `PLC_ALLOW_RESET` |  |
| AllowZero | BOOL | `PLC_ALLOW_ZERO` |  |

13 项必须同一反馈轮询完整读取，缺地址、读取失败、非 BOOL 值或超过 3 秒均视为许可无效。平台仍校验用户角色、任务数据完整性和重复提交，硬件互锁以 PLC 许可和 PLC 收到命令时的二次校验为准。禁止原因编码待 PLC 工程师定义和回填；不得由平台猜测。

停止命令是安全例外：平台在 `AllowStop=FALSE`、许可失效或普通命令等待应答时仍允许请求停止。竞争场景可能发送先行脉冲及随后确认脉冲，PLC 必须按幂等 STOP 处理，不能把第二次 STOP 解释为重新启动或其他动作。

## 2. 通讯与数据块要求

| 编号 | 整改项 | PLC 工程师操作 | 验收标准 | 状态 |
|---|---|---|---|---|
| P-01 | CPU 与协议 | 确认实际 CPU 型号、IP、rack、slot，开放 ISO-on-TCP（TCP 102） | 平台服务器可以建立 S7 连接 | ☐ |
| P-02 | PUT/GET | 在 CPU 保护设置中启用 `Permit access with PUT/GET communication from remote partner` | PLC4X 可读写指定 DB | ☐ |
| P-03 | 数据块布局 | DB100、DB12 和平台通讯 DB 使用标准、非优化访问 | 绝对地址与本清单一致，下载后不漂移 | ☐ |
| P-04 | 外部访问 | 平台写入点允许外部写；反馈、实时值和报警点允许外部读 | 单点读写测试通过 | ☐ |
| P-05 | 脉冲识别 | DB100 控制点和六个清零点按上升沿处理 | 默认 `TRUE 200 ms → FALSE` 可可靠触发一次且只触发一次 | ☐ |
| P-06 | 反馈保持 | 状态反馈持续保持，直到实际状态发生变化 | 平台 200 ms 轮询不会漏状态 | ☐ |
| P-07 | 故障安全 | 通讯中断不绕过 PLC 急停、限位、压力和互锁保护 | 断网时 PLC 保持现场既有安全策略 | ☐ |

连接参数回填：

| 项目 | PLC 工程师填写 |
|---|---|
| CPU 型号及订货号 |  |
| PLC IP |  |
| rack |  |
| slot |  |
| TIA Portal 版本 | V21 / 其他： |
| 最小可靠命令脉宽 |  ms |
| PLC 正常扫描周期 |  ms |

## 3. DB100 现有控制点：地址保持不变

平台对以下 BOOL 点发送脉冲。PLC 必须将脉冲转为实际命令，并通过第 7 节反馈区返回执行后的状态。

| 命令 | PLC4X 地址 | 业务含义 | PLC 应答 |
|---|---|---|---|
| 手动 | `%DB100.DBX0.0:BOOL` | 接通/断开手动模式 | 模式变为 `1`/`0` |
| 自动 | `%DB100.DBX0.1:BOOL` | 接通/断开自动模式 | 模式变为 `2`/`0` |
| 手动快泄 | `%DB100.DBX0.2:BOOL` | 当前通道按快顶快泄速度泄压 | 任务变为 `30`，`RunState=30` |
| 手动/自动启动 | `%DB100.DBX0.3:BOOL` | 当前模式启动控制，进入准备阶段 | `RunState: 20→25`，任务保持 `0 NONE` |
| 停止 | `%DB100.DBX0.4:BOOL` | 停止当前动作 | `RunState=70`，任务变为 `0` |
| 暂停/继续 | `%DB100.DBX0.5:BOOL` | 运行时切换暂停与继续 | `RunState` 在 `50` 与 `30` 间切换 |
| 上升或快顶 | `%DB100.DBX0.6:BOOL` | 按本次转速上升，到自动目标位移后由 PLC 停止 | 任务变为 `10`，`RunState=30` |
| 下降 | `%DB100.DBX0.7:BOOL` | 当前通道手动下降 | 任务变为 `20`，`RunState=30` |
| 自动测量 | `%DB100.DBX1.0:BOOL` | 启动当前通道完整自动流程 | 任务变为 `40`，`RunState=30` |
| 停用 | `%DB100.DBX1.1:BOOL` | 平台不发送，保留原地址 | 禁止复用为快顶 |

## 4. DB100 通道选择：顺序不得改动

中轴顺序必须按现有 PLC 布局处理：**2 号是中轴2，3 号是中轴1**。

| 通道值 | 通道 | 平台编码 | 选择脉冲地址 |
|---:|---|---|---|
| 1 | 尾轴 | `TAIL_SHAFT` | `%DB100.DBX2.0:BOOL` |
| 2 | 中轴2 | `INTERMEDIATE_2` | `%DB100.DBX2.1:BOOL` |
| 3 | 中轴1 | `INTERMEDIATE_1` | `%DB100.DBX2.2:BOOL` |
| 4 | 飞轮 | `FLYWHEEL` | `%DB100.DBX2.3:BOOL` |
| 5 | 1# | `MAIN_ENGINE_1` | `%DB100.DBX2.4:BOOL` |
| 6 | 2# | `MAIN_ENGINE_2` | `%DB100.DBX2.5:BOOL` |

选择脉冲到达后，PLC 应在 3 秒内更新“当前通道”反馈。真实 PLC 模式点击其他工作页通道 Tab 时发送选择脉冲并等待读回；接通手动或自动模式时再次复核选轴。报警锁定或 `AllowSelectAxis` 不许可时 Tab 不可切换，首次打开页面不会自动发送脉冲。

## 5. DB100 实时数据：地址保持不变

| 通道 | 顶升距离 mm | 顶升压力 MPa | 顶升速度 r/min | 顶升力 kN |
|---|---|---|---|---|
| 尾轴 | `%DB100.DBD4:REAL` | `%DB100.DBD8:REAL` | `%DB100.DBD12:REAL` | `%DB100.DBD16:REAL` |
| 中轴2 | `%DB100.DBD20:REAL` | `%DB100.DBD24:REAL` | `%DB100.DBD28:REAL` | `%DB100.DBD32:REAL` |
| 中轴1 | `%DB100.DBD36:REAL` | `%DB100.DBD40:REAL` | `%DB100.DBD44:REAL` | `%DB100.DBD48:REAL` |
| 飞轮 | `%DB100.DBD52:REAL` | `%DB100.DBD56:REAL` | `%DB100.DBD60:REAL` | `%DB100.DBD64:REAL` |
| 1# | `%DB100.DBD68:REAL` | `%DB100.DBD72:REAL` | `%DB100.DBD76:REAL` | `%DB100.DBD80:REAL` |
| 2# | `%DB100.DBD84:REAL` | `%DB100.DBD88:REAL` | `%DB100.DBD92:REAL` | `%DB100.DBD96:REAL` |

平台当前读取顶升距离、顶升速度和顶升力。顶升压力地址保留，但平台不将其保存为测量采样。实时值要求：

- [ ] 单位与表格一致，不再由平台二次换算。
- [ ] 位移至少能稳定到 `0.01 mm`；顶升力至少能稳定到 `0.1 kN`。
- [ ] 自动稳定点写入历史缓冲区后才增加有效数量；实时值仅供页面显示。

## 6. DB100 配方参数：平台实际写入范围

手动上升、快顶和自动测量均取当前通道的自动目标位移，写入原“顶升距离”字段。上升、下降和自动测量按顶升速度运行，快顶、快泄按快顶快泄速度运行。两种转速复用下表同一通道的“顶升速度”字段。每次动作前平台写入并逐项回读所需参数，PLC 应使用本次设定，禁止沿用上次速度或被 HMI 覆盖。

| 通道 | 顶升距离 mm（手动/自动共用） | 顶升速度 r/min | 压力间隔 MPa | 时间间隔 s |
|---|---|---|---|---|
| 尾轴 | `%DB100.DBD204:REAL` | `%DB100.DBD208:REAL` | `%DB100.DBW212:INT` | `%DB100.DBD214:REAL` |
| 中轴2 | `%DB100.DBD230:REAL` | `%DB100.DBD234:REAL` | `%DB100.DBW238:INT` | `%DB100.DBD240:REAL` |
| 中轴1 | `%DB100.DBD256:REAL` | `%DB100.DBD260:REAL` | `%DB100.DBW264:INT` | `%DB100.DBD266:REAL` |
| 飞轮 | `%DB100.DBD282:REAL` | `%DB100.DBD286:REAL` | `%DB100.DBW290:INT` | `%DB100.DBD292:REAL` |
| 1# | `%DB100.DBD308:REAL` | `%DB100.DBD312:REAL` | `%DB100.DBW316:INT` | `%DB100.DBD318:REAL` |
| 2# | `%DB100.DBD334:REAL` | `%DB100.DBD338:REAL` | `%DB100.DBW342:INT` | `%DB100.DBD344:REAL` |

整改要求：

- [ ] 手动上升与快顶共用 `AllowRise`，均读取当前通道“顶升距离”。PLC 到位自行停止并回显 `RunState=25`、`CurrentAction=0`，不依赖平台轮询或发停止脉冲。
- [ ] 快泄只作用于当前通道，检查 `AllowManualRelease`，验证实际转速和批准的安全限值。
- [ ] 自动流程读取同一“顶升距离”及本表其余三项参数。
- [ ] 压力间隔是 `INT`、单位 MPa，不是力值间隔 kN。
- [ ] 平台写入后立即回读；PLC 不得在回读前被旧 HMI 配方周期性覆盖。
- [ ] 如果实际控制仍读取 DB16 `HMI_Basic`，应保留并验证 `MES_Control(DB100) → HMI_Basic(DB16)` 的同步方向和完整性。
- [ ] 参数值在本次动作结束前保持有效，PLC 内部安全限值仍由 PLC 强制执行。

平台不会下发标准值、总值、顶升系数或调整系数，这些值继续由平台计算或保存。

## 7. 必须新增或明确的平台通讯反馈区

建议集中放入一个独立、标准、非优化的数据块。DB 号和绝对地址由 PLC 工程师分配，回填后平台通过环境变量配置。

| 编号 | 建议符号名 | 方向 | 类型 | PLC4X 绝对地址（工程师填写） | 要求 |
|---|---|---|---|---|---|
| F-01 | `CurrentChannel` | PLC → 平台 | `INT` |  | 0 无选择，1～6 见第 4 节 |
| F-02 | `CurrentMode` | PLC → 平台 | `INT` |  | 0 断开、1 手动、2 自动 |
| F-03 | `CurrentAction`（任务类型） | PLC → 平台 | `INT` |  | 0、10、20、30、40 见第 8 节；复用原反馈点，替换旧 0～6 编码 |
| F-04 | `RunState` | PLC → 平台 | `INT` |  | 单个全局状态，0、10、20、25、30、40、50、60、70、80、90、100 见第 8 节 |
| F-05 | `ProcessStage` | PLC → 平台 | `INT` |  | 0～5 见第 8 节；非自动流程为 0 |
| F-06 | `SampleSequence` | PLC → 平台 | `DINT` |  | 旧单值轮询协议已停用；平台改读下述缓冲区 |
| F-07 | `FaultCode` | PLC → 平台 | `INT` |  | 0 无故障；故障状态必须为非 0 |
| Z-01 | `ZeroTailShaft` | 平台 → PLC | `BOOL` |  | 只清零尾轴位移 |
| Z-02 | `ZeroIntermediate2` | 平台 → PLC | `BOOL` |  | 只清零中轴2位移 |
| Z-03 | `ZeroIntermediate1` | 平台 → PLC | `BOOL` |  | 只清零中轴1位移 |
| Z-04 | `ZeroFlywheel` | 平台 → PLC | `BOOL` |  | 只清零飞轮位移 |
| Z-05 | `ZeroMainEngine1` | 平台 → PLC | `BOOL` |  | 只清零 1# 位移 |
| Z-06 | `ZeroMainEngine2` | 平台 → PLC | `BOOL` |  | 只清零 2# 位移 |

清零要求：

- [ ] 清零命令按上升沿执行，平台负责在约 200 ms 后写回 `FALSE`。
- [ ] 只改变指定通道的位移零偏，不影响其他通道。
- [ ] 清零完成后，对应 DB100 实时“顶升距离”在 3 秒内达到 `0.00 ± 0.01 mm`。
- [ ] 每次手动上升、快顶和自动测量都必须重新清零；平台会在动作开始后消费本次清零状态。

平台环境变量对应关系：

| PLC 字段 | 平台环境变量 |
|---|---|
| `CurrentChannel` | `PLC_FEEDBACK_SELECTED_CHANNEL` |
| `CurrentMode` | `PLC_FEEDBACK_MODE` |
| `CurrentAction` | `PLC_FEEDBACK_ACTION` |
| `RunState` | `PLC_FEEDBACK_RUN_STATE` |
| `ProcessStage` | `PLC_FEEDBACK_PROCESS_STAGE` |
| `FaultCode` | `PLC_FEEDBACK_FAULT_CODE` |
| 六个清零 BOOL | `PLC_ZERO_TAIL_SHAFT` 等六项 |

## 8. 状态枚举：必须完全一致

### 8.1 当前任务类型 `CurrentAction`

| 值 | 任务名称 | 保持规则 |
|---:|---|---|
| 0 | `NONE` / 无任务 | 启动后进入 READY 时仍为 0 |
| 10 | `MANUAL_RISE` / 手动上升或快顶 | 两者共用上升反馈，平台按本次已确认的动作区分 |
| 20 | `MANUAL_FALL` / 手动下降 | 手动下降期间保持 |
| 30 | `MANUAL_RELEASE` / 手动快泄 | 手动快泄期间保持 |
| 40 | `AUTO_TEST` / 自动测试 | 完整自动流程期间保持 |

### 8.2 运行状态 `RunState`

| 值 | 含义 | 说明 |
|---:|---|---|
| 0 | `INIT` | 系统初始化 |
| 10 | `IDLE` | 待机，尚未启动 |
| 20 | `STARTING` | 正在执行启动准备 |
| 25 | `READY` | 已启动，允许申请业务动作 |
| 30 | `RUNNING` | 正在执行具体任务 |
| 40 | `PAUSING` | 正在进入暂停状态 |
| 50 | `PAUSED` | 已暂停 |
| 60 | `STOPPING` | 正在停止 |
| 70 | `STOPPED` | 已停止，启动许可撤销 |
| 80 | `COMPLETED` | 自动业务任务完成；最终样本已公布，须保持到平台补读确认 |
| 90 | `FAULT` | 故障；`FaultCode` 必须非 0 |
| 100 | `EMERGENCY_STOP` | 急停；`FaultCode` 必须非 0 |

该编码替换旧 `RunState 0..4`，仍使用单个全局反馈点；示意图仅当前通道显示状态码和中文状态，其他通道显示“待机”。每个通道另显示任务名称。`CurrentAction` 改为上述任务编码。`20/40/60` 为过渡态，平台等待 `25/50/70` 等确认后才完成相应命令；故障及急停不视为正常完成。

### 8.3 自动阶段 `ProcessStage`

| 值 | 含义 | 平台用途 |
|---:|---|---|
| 0 | 等待 | 未进入自动流程 |
| 1 | 上升 | 页面显示对应通道顶升动画，采样记为上升 |
| 2 | 上升保持 | 稳定点采样记为上升 |
| 3 | 下降 | 采样记为下降 |
| 4 | 下降保持 | 稳定点采样记为下降 |
| 5 | 完成 | 结束状态；平台使用前一阶段判断最终采样方向 |

## 9. 自动测试批次缓冲区与补读协议

完成反馈验收须覆盖末次记录跨轮询发布：平台收到完成态后再次读取批次头并补读，数量仍增加时不结单；PLC 须先发布最终记录和数量再保持完成反馈，直到最终序号得到确认。

地址和 PLC4X 数据类型均由 PLC 工程师回填。六个地址模板中的 `{index}` 代表 `0..100` 数组索引；平台不会推算未确认的 DB 偏移。

| 点位 | 方向/类型 | 平台环境变量 | PLC4X 地址（工程师填写） |
|---|---|---|---|
| `TaskNoRequest` | 平台 → PLC，`STRING` | `PLC_TASK_NO_REQUEST` |  |
| `TaskNoFeedback` | PLC → 平台，`STRING` | `PLC_TASK_NO_FEEDBACK` |  |
| `BatchChannel` | PLC → 平台，`INT` | `PLC_BATCH_CHANNEL` |  |
| `UpValidCount` | PLC → 平台，`INT` | `PLC_UP_VALID_COUNT` |  |
| `DownValidCount` | PLC → 平台，`INT` | `PLC_DOWN_VALID_COUNT` |  |
| `AckTaskNo` | 平台 → PLC，`STRING` | `PLC_ACK_TASK_NO` |  |
| `AckSequence` | 平台 → PLC，`DINT` | `PLC_ACK_SEQUENCE` |  |
| 上升记录序号 | PLC → 平台，`DINT` | `PLC_UP_SEQUENCE_TEMPLATE` |  |
| 上升位移 mm | PLC → 平台，`REAL` | `PLC_UP_DISPLACEMENT_TEMPLATE` |  |
| 上升顶升力 kN | PLC → 平台，`REAL` | `PLC_UP_FORCE_TEMPLATE` |  |
| 下降记录序号 | PLC → 平台，`DINT` | `PLC_DOWN_SEQUENCE_TEMPLATE` |  |
| 下降位移 mm | PLC → 平台，`REAL` | `PLC_DOWN_DISPLACEMENT_TEMPLATE` |  |
| 下降顶升力 kN | PLC → 平台，`REAL` | `PLC_DOWN_FORCE_TEMPLATE` |  |

- [ ] PLC 接收自动测试脉冲时锁存平台任务编号和通道，清空两个有效数量；回显完成后才置 `RunState=30`。平台在脉冲前回读任务编号，脉冲后校验回显、通道及两个数量均为 0。
- [ ] 上升、下降记录分别存放；每条先写序号、位移、顶升力，最后增加对应有效数量。记录序号从 1 连续递增，下降序号接续上升最后一条。已公布的记录不可改写、数量不可回退；下降开始后上升数量不再变化。
- [ ] 任一阶段最多 101 条（索引 `0..100`）；越界置故障，禁止回绕覆盖。最终记录和有效数量发布后才反馈完成。故障时保持非零 `FaultCode`。
- [ ] PLC 仅在本批次进入完成或故障终态、`AckTaskNo` 与当前批次一致、`AckSequence` 已覆盖最终有效记录后准备复用缓冲区；确认后仍保持旧批次内容到下一批任务正式被接受，以支持平台完成反馈后的再次补读。断线重连期间继续保持。确认断电保留策略，现有 DB6 力值数组为 `NonRetain`。
- [ ] 平台发现有效数量跨越多个记录时逐段补读，分段前后检查批次、数量和逐条序号；保存成功后按“确认序号清零 → 确认任务编号 → 新确认序号”的顺序写入。PLC 仅以编号匹配且非零的序号作为有效确认。完成前必须补齐两阶段各至少两条记录。

## 10. DB12 报警位：地址保持不变

| 地址 | 报警含义 |
|---|---|
| `%DB12.DBX0.0:BOOL` | 压力传感器故障 |
| `%DB12.DBX0.1:BOOL` | 压力传感器断线 |
| `%DB12.DBX0.2:BOOL` | 位移传感器故障 |
| `%DB12.DBX0.3:BOOL` | 称重传感器故障 |
| `%DB12.DBX0.4:BOOL` | 位移传感器通讯异常 |
| `%DB12.DBX0.5:BOOL` | 称重传感器通讯异常 |
| `%DB12.DBX0.6:BOOL` | 7-1 电磁换向阀无动作 |
| `%DB12.DBX0.7:BOOL` | 7-2 电磁换向阀无动作 |
| `%DB12.DBX1.0:BOOL` | 7-3 电磁换向阀无动作 |
| `%DB12.DBX1.1:BOOL` | 7-4 电磁换向阀无动作 |
| `%DB12.DBX1.2:BOOL` | 7-5 电磁换向阀无动作 |
| `%DB12.DBX1.3:BOOL` | 7-6 电磁换向阀无动作 |
| `%DB12.DBX1.4:BOOL` | 7-7 电磁换向阀无动作 |
| `%DB12.DBX1.5:BOOL` | 7-8 电磁换向阀无动作 |
| `%DB12.DBX1.6:BOOL` | 油缸无动作 |

报警要求：

- [ ] 报警条件存在时保持 `TRUE`，条件消失时恢复 `FALSE`。
- [ ] PLC 自身先执行硬件安全停机，不能依赖平台轮询完成安全动作。
- [ ] 平台检测到任一报警后会锁定控制；报警关闭后不会自动恢复原模式和动作。

## 11. 命令—反馈联调表

| 编号 | 平台操作 | PLC 输入 | 3 秒内必须满足的反馈/数据 | 状态 |
|---|---|---|---|---|
| T-01 | 接通尾轴手动 | 选择尾轴脉冲，再发手动脉冲 | `CurrentChannel=1`，`CurrentMode=1` | ☐ |
| T-02 | 启动手动控制 | 启动脉冲 | `CurrentAction=0`，`RunState: 20→25` | ☐ |
| T-03 | 尾轴位移清零 | 尾轴清零脉冲 | 尾轴实时位移 `0.00±0.01 mm`，其他通道不变 | ☐ |
| T-04 | 手动上升 | 先写尾轴目标 `%DB100.DBD204` 和普通转速 `%DB100.DBD208` 并回读，再发上升脉冲 | 参数回读一致，`CurrentAction=10`，`RunState=30` | ☐ |
| T-05 | 手动暂停/继续 | 两次暂停脉冲 | `RunState: 30→40→50→30` | ☐ |
| T-06 | 手动下降 | 写回普通速度并回读后发下降脉冲 | `CurrentAction=20`，`RunState=30` | ☐ |
| T-07 | 手动快泄 | 写快顶快泄速度并回读后发当前通道快泄脉冲 | `CurrentAction=30`，`RunState=30` | ☐ |
| T-08 | 停止 | 停止脉冲 | `RunState: 30/50→60→70`，`CurrentAction=0` | ☐ |
| T-09 | 接通中轴2自动 | 选择中轴2脉冲，再发自动脉冲 | `CurrentChannel=2`，`CurrentMode=2` | ☐ |
| T-10 | 启动自动测量 | 先执行自动启动，再写四项参数及新任务编号，回读后发自动测量脉冲 | 批次编号和通道回显一致，两个有效数量为 0，`CurrentAction=40`，`RunState=30` | ☐ |
| T-11 | 自动上升 | PLC 自动流程 | `ProcessStage=1/2`，页面只显示中轴2顶升 | ☐ |
| T-12 | 自动稳定采样 | PLC 连续发布至少 5 条，平台间隔读取 | 位移/力值/逐条序号先稳定，有效数量最后增加；平台从第 1 条补读到第 5 条无漏点 | ☐ |
| T-13 | 自动下降 | PLC 自动流程 | `ProcessStage=3/4`，不显示向上动画 | ☐ |
| T-14 | 自动完成 | PLC 自动流程 | 最终有效数量先发布，随后 `ProcessStage=5`、`RunState=80`；平台补齐并确认后完成任务 | ☐ |
| T-15 | 自动故障或急停 | 人工模拟安全故障 | `RunState=90/100`，`FaultCode>0`，DB12 对应位正确 | ☐ |
| T-16 | 手动快顶 | 清零，写入并核对自动目标位移和快顶快泄速度，复用上升脉冲 | 仅当前通道动作，任务 10、运行 30，PLC 到位自停并回到 25/0。回读不符不发脉冲 | ☐ |
| T-17 | 六通道遍历 | 对每个通道重复选择、清零和参数读写 | 中轴1/中轴2不串通道，六通道地址全部正确 | ☐ |
| T-18 | 分段读时切换批次 | 读取旧批次第 2～5 条期间尝试新任务 | PLC 拒绝覆盖未确认批次；平台不把新批次数据写入旧任务 | ☐ |
| T-19 | 断线与重连补读 | PLC 缓冲区保留，平台断线后恢复 | 同任务编号可补齐遗漏记录；控制许可不自动恢复，已停机任务不自动改为完成 | ☐ |
| T-20 | 启动自动控制 | 自动模式下复用 `%DB100.DBX0.3` 启动脉冲 | `RunState: 20→25`，`CurrentAction=0`；未启动时自动测试被平台拒绝 | ☐ |

## 12. 禁止出现的实现

- 不新增六个“手动目标位移”PLC 地址。
- 不把压力间隔改成力值间隔，也不把单位改成 kN。
- 不改变 DB100 中中轴2和中轴1的通道编号及地址顺序。
- 不让 HMI 周期任务把平台刚写入的 DB100 配方立即覆盖回旧值。
- 不把状态反馈和批次有效数量做成单扫描周期脉冲。
- 不在平台侧替代 PLC 编排自动上升、保持、下降和硬件联锁。
- 不使用优化 DB 的易变偏移作为平台绝对地址。
- 不在平台确认本批次最终样本前清空或覆盖历史缓冲区。

## 13. PLC 工程师交付物

- [ ] 修改后的 TIA Portal V21 工程归档。
- [ ] 最新离线导出文件。
- [ ] 回填完成的本清单，包含全部反馈和清零绝对地址。
- [ ] PLC IP、rack、slot、CPU 型号和订货号。
- [ ] `FaultCode` 数值与故障含义对照表。
- [ ] 位移、压力、称重传感器的量程、单位、精度和标定公式。
- [ ] 命令最小可靠脉宽、PLC 扫描周期和反馈最长响应时间。
- [ ] PLC 急停、限位、超压、阀组和油缸动作联锁验收记录。
- [ ] T-01～T-17 联调结果及异常说明。

## 14. 最终地址回传格式

PLC 工程师完成后，将下列内容原样回传给平台工程师：

```text
PLC_HOST=
PLC_RACK=
PLC_SLOT=

PLC_FEEDBACK_SELECTED_CHANNEL=%DB___.DBW___:INT
PLC_FEEDBACK_MODE=%DB___.DBW___:INT
PLC_FEEDBACK_ACTION=%DB___.DBW___:INT
PLC_FEEDBACK_RUN_STATE=%DB___.DBW___:INT
PLC_FEEDBACK_PROCESS_STAGE=%DB___.DBW___:INT
PLC_FEEDBACK_SAMPLE_SEQUENCE=%DB___.DBD___:DINT
PLC_FEEDBACK_FAULT_CODE=%DB___.DBW___:INT

PLC_ZERO_TAIL_SHAFT=%DB___.DBX__._:BOOL
PLC_ZERO_INTERMEDIATE_2=%DB___.DBX__._:BOOL
PLC_ZERO_INTERMEDIATE_1=%DB___.DBX__._:BOOL
PLC_ZERO_FLYWHEEL=%DB___.DBX__._:BOOL
PLC_ZERO_MAIN_ENGINE_1=%DB___.DBX__._:BOOL
PLC_ZERO_MAIN_ENGINE_2=%DB___.DBX__._:BOOL
```

平台收到完整地址和故障码表后，才能切换 `DEVICE_MODE=PLC` 进行真实设备联调。
