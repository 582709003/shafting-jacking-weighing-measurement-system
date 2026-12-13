package com.shafting.weighing.audit.controller;

import com.shafting.weighing.audit.dto.OperationLogDto;
import com.shafting.weighing.audit.service.OperationAuditService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

/** 前端“操作日志”页面的只读查询接口。 */
@RestController
@RequestMapping("/api/operation-logs")
@PreAuthorize("hasAnyRole('ADMIN', 'ENGINEER')")
public class OperationLogController {
    private final OperationAuditService audit;

    public OperationLogController(OperationAuditService audit) { this.audit = audit; }

    /**
     * 管理员或工程师进入操作日志页、筛选或翻页时调用。
     *
     * @param module 业务模块编码，空表示全部
     * @param result 操作结果编码，空表示全部
     * @param source PLC、SIMULATOR、PLATFORM、LEGACY，空表示全部
     * @param operator 登录账号关键词，空表示全部
     * @param start 开始时间，空表示不限制
     * @param end 结束时间，空表示不限制
     * @param page 从 1 开始的页码
     * @param size 每页 1～100 条，越界时截断
     * @return 按时间倒序的日志、分页信息和审计故障状态；无权限返回 403
     */
    @GetMapping
    public OperationLogDto.Page page(@RequestParam(defaultValue = "") String module,
                                     @RequestParam(defaultValue = "") String result,
                                     @RequestParam(defaultValue = "") String source,
                                     @RequestParam(defaultValue = "") String operator,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime start,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime end,
                                     @RequestParam(defaultValue = "1") int page,
                                     @RequestParam(defaultValue = "20") int size) {
        return audit.page(module, result, source, operator, start, end, page, size);
    }

    /**
     * 管理员或工程师点击某条日志时读取完整操作步骤及失败原因。
     *
     * @param id 日志主键
     * @return 只读详情；不存在返回 404，无权限返回 403
     */
    @GetMapping("/{id}")
    public OperationLogDto.Entry detail(@PathVariable Long id) { return audit.detail(id); }
}
