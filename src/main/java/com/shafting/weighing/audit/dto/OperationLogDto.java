package com.shafting.weighing.audit.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import java.util.List;

/** 操作日志查询页的只读响应。 */
public final class OperationLogDto {
    private OperationLogDto() { }

    /** 一条操作及其审计详情；历史记录的来源和通道可为空。 */
    public record Entry(
            /** 日志主键。 */ Long id,
            /** 唯一事件号；旧日志可为空。 */ String eventKey,
            /** 操作账号；系统或历史记录可为空。 */ String operator,
            /** 业务模块编码。 */ String module,
            /** 操作编码。 */ String operation,
            /** 任务、运行或报警主键；无关联时为空。 */ Long businessId,
            /** PLC、SIMULATOR、PLATFORM 或 LEGACY；旧日志可为空。 */ String deviceSource,
            /** 通道稳定编码；全局或历史操作可为空。 */ String pointCode,
            /** PENDING、DISPATCHING、SUCCESS、REJECTED、FAILED 或 UNCONFIRMED。 */ String result,
            /** 经过脱敏的请求编号、步骤、反馈和原因；旧日志保持原有结构。 */ JsonNode detail,
            /** 操作开始时间，毫秒精度。 */ LocalDateTime operatedAt) { }

    /** 当前筛选结果的分页信息。 */
    public record Page(
            /** 当前页记录，按时间及主键倒序。 */ List<Entry> entries,
            /** 从 1 开始的页码。 */ int page,
            /** 每页记录数。 */ int pageSize,
            /** 筛选后的总记录数。 */ long total,
            /** 总页数，无记录时为 1。 */ int totalPages,
            /** 停止审计补偿或数据库曾失败，需现场核查。 */ boolean auditFault) { }
}
