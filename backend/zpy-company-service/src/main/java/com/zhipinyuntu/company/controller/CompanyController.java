package com.zhipinyuntu.company.controller;

import com.zhipinyuntu.common.auth.PublicApi;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.company.dto.CompanyPublicResponse;
import com.zhipinyuntu.company.dto.CompanyResponse;
import com.zhipinyuntu.company.dto.FileUploadResponse;
import com.zhipinyuntu.company.dto.UpdateCompanyRequest;
import com.zhipinyuntu.company.service.CompanyFileService;
import com.zhipinyuntu.company.service.CompanyService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 企业认证接口（HR-ENT-01 ~ HR-ENT-04 / 企业主页公开接口，M1_CONTRACTS §2 `/api/company`）。
 *
 * <p>HR 接口要求 role=HR（不符合 20003）；公开接口标注 {@link PublicApi} 免登录。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/api/company")
public class CompanyController {

    private final CompanyService companyService;
    private final CompanyFileService companyFileService;

    public CompanyController(CompanyService companyService, CompanyFileService companyFileService) {
        this.companyService = companyService;
        this.companyFileService = companyFileService;
    }

    /**
     * 上传企业资质文件（HR-ENT-02）：multipart {@code file}（jpg/jpeg/png/pdf，≤10MB）；
     * 存 S3 key {@code company/cert/{uuid}.{ext}}；返回 {@code {fileKey, fileName}}。
     * 类型不符 60001，超限 60005，上传失败 60004。
     */
    @PostMapping("/files")
    public Result<FileUploadResponse> uploadFile(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        Roles.requireHr();
        return Result.ok(companyFileService.uploadQualFile(file));
    }

    /**
     * 查询自己的公司（HR-ENT-02 / 03）：返回公司对象；无则 data=null。
     */
    @GetMapping("/companies/mine")
    public Result<CompanyResponse> getMine() {
        return Result.ok(companyService.getMine(Roles.requireHr()));
    }

    /**
     * 新建 / 更新自己的公司（HR-ENT-02）：仅 DRAFT / REJECTED 可改（否则 30005）；
     * body {@code {name*, creditCode, industry, scale, city, address, description, logoUrl?, qualFiles?}}。
     */
    @PutMapping("/companies/mine")
    public Result<CompanyResponse> saveMine(@Valid @RequestBody UpdateCompanyRequest request) {
        return Result.ok(companyService.saveMine(Roles.requireHr(), request));
    }

    /**
     * 提交企业认证（HR-ENT-03）：REVIEWING→30002、APPROVED→30005、资料/资质不全→30004；
     * 成功后置 REVIEWING 并写 company_audits(SUBMIT)。
     */
    @PostMapping("/companies/mine/submit")
    public Result<CompanyResponse> submitMine() {
        return Result.ok(companyService.submitMine(Roles.requireHr()));
    }

    /**
     * 企业主页（公开，HR-ENT-04）：仅 APPROVED 可见，否则 30003；
     * 返回 {@code {id,name,industry,scale,city,address,description,logoUrl}}。
     */
    @PublicApi
    @GetMapping("/companies/{id}")
    public Result<CompanyPublicResponse> getPublicCompany(@PathVariable("id") long id) {
        return Result.ok(companyService.getPublicCompany(id));
    }
}
