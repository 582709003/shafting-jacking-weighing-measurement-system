package com.shafting.weighing.audit.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shafting.weighing.audit.dto.OperationLogDto;
import com.shafting.weighing.measurement.mapper.OperationLogMapper;
import com.shafting.weighing.security.mapper.SysUserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** 人工操作的独立提交审计与停止命令补偿；设备轮询线程不创建操作上下文。 */
@Service
public class OperationAuditService {
    private static final Logger LOGGER = LoggerFactory.getLogger(OperationAuditService.class);
    private static final ThreadLocal<Session> CURRENT = new ThreadLocal<>();
    private static final Set<String> MODULES = Set.of("CONTROL", "ALARM", "CONFIG", "CURVE", "RESULT", "USER", "TASK");
    private static final Set<String> RESULTS = Set.of("PENDING", "DISPATCHING", "SUCCESS", "REJECTED", "FAILED", "UNCONFIRMED");
    private static final Set<String> SOURCES = Set.of("PLC", "SIMULATOR", "PLATFORM", "LEGACY");

    private final OperationLogMapper mapper;
    private final SysUserMapper users;
    private final ObjectMapper json;
    private final TransactionTemplate independent;
    private final Path spoolDirectory;
    private volatile boolean auditFault;

    public OperationAuditService(OperationLogMapper mapper, SysUserMapper users, ObjectMapper json,
                                 PlatformTransactionManager transactionManager,
                                 @Value("${app.audit.spool-directory:${user.home}/.shafting-weighing/audit-spool}") String spoolDirectory) {
        this.mapper = mapper;
        this.users = users;
        this.json = json;
        this.independent = new TransactionTemplate(transactionManager);
        this.independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.spoolDirectory = Path.of(spoolDirectory);
    }

