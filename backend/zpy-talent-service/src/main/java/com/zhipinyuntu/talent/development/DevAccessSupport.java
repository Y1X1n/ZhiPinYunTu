package com.zhipinyuntu.talent.development;

import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.talent.auth.TalentAccessGuard;
import com.zhipinyuntu.talent.auth.TalentContext;
import com.zhipinyuntu.talent.development.model.DevModels.EmployeeInfo;
import com.zhipinyuntu.talent.development.repository.DevRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DEVELOPMENT 服务公共守卫与事务辅助。
 */
public final class DevAccessSupport {

    private DevAccessSupport() {
    }

    public static TransactionTemplate txTemplate(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

    public static void requireOrgScope(TalentContext ctx, Long orgId) {
        if (!ctx.canAccessOrg(orgId)) {
            throw new BizException(CommonErrorCode.FORBIDDEN, "超出当前角色的数据权限范围");
        }
    }

    /**
     * 在跨角色聚合接口中尝试获取某权限点的独立数据范围；无该权限（20003）返回 null，
     * 其它业务异常（如 20001/43001）原样抛出。
     */
    public static TalentContext tryRequire(TalentAccessGuard guard, String permission) {
        try {
            return guard.require(permission);
        } catch (BizException ex) {
            if (ex.getCode() == CommonErrorCode.FORBIDDEN.code()) {
                return null;
            }
            throw ex;
        }
    }

    public static EmployeeInfo requireEmployeeInCompany(DevRepository repository, long companyId, long employeeId) {
        EmployeeInfo emp = repository.findEmployee(companyId, employeeId);
        if (emp == null) {
            throw new BizException(CommonErrorCode.PARAM_INVALID, "员工档案不存在或不属于本企业");
        }
        return emp;
    }
}
