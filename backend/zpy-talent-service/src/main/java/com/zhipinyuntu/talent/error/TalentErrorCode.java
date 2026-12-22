package com.zhipinyuntu.talent.error;

import com.zhipinyuntu.common.error.ErrorCode;

public enum TalentErrorCode implements ErrorCode {

    TALENT_TENANT_REQUIRED(43001, "未关联企业组织，请先加入企业后再使用人才管理功能"),
    TALENT_KB_STATE_INVALID(43010, "当前知识包/规则版本状态不允许该操作（仅草稿可编辑）"),
    TALENT_KB_PUBLISH_INVALID(43011, "知识包发布校验未通过，请检查必填知识项、锚点等级与权重配置"),
    TALENT_RULE_CONFIG_MISSING(43012, "缺少已发布生效的规则配置，请先在规则配置页发布版本"),
    TALENT_ITEM_CODE_DUPLICATE(43101, "知识条目编码在该版本内重复"),
    TALENT_KB_STRUCTURE_INVALID(43102, "知识条目结构化字段不符合类型要求"),
    TALENT_ROLE_SCOPE_INVALID(43103, "业务角色与数据范围不匹配（如业务管理者必须指定管辖部门）"),
    TALENT_EMPLOYEE_BINDING_CONFLICT(43104, "该员工档案已绑定其他登录账号"),
    TALENT_LAST_ADMIN_PROTECTED(43105, "不能停用或移除最后一位企业所有者的人力资源管理角色"),
    COACH_SCENARIO_DISABLED(44001, "对练情境或候选人模板不存在或已停用"),
    COACH_SESSION_NOT_FOUND(44002, "对练会话不存在"),
    COACH_SESSION_STATE_INVALID(44003, "当前对练状态不允许该操作"),
    COACH_TURN_CONFLICT(44004, "本轮对练已被并发更新，请刷新后重试"),
    COACH_CANDIDATE_REPLY_FAILED(44005, "AI 候选人本轮应答未通过校验或服务暂不可用，请重试发送本轮"),
    COACH_TURNS_INSUFFICIENT(44006, "至少需要完成 2 轮有效问答后才能生成训练反馈报告"),
    COACH_AUDIO_INVALID(44007, "对练录音标识不合法或不属于本场会话"),
    COACH_REPORT_NOT_READY(44008, "对练反馈报告尚未生成完成"),
    INV_BATCH_NOT_FOUND(45001, "盘点批次不存在"),
    INV_SAMPLE_PACKAGE_UNKNOWN(45002, "指定的受控测试包编码不存在或不在白名单内"),
    INV_IMPORT_EMPTY_OR_UNPARSEABLE(45005, "导入文件未解析到有效数据行，请核对模板与表头"),
    INV_IMPORT_ROW_LIMIT_EXCEEDED(45006, "单表数据行数超过上限（20000 行），请拆分后再导入"),
    INV_BATCH_LOCKED(45010, "当前盘点批次处于待审批、已审批或已归档锁定状态，不能修改数据"),
    INV_FILE_PARSE_FAILED(45011, "盘点文件解析失败，请检查文件是否损坏或为支持的模板格式"),
    INV_SCOPE_ROW_FORBIDDEN(45012, "文件中包含超出您管辖部门范围的数据行，已整批拒绝导入"),
    INV_SUBMIT_PRECONDITION_FAILED(45020, "存在未处理的阻断问题或未说明的异常提示，暂不能提交审批"),
    INV_CALIBRATION_REASON_REQUIRED(45021, "调整评价或保存校准项须填写校准分类、理由与依据说明（或当前未产生调整）"),
    INV_SELF_APPROVAL_FORBIDDEN(45022, "职责分离要求：不能审批或驳回本人提交的盘点批次"),
    INV_BLOCKER_ACK_FORBIDDEN(45023, "阻断级问题不能通过填写说明跳过，请修正源数据后重新导入"),
    INV_REJECT_REASON_REQUIRED(45024, "驳回盘点批次必须填写驳回原因（至少 5 个字）"),
    INV_APPROVAL_SNAPSHOT_MISMATCH(45025, "批次内容或版本在提交后发生变化，请刷新核对后再审批"),
    DEV_PLAN_NOT_FOUND(46001, "发展建议记录不存在"),
    DEV_WISH_INVALID(46002, "发展意愿内容不完整或有效期不合法"),
    DEV_WISH_FORBIDDEN(46003, "只能操作本人的发展意愿"),
    DEV_PLAN_STATE_INVALID(46004, "当前发展建议状态不允许编辑或确认（仅草稿可编辑，需证据充分草稿或补充讨论说明后方可定稿）"),
    DEV_PLAN_NOT_SHARED(46005, "该发展建议尚未由管理者确认共享，暂不可查看或反馈"),
    DEV_PLAN_DRAFT_EMPTY(46006, "发展建议为空时不能确认定稿，请至少保留一条建议或填写讨论纪要");

    private final int code;
    private final String message;

    TalentErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
