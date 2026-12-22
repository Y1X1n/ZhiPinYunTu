package com.zhipinyuntu.talent.auth;

public interface TenantCompanyResolver {

    record TenantCompanyInfo(long companyId, String myRole) {
        public boolean isOwner() {
            return "OWNER".equals(myRole);
        }
    }

    TenantCompanyInfo resolveMine();
}
