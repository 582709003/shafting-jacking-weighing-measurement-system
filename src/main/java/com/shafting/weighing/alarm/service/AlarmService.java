package com.shafting.weighing.alarm.service;

import com.shafting.weighing.audit.service.OperationAuditService;
import com.shafting.weighing.alarm.dto.AlarmDto;
import com.shafting.weighing.alarm.entity.AlarmAction;
import com.shafting.weighing.alarm.entity.AlarmEvent;
import com.shafting.weighing.alarm.mapper.AlarmActionMapper;
import com.shafting.weighing.alarm.mapper.AlarmEventMapper;
import com.shafting.weighing.control.service.ControlCommandService;
import com.shafting.weighing.security.mapper.SysUserMapper;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** PLC及模拟报警查询、定向复位关闭和动作历史保存业务。 */
@Service
public class AlarmService {

    /** 历史恢复动作继续兼容，关闭操作单独执行定向复位。 */
    private static final Map<String, Transition> TRANSITIONS = Map.of(
            "acknowledge", new Transition("ACTIVE", "ACKNOWLEDGED", "ACKNOWLEDGE"),
            "recover", new Transition("ACKNOWLEDGED", "RECOVERED", "RECOVER"));

    private final AlarmEventMapper eventMapper;
    private final AlarmActionMapper actionMapper;
    private final SysUserMapper userMapper;
    private final ControlCommandService controlCommandService;
    private final AlarmPublisher alarmPublisher;
    private final AlarmResetService alarmResetService;
    private final TransactionTemplate transactionTemplate;
    private final OperationAuditService auditService;
    /** 当前仍为 1 的 PLC 报警信号；系统报警关闭和历史恢复需校验实际恢复。 */
    private final Set<String> activePlcSignals = ConcurrentHashMap.newKeySet();
    /** 本次服务启动后实际观察到已恢复的系统报警，防止重启后把未知状态当作恢复。 */
    private final Set<String> clearedSystemSignals = ConcurrentHashMap.newKeySet();

    public AlarmService(AlarmEventMapper eventMapper, AlarmActionMapper actionMapper, SysUserMapper userMapper,
                        ControlCommandService controlCommandService, AlarmPublisher alarmPublisher,
                        AlarmResetService alarmResetService, TransactionTemplate transactionTemplate,
                        OperationAuditService auditService) {
        this.eventMapper = eventMapper;
        this.actionMapper = actionMapper;
        this.userMapper = userMapper;
        this.controlCommandService = controlCommandService;
        this.alarmPublisher = alarmPublisher;
        this.alarmResetService = alarmResetService;
        this.transactionTemplate = transactionTemplate;
        this.auditService = auditService;
    }

    /** 注册新报警实时通知连接，不重放连接前已经存在的报警。 */
    public SseEmitter subscribe() {
        return alarmPublisher.subscribe();
    }

