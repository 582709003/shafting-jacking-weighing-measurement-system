package com.shafting.weighing.audit.controller;

import com.shafting.weighing.alarm.controller.AlarmController;
import com.shafting.weighing.audit.service.OperationAuditService;
import com.shafting.weighing.control.controller.ControlController;
import com.shafting.weighing.task.controller.MeasurementTaskController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;

/** 人工控制请求在进入业务方法前被字段校验拒绝时的审计。 */
@ControllerAdvice(assignableTypes = {ControlController.class, MeasurementTaskController.class, AlarmController.class})
public class ControlRequestValidationAdvice {
    private final OperationAuditService audit;

    public ControlRequestValidationAdvice(OperationAuditService audit) { this.audit = audit; }

    /**
     * 已认证控制请求参数错误时记录未下发结果；不读取原始请求体。
     *
     * @param exception Spring 字段校验异常
     * @param request 当前请求，用于账号和路径
     * @return 400 与通用原因；审计失败不改写参数错误状态
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseBody
    public ProblemDetail invalid(MethodArgumentNotValidException exception, HttpServletRequest request) {
        return recordInvalid(request);
    }

    /** 已认证控制请求 JSON 无法解析时记录未下发结果，不回显请求原文。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseBody
    public ProblemDetail unreadable(HttpMessageNotReadableException exception, HttpServletRequest request) {
        return recordInvalid(request);
    }

    private ProblemDetail recordInvalid(HttpServletRequest request) {
        if (request.getUserPrincipal() != null && ("/api/control/commands".equals(request.getRequestURI())
                || request.getRequestURI().matches("/api/runs/\\d+/commands"))) {
            try {
                audit.denied(request.getUserPrincipal().getName(), "INVALID_REQUEST",
                        request.getRequestURI(), "控制请求参数格式错误");
            } catch (RuntimeException ignored) {
                org.slf4j.LoggerFactory.getLogger(getClass()).error("记录无效控制请求失败", ignored);
            }
        }
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "控制请求参数格式错误");
    }
}