    /**
     * 开始一次人工操作；普通命令的初始审计必须先于 PLC 写入提交。
     *
     * capture 是人工操作的审计包装入口：它先建立操作记录，再执行传入的 action，最后记录执行结果。审计使用独立事务，因此业务操作失败时，已写入的审计记录仍会保留。
     * 执行顺序如下：
     * 1. 如果当前线程已有审计上下文，直接执行 action，把嵌套操作归入同一次审计。
     * 2. 查询操作人，生成唯一事件号，先写入 PENDING。普通命令若此时无法审计，返回 503，设备指令不下发。
     * 3. 执行 action。设备写入前，beforeWrite 会将审计更新为 DISPATCHING，并收集读写步骤。
     * 4. 成功则记 SUCCESS；失败则根据进度记 REJECTED（尚未下发）、FAILED（已进入下发流程）或 UNCONFIRMED（已尝试发送脉冲），然后将原异常继续抛出。
     * 5. 最终审计写库失败时，尝试写本地补偿文件，之后由定时任务回灌。
     *  safetyStop 对应停止命令的安全例外：即使查询操作人或初始审计写库失败，仍继续尝试停止，并补偿审计。方法结束时会清除线程中的审计上下文，避免影响下一次请求。
     * */
    public <T> T capture(String username, String module, String operation, Long businessId,
                         String source, String pointCode, String requestId, boolean safetyStop,
                         Supplier<T> action) {
        if (CURRENT.get() != null) {
            return action.get();
        }
        Long userId;
        try {
            userId = users.selectIdByUsername(username);
        } catch (RuntimeException exception) {
            if (!safetyStop) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "操作审计不可用，指令未下发", exception);
            auditFault = true;
            userId = null;
            LOGGER.error("停止审计无法查询操作人，继续发送停止", exception);
        }
        Session session = new Session(this, UUID.randomUUID().toString(), userId,
                module, operation, businessId, source, pointCode, requestId, safetyStop);
        try {
            insert(session, "PENDING");
            session.persisted = true;
        } catch (RuntimeException exception) {
            if (!safetyStop) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "操作审计不可用，指令未下发", exception);
            }
            auditFault = true;
            LOGGER.error("停止审计初始写入失败，继续发送停止：{}", session.eventKey, exception);
        }
        CURRENT.set(session);
        try {
            T result = action.get();
            finish(session, "SUCCESS", null);
            return result;
        } catch (RuntimeException exception) {
            finish(session, session.pulseAttempted ? "UNCONFIRMED"
                    : session.dispatched ? "FAILED" : "REJECTED", safeReason(exception));
            throw exception;
        } finally {
            CURRENT.remove();
        }
    }

    /** 已认证的控制或复位请求被安全层拒绝时，仅记录路径和账号，不读取请求体。 */
    public void denied(String username, String operation, String path, String reason) {
        Session session = new Session(this, UUID.randomUUID().toString(), users.selectIdByUsername(username),
                "CONTROL", operation, null, "PLATFORM", null, null, false);
        session.steps.add(Map.of("kind", "REJECT", "path", path, "reason", reason));
        insert(session, "REJECTED");
    }

    /** PLC 写入前把执行中状态独立提交；失败阻止普通动作，停止仍优先执行。 */
    public static void beforeWrite(String kind, Object values) {
        Session session = CURRENT.get();
        if (session == null) return;
        if (!session.dispatched) {
            try {
                session.owner.update(session, "DISPATCHING");
            } catch (RuntimeException exception) {
                if (!session.safetyStop) throw exception;
                session.owner.auditFault = true;
                LOGGER.error("停止审计步骤写入失败，继续发送停止：{}", session.eventKey, exception);
            }
        }
        session.dispatched = true;
        if ("PULSE".equals(kind)) session.pulseAttempted = true;
        step(kind, values, "SENDING", null);
    }

    /** 设备读写步骤只归入当前人工请求，自动轮询不产生操作日志。 */
    public static void step(String kind, Object values, String status, String reason) {
        Session session = CURRENT.get();
        if (session == null || session.steps.size() >= 100) return;
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("at", Instant.now().toString());
        step.put("kind", kind);
        step.put("status", status);
        step.put("values", values);
        if (reason != null) step.put("reason", reason);
        session.steps.add(step);
    }

    /** 操作页按时间、账号、模块、结果及设备来源检索。 */
    public OperationLogDto.Page page(String module, String result, String source, String operator,
                                     LocalDateTime start, LocalDateTime end, int page, int size) {
        String m = normalized(module, MODULES), r = normalized(result, RESULTS), s = normalized(source, SOURCES);
        if (start != null && end != null && start.isAfter(end)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "开始时间不能晚于结束时间");
        }
        int pageSize = Math.min(100, Math.max(1, size));
        String user = operator == null ? "" : operator.strip();
        long total = mapper.countAudit(m, r, s, user, start, end);
        int pages = Math.max(1, (int) Math.ceil(total / (double) pageSize));
        int current = Math.min(Math.max(1, page), pages);
        List<OperationLogDto.Entry> entries = mapper.pageAudit(m, r, s, user, start, end,
                pageSize, (long) (current - 1) * pageSize).stream().map(this::entry).toList();
        return new OperationLogDto.Page(entries, current, pageSize, total, pages, auditFault);
    }

    /** 查看单条完整步骤和历史详情。 */
    public OperationLogDto.Entry detail(Long id) {
        Map<String, Object> row = mapper.selectAudit(id);
        if (row == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "操作日志不存在");
        return entry(row);
    }

    private String normalized(String value, Set<String> allowed) {
        if (value == null || value.isBlank()) return "";
        String normalized = value.strip().toUpperCase();
        if (!allowed.contains(normalized)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "日志筛选值不正确");
        return normalized;
    }

    private OperationLogDto.Entry entry(Map<String, Object> row) {
        try {
            Object detail = value(row, "detailJson");
            JsonNode parsed = detail == null ? null : json.readTree(detail.toString());
            return new OperationLogDto.Entry(number(value(row, "id")), string(value(row, "eventKey")),
                    string(value(row, "operator")), string(value(row, "module")), string(value(row, "operation")),
                    number(value(row, "businessId")), string(value(row, "deviceSource")),
                    string(value(row, "pointCode")), string(value(row, "result")), parsed,
                    ((java.sql.Timestamp) value(row, "operatedAt")).toLocalDateTime());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("操作日志详情解析失败", exception);
        }
    }

    private Object value(Map<String, Object> row, String key) {
        return row.entrySet().stream().filter(item -> item.getKey().equalsIgnoreCase(key))
                .map(Map.Entry::getValue).findFirst().orElse(null);
    }

    private Long number(Object value) { return value == null ? null : ((Number) value).longValue(); }
    private String string(Object value) { return value == null ? null : value.toString(); }

    private void insert(Session session, String result) {
        independent.executeWithoutResult(status -> mapper.insertAudit(session.eventKey, session.userId, session.module,
                session.operation, session.businessId, session.source, session.pointCode, result, detailJson(session, null)));
    }

    private void update(Session session, String result) {
        independent.executeWithoutResult(status -> mapper.finishAudit(session.eventKey, result, detailJson(session, null)));
    }

    private void finish(Session session, String result, String reason) {
        try {
            String detail = detailJson(session, reason);
            independent.executeWithoutResult(status -> {
                if (session.persisted) mapper.finishAudit(session.eventKey, result, detail);
                else mapper.upsertAudit(session.eventKey, session.userId, session.module, session.operation,
                        session.businessId, session.source, session.pointCode, result, detail);
            });
        } catch (RuntimeException exception) {
            auditFault = true;
            LOGGER.error("人工操作最终审计写入失败，尝试本地补偿：{}", session.eventKey, exception);
            spool(session, result, reason);
        }
    }

    private String detailJson(Session session, String reason) {
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("requestId", session.requestId);
            details.put("steps", session.steps);
            if (reason != null) details.put("reason", reason);
            return json.writeValueAsString(details);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("操作审计序列化失败", exception);
        }
    }

    private String safeReason(RuntimeException exception) {
        if (exception instanceof ResponseStatusException status) return status.getReason();
        return "操作失败，请核查设备与服务日志";
    }

    private void spool(Session session, String result, String reason) {
        try {
            Files.createDirectories(spoolDirectory);
            Path file = spoolDirectory.resolve(session.eventKey + ".json");
            byte[] content = json.writeValueAsBytes(Map.of(
                    "eventKey", session.eventKey, "userId", session.userId == null ? 0L : session.userId,
                    "module", session.module, "operation", session.operation, "source", session.source,
                    "pointCode", session.pointCode == null ? "" : session.pointCode,
                    "businessId", session.businessId == null ? 0L : session.businessId,
                    "result", result, "detailJson", detailJson(session, reason)));
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            LOGGER.error("人工操作审计写入本地补偿文件：{}", file);
        } catch (IOException exception) {
            LOGGER.error("操作可能已发送，但数据库和本地审计均不可写：{}", session.eventKey, exception);
        }
    }

    /** 定期将停止审计补偿文件按事件号回灌；数据库失败时保留文件供下次重试。 */
    @Scheduled(fixedDelay = 30_000)
    public void replay() {
        if (!Files.isDirectory(spoolDirectory)) return;
        try (var files = Files.list(spoolDirectory)) {
            List<Path> pending = files.filter(path -> path.getFileName().toString().endsWith(".json")).toList();
            for (Path file : pending) {
                JsonNode item = json.readTree(Files.readString(file));
                independent.executeWithoutResult(status -> mapper.upsertAudit(item.path("eventKey").asText(),
                        item.path("userId").asLong() == 0 ? null : item.path("userId").asLong(),
                        item.path("module").asText(), item.path("operation").asText(),
                        item.path("businessId").asLong() == 0 ? null : item.path("businessId").asLong(),
                        item.path("source").asText(), item.path("pointCode").asText(),
                        item.path("result").asText(), item.path("detailJson").asText()));
                Files.delete(file);
            }
            if (!pending.isEmpty()) auditFault = false;
        } catch (Exception exception) {
            auditFault = true;
            LOGGER.error("停止审计补偿回灌失败", exception);
        }
    }

    private static final class Session {
        private final OperationAuditService owner;
        private final String eventKey;
        private final Long userId;
        private final String module;
        private final String operation;
        private final Long businessId;
        private final String source;
        private final String pointCode;
        private final String requestId;
        private final boolean safetyStop;
        private final List<Map<String, Object>> steps = new ArrayList<>();
        private boolean persisted;
        private boolean dispatched;
        private boolean pulseAttempted;

        private Session(OperationAuditService owner, String eventKey, Long userId, String module,
                        String operation, Long businessId, String source, String pointCode,
                        String requestId, boolean safetyStop) {
            this.owner = owner;
            this.eventKey = eventKey;
            this.userId = userId;
            this.module = module;
            this.operation = operation;
            this.businessId = businessId;
            this.source = source;
            this.pointCode = pointCode;
            this.requestId = requestId;
            this.safetyStop = safetyStop;
        }
    }
}