    /**
     * 按活动、处理中或已关闭页签分页筛选报警。
     *
     * @param statusGroup ACTIVE、PROCESSING 或 CLOSED
     * @param keyword 报警编码、来源或内容关键词
     * @param alarmLevel 报警级别，空字符串表示全部
     * @param startTime 报警发生时间下限，可为空
     * @param endTime 报警发生时间上限，可为空
     * @param page 页码，从1开始
     * @param size 每页数量，限制为1～100
     * @return 当前页报警及三个页签总数
     */
    public AlarmDto.PageResponse page(String statusGroup, String keyword, String alarmLevel,
                                      LocalDateTime startTime, LocalDateTime endTime, int page, int size) {
        String normalizedGroup = statusGroup == null ? "ACTIVE" : statusGroup.strip().toUpperCase();
        if (!Set.of("ACTIVE", "PROCESSING", "CLOSED").contains(normalizedGroup)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报警状态页签不正确");
        }
        if (startTime != null && endTime != null && startTime.isAfter(endTime)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "报警开始时间不能晚于结束时间");
        }
        String normalizedKeyword = keyword == null ? "" : keyword.strip();
        String normalizedLevel = alarmLevel == null ? "" : alarmLevel.strip().toUpperCase();
        int pageSize = Math.min(Math.max(size, 1), 100);
        long total = eventMapper.countPage(normalizedGroup, normalizedKeyword, normalizedLevel, startTime, endTime);
        int totalPages = Math.max(1, (int) Math.ceil(total / (double) pageSize));
        int currentPage = Math.min(Math.max(page, 1), totalPages);
        long offset = (long) (currentPage - 1) * pageSize;
        return new AlarmDto.PageResponse(eventMapper.selectPage(normalizedGroup, normalizedKeyword,
                normalizedLevel, startTime, endTime, offset, pageSize), currentPage, pageSize, total, totalPages,
                eventMapper.countByStatus("ACTIVE"),
                eventMapper.countByStatus("ACKNOWLEDGED") + eventMapper.countByStatus("RECOVERED"),
                eventMapper.countByStatus("CLOSED"));
    }

    /** 组合报警当前状态和全部处理动作。 */
    public AlarmDto.DetailResponse detail(Long id) {
        AlarmEvent event = requireEvent(id);
        return new AlarmDto.DetailResponse(event.getId(), event.getAlarmCode(), event.getAlarmLevel(),
                event.getSourceName(), event.getMessage(), event.getStatus(), actionMapper.selectByAlarmId(id));
    }

    /**
     * 标记或关闭一条报警。关闭时先提交处理中状态，再执行现场复位，避免通讯失败回滚状态。
     *
     * @param id 报警主键
     * @param actionName 页面动作名称
     * @param remark 处理备注
     * @param username 操作账号
     * @return 更新后的报警详情
     */
    // ponytail: 当前单实例串行化可防重复复位脉冲；多实例部署时需改为跨实例锁。
    public synchronized AlarmDto.DetailResponse action(Long id, String actionName, String remark, String username) {
        AlarmEvent event = requireEvent(id);
        String source = event.getDeduplicationKey() == null ? "SIMULATOR"
                : Set.of("PLC_COMMUNICATION", "PLC_DATA_PROCESSING").contains(event.getAlarmCode())
                ? "PLATFORM" : "PLC";
        return auditService.capture(username, "ALARM", actionName.toUpperCase(), id, source, null, null,
                false, () -> performAction(event, actionName, remark, username));
    }

    private AlarmDto.DetailResponse performAction(AlarmEvent event, String actionName, String remark,
                                                   String username) {
        if ("close".equals(actionName)) {
            return close(event, remark, username);
        }
        Transition transition = TRANSITIONS.get(actionName);
        if (transition == null || !transition.from().equals(event.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前报警状态不能执行该操作");
        }
        if ("recover".equals(actionName) && activePlcSignals.contains(event.getAlarmCode())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "PLC 报警信号尚未恢复，不能标记恢复");
        }
        recordAction(event, transition.type(), transition.to(), remark, username);
        return detail(event.getId());
    }

    /** 失败时保留已提交的处理中状态，成功确认现场条件后才关闭数据库事件。 */
    private AlarmDto.DetailResponse close(AlarmEvent event, String remark, String username) {
        if (!Set.of("ACTIVE", "ACKNOWLEDGED", "RECOVERED").contains(event.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前报警状态不能执行关闭");
        }
        if ("ACTIVE".equals(event.getStatus())) {
            recordAction(event, "ACKNOWLEDGE", "ACKNOWLEDGED", "直接关闭前自动标记", username);
        }
        recordAction(event, "RESET_REQUEST", event.getStatus(), remark, username);
        try {
            if (event.getDeduplicationKey() != null) {
                if (Set.of("PLC_COMMUNICATION", "PLC_DATA_PROCESSING").contains(event.getAlarmCode())) {
                    if (!clearedSystemSignals.contains(event.getAlarmCode())
                            || activePlcSignals.contains(event.getAlarmCode())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "报警原因尚未恢复，不能关闭");
                    }
                } else {
                    alarmResetService.reset(event.getAlarmCode());
                }
            }
        } catch (RuntimeException exception) {
            String reason = exception instanceof ResponseStatusException statusException
                    ? statusException.getReason() : "报警复位失败";
            recordAction(event, "RESET_FAILED", event.getStatus(), reason, username);
            throw exception;
        }
        // 模拟注入报警没有 PLC 防重键，本地复位直接完成。
        recordAction(event, "CLOSE", "CLOSED", remark, username);
        // 关闭提交后才尝试解除控制锁；绝不恢复原动作。
        controlCommandService.clearAlarmLockWhenSafe();
        return detail(event.getId());
    }

    /** 将每个状态或审计步骤独立提交，避免后续 PLC 通讯异常回滚之前的处理记录。 */
    private void recordAction(AlarmEvent event, String type, String toStatus, String remark, String username) {
        transactionTemplate.executeWithoutResult(transactionStatus -> {
            LocalDateTime now = LocalDateTime.now();
            AlarmAction action = new AlarmAction();
            action.setAlarmId(event.getId());
            action.setActionType(type);
            action.setFromStatus(event.getStatus());
            action.setToStatus(toStatus);
            action.setRemark(remark);
            action.setActedBy(userMapper.selectIdByUsername(username));
            action.setActedAt(now);
            actionMapper.insert(action);
            event.setStatus(toStatus);
            event.setUpdatedAt(now);
            if ("CLOSED".equals(toStatus)) {
                // 关闭后释放数据库防重键，允许同一PLC报警下一次重新形成独立事件。
                event.setDeduplicationKey(null);
            }
            eventMapper.updateById(event);
            if ("CLOSED".equals(toStatus)) {
                eventMapper.clearDeduplicationKey(event.getId());
            }
        });
    }

    /**
     * 创建用于前后端联调的模拟报警；不代表已接入真实 PLC 报警。
     */
    @Transactional
    public AlarmDto.DetailResponse simulate(AlarmDto.SimulateRequest request) {
        AlarmEvent event = new AlarmEvent();
        event.setAlarmCode(request.alarmCode());
        event.setAlarmLevel(request.alarmLevel());
        event.setSourceName(request.sourceName());
        event.setMessage(request.message());
        event.setStatus("ACTIVE");
        event.setOccurredAt(LocalDateTime.now());
        event.setUpdatedAt(LocalDateTime.now());
        eventMapper.insert(event);
        // 报警入库后立即执行全局停机，快泄动作也不能例外。
        controlCommandService.emergencyStop(event.getAlarmCode());
        publish(event);
        return detail(event.getId());
    }

    /**
     * PLC 轮询检测到通讯故障或设备故障时创建报警并执行全局停机。
     * 同一未关闭报警只创建一次，避免 200 ms 轮询持续产生重复记录。
     */
    public synchronized void activateFromPlc(String alarmCode, String sourceName, String message) {
        if (eventMapper.selectOpenByCode(alarmCode) != null) {
            return;
        }
        AlarmEvent event = new AlarmEvent();
        event.setAlarmCode(alarmCode);
        event.setAlarmLevel("CRITICAL");
        event.setSourceName(sourceName);
        event.setMessage(message);
        event.setStatus("ACTIVE");
        event.setOccurredAt(LocalDateTime.now());
        event.setUpdatedAt(LocalDateTime.now());
        event.setDeduplicationKey(alarmCode);
        try {
            eventMapper.insert(event);
        } catch (DuplicateKeyException exception) {
            // 数据库唯一键负责多实例并发兜底；另一实例已创建时不重复停机和推送。
            return;
        }
        controlCommandService.emergencyStop(alarmCode);
        publish(event);
    }

    /**
     * 同步一次 PLC 报警位状态。
     *
     * <p>0→1 时创建报警并全局停机；恢复为 0 只记录现场条件已恢复，
     * 不自动修改数据库报警状态。</p>
     *
     * @param alarmCode 稳定报警编码
     * @param active PLC 当前报警位是否为 1
     * @param sourceName 报警来源名称
     * @param message 页面报警说明
     */
    public void updatePlcSignal(String alarmCode, boolean active, String sourceName, String message) {
        if (!active) {
            activePlcSignals.remove(alarmCode);
            if (Set.of("PLC_COMMUNICATION", "PLC_DATA_PROCESSING").contains(alarmCode)) {
                clearedSystemSignals.add(alarmCode);
            }
            return;
        }
        activePlcSignals.add(alarmCode);
        clearedSystemSignals.remove(alarmCode);
        activateFromPlc(alarmCode, sourceName, message);
    }

    private void publish(AlarmEvent event) {
        alarmPublisher.publish(new AlarmDto.NotificationResponse(event.getId(), event.getAlarmCode(),
                event.getAlarmLevel(), event.getSourceName(), event.getMessage(), event.getOccurredAt(),
                eventMapper.countByStatus("ACTIVE")));
    }

    private AlarmEvent requireEvent(Long id) {
        AlarmEvent event = eventMapper.selectById(id);
        if (event == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "报警不存在");
        }
        return event;
    }

    private record Transition(String from, String to, String type) { }
}
