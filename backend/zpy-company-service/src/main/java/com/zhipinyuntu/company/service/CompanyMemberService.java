package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.company.client.UserClient;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.CompanyMember;
import com.zhipinyuntu.company.dto.CompanyMembersResponse;
import com.zhipinyuntu.company.dto.MemberItem;
import com.zhipinyuntu.company.dto.RemoveMemberResponse;
import com.zhipinyuntu.company.error.CompanyErrorCode;
import com.zhipinyuntu.company.repository.CompanyMemberRepository;
import com.zhipinyuntu.company.repository.CompanyRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 企业成员协作业务（HR-ENT-05，M5_CONTRACTS §1.2）：
 *
 * <ul>
 *   <li>{@code GET /api/company/members}：owner 与成员均可查看（无公司 → 30003，不含 owner 本人，手机号脱敏）；</li>
 *   <li>{@code POST /api/company/members}：owner 邀请 HR 账号加入（调 user-service 内部按手机号查询）；
 *       用户不存在 / 调用失败 → 21001；目标非 HR → 30012；目标为 owner 或已是成员 → 30010；
 *       成功后写成员快照并站内信通知被邀请人（type={@code COMPANY_MEMBER}）；</li>
 *   <li>{@code DELETE /api/company/members/{userId}}：owner 移除成员（不存在 → 30011）；</li>
 *   <li>成员（非 owner）调用任一写操作 → 20003；无公司的 HR 调用 → 30003。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Service
public class CompanyMemberService {

    /** 「我的公司」角色：企业 owner（主 HR）。 */
    public static final String ROLE_OWNER = "OWNER";
    /** 「我的公司」角色：企业成员。 */
    public static final String ROLE_MEMBER = "MEMBER";
    /** 成员邀请通知类型（M5_CONTRACTS §1.2）。 */
    public static final String NOTIFY_TYPE_COMPANY_MEMBER = "COMPANY_MEMBER";
    /** 成员邀请通知标题。 */
    public static final String NOTIFY_TITLE_COMPANY_MEMBER = "已加入企业";

    private static final String ROLE_HR = "HR";
    private static final Pattern PHONE_PATTERN = Pattern.compile("^1[3-9]\\d{9}$");

    private final CompanyRepository companyRepository;
    private final CompanyMemberRepository memberRepository;
    private final UserClient userClient;
    private final EventPublisher eventPublisher;

    public CompanyMemberService(CompanyRepository companyRepository, CompanyMemberRepository memberRepository,
                                UserClient userClient, EventPublisher eventPublisher) {
        this.companyRepository = companyRepository;
        this.memberRepository = memberRepository;
        this.userClient = userClient;
        this.eventPublisher = eventPublisher;
    }

    /**
     * 企业成员列表（owner 或成员均可）：不含 owner 本人，手机号脱敏；无公司 → 30003。
     */
    @Transactional(readOnly = true)
    public CompanyMembersResponse getMembers(long uid) {
        Company company = companyRepository.findByOwnerUserId(uid).orElse(null);
        String myRole;
        if (company != null) {
            myRole = ROLE_OWNER;
        } else {
            CompanyMember self = memberRepository.findFirstByUserId(uid)
                    .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
            company = companyRepository.findById(self.companyId())
                    .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
            myRole = ROLE_MEMBER;
        }
        long companyId = company.id();
        long ownerUserId = company.ownerUserId();
        List<MemberItem> members = memberRepository.findByCompanyId(companyId).stream()
                .filter(member -> member.userId() != ownerUserId)
                .map(CompanyMemberService::toItem)
                .toList();
        return new CompanyMembersResponse(companyId, ownerUserId, myRole, members);
    }

    /**
     * 邀请成员（owner-only）：校验手机号格式（10002）→ 调 user-service 按手机号查询（不存在 / 失败 21001）
     * → 目标非 HR 账号 30012 → 目标为 owner 或已是成员 30010 → 插入成员并通知被邀请人。
     */
    @Transactional
    public MemberItem addMember(long uid, String phoneParam) {
        String phone = phoneParam == null ? "" : phoneParam.trim();
        if (!PHONE_PATTERN.matcher(phone).matches()) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "手机号格式不正确");
        }
        Company company = requireOwnerCompany(uid);
        UserClient.UserInfo target = userClient.findByPhone(phone)
                .orElseThrow(() -> new BizException(CompanyErrorCode.USER_NOT_FOUND));
        if (!ROLE_HR.equals(target.role())) {
            throw new BizException(CompanyErrorCode.MEMBER_USER_INVALID);
        }
        if (target.id() == company.ownerUserId()
                || memberRepository.existsByCompanyIdAndUserId(company.id(), target.id())) {
            throw new BizException(CompanyErrorCode.MEMBER_ALREADY_EXISTS);
        }
        CompanyMember member;
        try {
            member = memberRepository.insert(company.id(), target.id(), target.phone(), target.nickname());
        } catch (DuplicateKeyException ex) {
            // 并发邀请同一用户：唯一约束 (company_id, user_id) 兜底
            throw new BizException(CompanyErrorCode.MEMBER_ALREADY_EXISTS);
        }
        notifyAfterCommit(target.id(), "您已被加入《" + company.name() + "》招聘团队");
        return toItem(member);
    }

    /**
     * 移除成员（owner-only）：不存在 → 30011；返回 {@code {removed: true, userId}}。
     */
    @Transactional
    public RemoveMemberResponse removeMember(long uid, long targetUserId) {
        Company company = requireOwnerCompany(uid);
        int deleted = memberRepository.deleteByCompanyIdAndUserId(company.id(), targetUserId);
        if (deleted == 0) {
            throw new BizException(CompanyErrorCode.MEMBER_NOT_FOUND);
        }
        return new RemoveMemberResponse(true, targetUserId);
    }

    /**
     * 解析当前用户为 owner 的企业；无企业时：是其它企业成员 → 20003（成员不可执行 owner 写操作），
     * 否则 → 30003（未创建企业）。
     */
    private Company requireOwnerCompany(long uid) {
        Company company = companyRepository.findByOwnerUserId(uid).orElse(null);
        if (company != null) {
            return company;
        }
        if (memberRepository.existsByUserId(uid)) {
            throw new BizException(CommonErrorCode.FORBIDDEN);
        }
        throw new BizException(CompanyErrorCode.COMPANY_NOT_FOUND);
    }

    private static MemberItem toItem(CompanyMember member) {
        return new MemberItem(member.userId(), maskPhone(member.phone()), member.nickname(), member.createdAt());
    }

    /**
     * 手机号脱敏：保留前 3 位与后 4 位（如 139****1234）；不足 7 位返回 {@code ****}。
     */
    static String maskPhone(String phone) {
        if (phone == null) {
            return null;
        }
        String trimmed = phone.trim();
        if (trimmed.length() < 7) {
            return "****";
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    /**
     * 事务提交后发送站内信通知（避免事务回滚仍发出通知）；无事务上下文时立即发送。
     */
    private void notifyAfterCommit(long targetUserId, String content) {
        Runnable send = () -> eventPublisher.notifyUser(targetUserId, NOTIFY_TYPE_COMPANY_MEMBER,
                NOTIFY_TITLE_COMPANY_MEMBER, content);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }
}
