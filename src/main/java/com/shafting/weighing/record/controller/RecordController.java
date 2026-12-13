package com.shafting.weighing.record.controller;

import com.shafting.weighing.record.dto.RecordRow;
import com.shafting.weighing.record.dto.RecordPageResponse;
import com.shafting.weighing.record.mapper.RecordMapper;
import com.shafting.weighing.record.service.RecordService;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/api/records")
/** 任务归档接口，对应前端“记录界面”。 */
public class RecordController {

    private final RecordMapper recordMapper;
    private final RecordService recordService;

    public RecordController(RecordMapper recordMapper, RecordService recordService) {
        this.recordMapper = recordMapper;
        this.recordService = recordService;
    }

    /**
     * 分页读取已完成或已停止的自动测试任务，支持按任务编号、任务名称和测量点搜索。
     *
     * @param page 页码，从 1 开始；小于 1 时按第 1 页处理
     * @param size 每页数量，允许 1～100；超出范围时自动限制
     * @param keyword 搜索关键字，允许为空
     * @return 当前页任务、页码和总记录数
     */
    @GetMapping
    public RecordPageResponse records(@RequestParam(defaultValue = "1") int page,
                                      @RequestParam(defaultValue = "10") int size,
                                      @RequestParam(defaultValue = "") String keyword) {
        int pageSize = Math.min(Math.max(size, 1), 100);
        String normalizedKeyword = keyword.strip();
        long total = recordMapper.countRecords(normalizedKeyword);
        int totalPages = Math.max(1, (int) Math.ceil(total / (double) pageSize));
        int currentPage = Math.min(Math.max(page, 1), totalPages);
        long offset = (long) (currentPage - 1) * pageSize;
        return new RecordPageResponse(recordMapper.selectRecordPage(normalizedKeyword, offset, pageSize),
                currentPage, pageSize, total, totalPages);
    }

    /**
     * 曲线和测量数值页切换通道时共用已完成自动测试候选任务。
     * 登录用户均可读取；采样或结果缺失不会从候选中排除。
     *
     * @param pointCode 六个测量点之一的稳定编码
     * @return 最近完成优先的任务、运行和测量结果摘要
     */
    @GetMapping("/completed")
    public List<RecordRow> completed(@RequestParam String pointCode) {
        return recordMapper.selectCompletedByPointCode(pointCode);
    }

    /**
     * 测量记录页管理员点击指定任务的“删除”时，逻辑删除任务及关联数据。
     * 成功返回 204 且无响应体；非管理员返回 403，请求必须通过 CSRF 校验。
     *
     * @param taskId 记录行对应的测量任务主键
     * @param authentication 当前管理员，用于操作审计
     * @throws org.springframework.web.server.ResponseStatusException 任务不存在返回 404，非已结束自动测试返回 409
     */
    @DeleteMapping("/{taskId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('ADMIN')")
    public void delete(@PathVariable Long taskId, Authentication authentication) {
        recordService.deleteRecord(taskId, authentication.getName());
    }

    /**
     * 导出记录页全部已完成或已停止的自动测试任务，生成 Excel 可直接打开的 UTF-8 CSV。
     *
     * @return 带下载文件名和 UTF-8 BOM 的 CSV 字节流
     */
    @GetMapping(value = "/export", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> export() {
        StringBuilder csv = new StringBuilder("\uFEFF任务编号,任务名称,测量点,状态,测量值(kN),开始时间,完成时间\r\n");
        for (RecordRow row : recordMapper.selectRecords()) {
            csv.append(value(row.getTaskNo())).append(',')
                    .append(value(row.getTaskName())).append(',')
                    .append(value(row.getPointName())).append(',')
                    .append(value(row.getState())).append(',')
                    .append(value(row.getMeasuredForceKn())).append(',')
                    .append(value(row.getStartedAt())).append(',')
                    .append(value(row.getCompletedAt())).append("\r\n");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.setContentDisposition(ContentDisposition.attachment().filename("measurement-records.csv").build());
        return ResponseEntity.ok().headers(headers).body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** CSV 字段转义：空值输出空串，其余值使用双引号包裹。 */
    private String value(Object value) {
        if (value == null) {
            return "";
        }
        return '"' + value.toString().replace("\"", "\"\"") + '"';
    }
}
