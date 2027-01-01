package com.zhipinyuntu.company.service;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.company.domain.AuditAction;
import com.zhipinyuntu.company.domain.CertStatus;
import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.QualFile;
import com.zhipinyuntu.company.dto.CompanyPublicResponse;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.CompanyStatusResponse;
import com.zhipinyuntu.company.dto.UpdateCompanyRequest;
import com.zhipinyuntu.company.dto.UpdateHomepageRequest;
import com.zhipinyuntu.company.error.CompanyErrorCode;
import com.zhipinyuntu.company.repository.CompanyAuditRepository;
import com.zhipinyuntu.company.repository.CompanyMemberRepository;
import com.zhipinyuntu.company.repository.CompanyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 企业资料与认证提交业务（HR-ENT-01 ~ HR-ENT-04，M1_CONTRACTS §2）。
 *
 * <p>状态机：DRAFT →(submit)→ REVIEWING →(approve)→ APPROVED / →(reject)→ REJECTED；
 * 仅 DRAFT / REJECTED 可修改资料与重新提交。</p>
 *
 * <p>M5_CONTRACTS §1.2：{@link #getMine(long)} 兼容企业成员（owner 优先，其后成员公司，附 {@code myRole}）；
 * 企业资料写操作（PUT mine / submit）保持 owner-only（成员调用 → 20003）。</p>
 *
 * @author zhipinyuntu
 */
@Service
public class CompanyService {

    /** 企业主页展示信息字段长度上限（M8_CONTRACTS §2）。 */
    public static final int MAX_DESCRIPTION_LENGTH = 2000;
    public static final int MAX_ADDRESS_LENGTH = 300;
    public static final int MAX_SCALE_LENGTH = 50;
    public static final int MAX_INDUSTRY_LENGTH = 100;
    public static final int MAX_CITY_LENGTH = 50;
    public static final int MAX_LOGO_URL_LENGTH = 500;

    private final CompanyRepository companyRepository;
    private final CompanyAuditRepository auditRepository;
    private final CompanyMemberRepository memberRepository;

    public CompanyService(CompanyRepository companyRepository, CompanyAuditRepository auditRepository,
                          CompanyMemberRepository memberRepository) {
        this.companyRepository = companyRepository;
        this.auditRepository = auditRepository;
        this.memberRepository = memberRepository;
    }

    /**
     * 查询自己的公司（M5_CONTRACTS §1.2）：
     * owner 优先（{@code myRole=OWNER}）；否则查 {@code company_members} 返回成员公司（{@code myRole=MEMBER}）；
     * 都没有则返回 {@code null}（data: null）。
     */
    @Transactional(readOnly = true)
    public CompanyResponse getMine(long uid) {
        Company owned = companyRepository.findByOwnerUserId(uid).orElse(null);
        if (owned != null) {
            return CompanyResponse.from(owned, CompanyMemberService.ROLE_OWNER);
        }
        return memberRepository.findFirstByUserId(uid)
                .flatMap(member -> companyRepository.findById(member.companyId()))
                .map(company -> CompanyResponse.from(company, CompanyMemberService.ROLE_MEMBER))
                .orElse(null);
    }

    /**
     * 新建 / 更新自己的公司（HR-ENT-02）：仅 DRAFT / REJECTED 可改，否则 30005。
     *
     * <p>M5：企业成员（非 owner）不可新建 / 修改企业资料（20003）；无任何企业归属的 HR 按原逻辑新建 DRAFT。</p>
     *
     * <p>{@code logoUrl} / {@code qualFiles} 未传（null）时保留原值；其余资料字段按请求覆盖。</p>
     */
    @Transactional
    public CompanyResponse saveMine(long uid, UpdateCompanyRequest request) {
        if (request == null || isBlank(request.name())) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "企业名称不能为空");
        }
        List<QualFile> normalizedQualFiles = normalizeQualFiles(request.qualFiles());
        String name = request.name().trim();
        Company existing = companyRepository.findByOwnerUserIdForUpdate(uid).orElse(null);
        if (existing == null) {
            if (memberRepository.existsByUserId(uid)) {
                // 企业成员（非 owner）不可新建 / 修改企业资料
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
            long id = companyRepository.insert(uid, name,
                    trimToNull(request.creditCode()), trimToNull(request.industry()), trimToNull(request.scale()),
                    trimToNull(request.city()), trimToNull(request.address()), trimToNull(request.description()),
                    trimToNull(request.logoUrl()), normalizedQualFiles, CertStatus.DRAFT.name());
            return CompanyResponse.from(requireById(id), CompanyMemberService.ROLE_OWNER);
        }
        if (existing.certStatus() != CertStatus.DRAFT && existing.certStatus() != CertStatus.REJECTED) {
            // REVIEWING / APPROVED 不可修改
            throw new BizException(CompanyErrorCode.COMPANY_AUDIT_STATE_INVALID);
        }
        String logoUrl = request.logoUrl() != null ? trimToNull(request.logoUrl()) : existing.logoUrl();
        List<QualFile> qualFiles = request.qualFiles() != null ? normalizedQualFiles : existing.qualFiles();
        companyRepository.updateProfile(existing.id(), name,
                trimToNull(request.creditCode()), trimToNull(request.industry()), trimToNull(request.scale()),
                trimToNull(request.city()), trimToNull(request.address()), trimToNull(request.description()),
                logoUrl, qualFiles);
        return CompanyResponse.from(requireById(existing.id()), CompanyMemberService.ROLE_OWNER);
    }

    /**
     * 更新企业主页展示信息（HR-ENT-04，M8_CONTRACTS §2 PUT /api/company/companies/mine/homepage）：
     *
     * <ul>
     *   <li>字段长度校验（description ≤ 2000、address ≤ 300、scale ≤ 50、industry ≤ 100、city ≤ 50、
     *       logoUrl ≤ 500）→ 超限 10002；</li>
     *   <li>owner-only：企业成员（非 owner）→ 20003；无任何企业归属 → 30003；</li>
     *   <li>仅 APPROVED 且未冻结可改：非 APPROVED → 30005；已冻结 → 30013；</li>
     *   <li>全部字段可选：传非 null 即覆盖对应列（空串清空），null 保留原值；不改 name / creditCode / 资质文件。</li>
     * </ul>
     */
    @Transactional
    public CompanyResponse updateHomepage(long uid, UpdateHomepageRequest request) {
        if (request == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "请求体不能为空");
        }
        validateMaxLength(request.description(), MAX_DESCRIPTION_LENGTH, "企业简介");
        validateMaxLength(request.address(), MAX_ADDRESS_LENGTH, "地址");
        validateMaxLength(request.scale(), MAX_SCALE_LENGTH, "规模");
        validateMaxLength(request.industry(), MAX_INDUSTRY_LENGTH, "行业");
        validateMaxLength(request.city(), MAX_CITY_LENGTH, "城市");
        validateMaxLength(request.logoUrl(), MAX_LOGO_URL_LENGTH, "Logo URL");
        Company existing = companyRepository.findByOwnerUserIdForUpdate(uid).orElse(null);
        if (existing == null) {
            if (memberRepository.existsByUserId(uid)) {
                // 企业成员（非 owner）不可修改企业主页
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
            throw new BizException(CompanyErrorCode.COMPANY_NOT_FOUND);
        }
        if (existing.certStatus() != CertStatus.APPROVED) {
            // 仅认证通过后可维护主页展示信息
            throw new BizException(CompanyErrorCode.COMPANY_AUDIT_STATE_INVALID);
        }
        if (existing.frozen()) {
            throw new BizException(CompanyErrorCode.COMPANY_FROZEN);
        }
        String description = request.description() != null
                ? trimToNull(request.description()) : existing.description();
        String logoUrl = request.logoUrl() != null ? trimToNull(request.logoUrl()) : existing.logoUrl();
        String address = request.address() != null ? trimToNull(request.address()) : existing.address();
        String scale = request.scale() != null ? trimToNull(request.scale()) : existing.scale();
        String industry = request.industry() != null ? trimToNull(request.industry()) : existing.industry();
        String city = request.city() != null ? trimToNull(request.city()) : existing.city();
        companyRepository.updateHomepage(existing.id(), description, logoUrl, address, scale, industry, city);
        return CompanyResponse.from(requireById(existing.id()), CompanyMemberService.ROLE_OWNER);
    }

    private static void validateMaxLength(String value, int maxLength, String fieldLabel) {
        if (value != null && value.length() > maxLength) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, fieldLabel + "过长");
        }
    }

    /**
     * 提交企业认证（HR-ENT-03）：REVIEWING → 30002；APPROVED → 30005；
     * 缺 name/creditCode/city 或 qualFiles 为空 → 30004；无公司 → 30003。
     *
     * <p>M5：企业成员（非 owner）调用 → 20003（owner-only）；无任何企业归属的 HR 仍按原逻辑返回 30003。</p>
     *
     * <p>成功后置 REVIEWING、submittedAt=now、清空 rejectReason，并写 company_audits(SUBMIT)。</p>
     */
    @Transactional
    public CompanyResponse submitMine(long uid) {
        Company company = companyRepository.findByOwnerUserIdForUpdate(uid).orElse(null);
        if (company == null) {
            if (memberRepository.existsByUserId(uid)) {
                throw new BizException(CommonErrorCode.FORBIDDEN);
            }
            throw new BizException(CompanyErrorCode.COMPANY_NOT_FOUND);
        }
        switch (company.certStatus()) {
            case REVIEWING -> throw new BizException(CommonErrorCode.COMPANY_AUDIT_PENDING);
            case APPROVED -> throw new BizException(CompanyErrorCode.COMPANY_AUDIT_STATE_INVALID);
            case DRAFT, REJECTED -> {
                // 可提交
            }
        }
        if (isBlank(company.name()) || isBlank(company.creditCode()) || isBlank(company.city())
                || company.qualFiles() == null || company.qualFiles().isEmpty()) {
            throw new BizException(CompanyErrorCode.COMPANY_INFO_INCOMPLETE);
        }
        companyRepository.markSubmitted(company.id());
        auditRepository.insert(company.id(), AuditAction.SUBMIT.name(), null, uid);
        return CompanyResponse.from(requireById(company.id()), CompanyMemberService.ROLE_OWNER);
    }

    /**
     * 企业主页（公开接口，HR-ENT-04）：仅 APPROVED 且未冻结可见，否则 30003（M6_CONTRACTS §3：冻结后对外不可见）。
     */
    @Transactional(readOnly = true)
    public CompanyPublicResponse getPublicCompany(long id) {
        Company company = companyRepository.findById(id)
                .filter(c -> c.certStatus() == CertStatus.APPROVED && !c.frozen())
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
        return CompanyPublicResponse.from(company);
    }

    /**
     * 内部接口：按 id 查询企业状态（{@code GET /api/company/internal/companies/{id}}，供 job-service 在
     * 管理端审核通过 / 恢复招聘前校验企业是否已冻结，M6_CONTRACTS §3）。
     *
     * <p>与 {@link #getPublicCompany(long)} 不同：不按 APPROVED / 未冻结过滤，任意认证状态均如实返回，
     * 调用方据 {@code frozen} 自行决定是否放行；企业不存在 → 30003。</p>
     */
    @Transactional(readOnly = true)
    public CompanyStatusResponse getInternalStatus(long id) {
        Company company = companyRepository.findById(id)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
        return CompanyStatusResponse.from(company);
    }

    private Company requireById(long id) {
        return companyRepository.findById(id)
                .orElseThrow(() -> new BizException(CompanyErrorCode.COMPANY_NOT_FOUND));
    }

    /**
     * 校验并归一资质文件列表：每项 fileKey 必填；fileName 为空时回退为 key 的文件名部分。
     */
    static List<QualFile> normalizeQualFiles(List<QualFile> qualFiles) {
        if (qualFiles == null) {
            return null;
        }
        return qualFiles.stream().map(item -> {
            if (item == null || isBlank(item.fileKey())) {
                throw new BizException(CommonErrorCode.PARAM_INVALID, "资质文件 fileKey 不能为空");
            }
            String fileKey = item.fileKey().trim();
            String fileName = isBlank(item.fileName()) ? keyBaseName(fileKey) : item.fileName().trim();
            return new QualFile(fileKey, fileName);
        }).toList();
    }

    private static String keyBaseName(String key) {
        int idx = key.lastIndexOf('/');
        return idx >= 0 && idx < key.length() - 1 ? key.substring(idx + 1) : key;
    }

    static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
