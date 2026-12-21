package com.zhipinyuntu.notify.domain;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NotificationCategory 单测：5 类固定顺序与展示文案、classify 契约规则、from 严格解析。
 */
class NotificationCategoryTest {

    @Test
    void values_fiveFixedCategoriesInContractOrder() {
        assertThat(Arrays.stream(NotificationCategory.values()).map(Enum::name).toList())
                .containsExactly("APPLICATION", "OFFER", "MESSAGE", "COMPANY", "SYSTEM");
        assertThat(NotificationCategory.APPLICATION.displayName()).isEqualTo("投递与面试");
        assertThat(NotificationCategory.APPLICATION.description()).isEqualTo("投递进展、面试邀约/报告");
        assertThat(NotificationCategory.OFFER.displayName()).isEqualTo("Offer 与入职");
        assertThat(NotificationCategory.MESSAGE.displayName()).isEqualTo("沟通消息");
        assertThat(NotificationCategory.COMPANY.displayName()).isEqualTo("企业与职位");
        assertThat(NotificationCategory.COMPANY.description()).isEqualTo("企业认证、职位审核、招聘会、成员");
        assertThat(NotificationCategory.SYSTEM.displayName()).isEqualTo("平台与系统");
        assertThat(NotificationCategory.SYSTEM.description()).isEqualTo("违规警告、其他");
    }

    @Test
    void classify_offerPrefix_mapsToOffer() {
        assertThat(NotificationCategory.classify("OFFER_SENT")).isEqualTo(NotificationCategory.OFFER);
        assertThat(NotificationCategory.classify("OFFER_ACCEPTED")).isEqualTo(NotificationCategory.OFFER);
        assertThat(NotificationCategory.classify("OFFER_")).isEqualTo(NotificationCategory.OFFER);
    }

    @Test
    void classify_offerWithoutUnderscoreIsNotOffer() {
        assertThat(NotificationCategory.classify("OFFER")).isEqualTo(NotificationCategory.SYSTEM);
    }

    @Test
    void classify_chatMessageExactly_mapsToMessage() {
        assertThat(NotificationCategory.classify("CHAT_MESSAGE")).isEqualTo(NotificationCategory.MESSAGE);
    }

    @Test
    void classify_otherMessageTypes_fallBackToSystem() {
        assertThat(NotificationCategory.classify("MESSAGE_PUSH")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify("CHAT_MESSAGE_READ")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify("CHAT")).isEqualTo(NotificationCategory.SYSTEM);
    }

    @Test
    void classify_applicationInterviewInvitePrefixes_mapToApplication() {
        assertThat(NotificationCategory.classify("APPLICATION_STATUS")).isEqualTo(NotificationCategory.APPLICATION);
        assertThat(NotificationCategory.classify("APPLICATION_SUBMITTED")).isEqualTo(NotificationCategory.APPLICATION);
        assertThat(NotificationCategory.classify("INTERVIEW_INVITE")).isEqualTo(NotificationCategory.APPLICATION);
        assertThat(NotificationCategory.classify("INTERVIEW_REPORT_READY")).isEqualTo(NotificationCategory.APPLICATION);
        assertThat(NotificationCategory.classify("INVITE_CANCELLED")).isEqualTo(NotificationCategory.APPLICATION);
    }

    @Test
    void classify_companyJobFairMemberPrefixes_mapToCompany() {
        assertThat(NotificationCategory.classify("COMPANY_AUDIT")).isEqualTo(NotificationCategory.COMPANY);
        assertThat(NotificationCategory.classify("COMPANY_APPROVED")).isEqualTo(NotificationCategory.COMPANY);
        assertThat(NotificationCategory.classify("JOB_REVIEW")).isEqualTo(NotificationCategory.COMPANY);
        assertThat(NotificationCategory.classify("JOB_OFFLINE")).isEqualTo(NotificationCategory.COMPANY);
        assertThat(NotificationCategory.classify("FAIR_OPEN")).isEqualTo(NotificationCategory.COMPANY);
        assertThat(NotificationCategory.classify("MEMBER_JOINED")).isEqualTo(NotificationCategory.COMPANY);
    }

    @Test
    void classify_platformWarningAndUnknownAndNull_mapToSystem() {
        assertThat(NotificationCategory.classify("PLATFORM_WARNING")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify("SYSTEM_NOTICE")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify("SOMETHING_ELSE")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify("")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify("   ")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify(null)).isEqualTo(NotificationCategory.SYSTEM);
    }

    @Test
    void classify_caseSensitiveStrictMatching() {
        assertThat(NotificationCategory.classify("offer_sent")).isEqualTo(NotificationCategory.SYSTEM);
        assertThat(NotificationCategory.classify("chat_message")).isEqualTo(NotificationCategory.SYSTEM);
    }

    @Test
    void from_validNames_parsed() {
        assertThat(NotificationCategory.from("APPLICATION")).contains(NotificationCategory.APPLICATION);
        assertThat(NotificationCategory.from(" OFFER ")).contains(NotificationCategory.OFFER);
        assertThat(NotificationCategory.from("MESSAGE")).contains(NotificationCategory.MESSAGE);
        assertThat(NotificationCategory.from("COMPANY")).contains(NotificationCategory.COMPANY);
        assertThat(NotificationCategory.from("SYSTEM")).contains(NotificationCategory.SYSTEM);
    }

    @Test
    void from_invalidNames_empty() {
        assertThat(NotificationCategory.from(null)).isEmpty();
        assertThat(NotificationCategory.from("")).isEmpty();
        assertThat(NotificationCategory.from("application")).isEmpty();
        assertThat(NotificationCategory.from("UNKNOWN")).isEmpty();
        assertThat(NotificationCategory.from("OFFER_SENT")).isEmpty();
    }
}
