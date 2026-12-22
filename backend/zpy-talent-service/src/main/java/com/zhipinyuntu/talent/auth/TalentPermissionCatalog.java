package com.zhipinyuntu.talent.auth;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class TalentPermissionCatalog {

    public static final String COACH_DASHBOARD = "coach:dashboard";
    public static final String COACH_PRACTICE = "coach:practice";
    public static final String COACH_VIEW_SELF = "coach:view_self";
    public static final String COACH_REVIEW_ORG = "coach:review_org";
    public static final String COACH_REVIEW_ALL = "coach:review_all";
    public static final String COACH_REVIEW_FEEDBACK = "coach:review_feedback";
    public static final String KB_VIEW = "kb:view";
    public static final String KB_MANAGE = "kb:manage";
    public static final String KB_PUBLISH = "kb:publish";
    public static final String INV_VIEW = "inv:view";
    public static final String INV_IMPORT = "inv:import";
    public static final String INV_CALIBRATE = "inv:calibrate";
    public static final String INV_SUBMIT = "inv:submit";
    public static final String INV_APPROVE = "inv:approve";
    public static final String INV_EXPORT = "inv:export";
    public static final String DEV_VIEW = "dev:view";
    public static final String DEV_WISH_SELF = "dev:wish_self";
    public static final String DEV_WISH_VIEW = "dev:wish_view";
    public static final String DEV_DRAFT = "dev:draft";
    public static final String DEV_CONFIRM = "dev:confirm";
    public static final String DEV_EXPORT = "dev:export";
    public static final String TALENT_MEMBER_MANAGE = "talent:member_manage";
    public static final String TALENT_AUDIT_VIEW = "talent:audit_view";

    public static final List<String> PERMISSION_CODES = List.of(
            COACH_DASHBOARD,
            COACH_PRACTICE, COACH_VIEW_SELF, COACH_REVIEW_ORG, COACH_REVIEW_ALL, COACH_REVIEW_FEEDBACK,
            KB_VIEW, KB_MANAGE, KB_PUBLISH,
            INV_VIEW, INV_IMPORT, INV_CALIBRATE, INV_SUBMIT, INV_APPROVE, INV_EXPORT,
            DEV_VIEW, DEV_WISH_SELF, DEV_WISH_VIEW, DEV_DRAFT, DEV_CONFIRM, DEV_EXPORT,
            TALENT_MEMBER_MANAGE, TALENT_AUDIT_VIEW);

    private TalentPermissionCatalog() {
    }

    public static boolean isValidPermission(String code) {
        return code != null && PERMISSION_CODES.contains(code);
    }

    public static Set<String> defaultPermissionsFor(String roleCode) {
        Set<String> set = new LinkedHashSet<>(List.of(COACH_DASHBOARD, COACH_PRACTICE, COACH_VIEW_SELF, KB_VIEW));
        if (roleCode == null) {
            return Set.copyOf(set);
        }
        return switch (roleCode) {
            case "HR_MANAGER" -> {
                set.addAll(List.of(COACH_REVIEW_ORG, COACH_REVIEW_ALL, COACH_REVIEW_FEEDBACK,
                        KB_MANAGE, KB_PUBLISH,
                        INV_VIEW, INV_IMPORT, INV_CALIBRATE, INV_SUBMIT, INV_EXPORT,
                        DEV_VIEW, DEV_WISH_SELF, DEV_WISH_VIEW, DEV_DRAFT, DEV_CONFIRM, DEV_EXPORT,
                        TALENT_MEMBER_MANAGE, TALENT_AUDIT_VIEW));
                yield Set.copyOf(set);
            }
            case "BIZ_MANAGER" -> {
                set.addAll(List.of(COACH_REVIEW_ORG,
                        INV_VIEW, INV_IMPORT, INV_CALIBRATE, INV_SUBMIT, INV_EXPORT,
                        DEV_VIEW, DEV_WISH_SELF, DEV_WISH_VIEW, DEV_DRAFT, DEV_CONFIRM, DEV_EXPORT));
                yield Set.copyOf(set);
            }
            case "REVIEWER" -> {
                set.addAll(List.of(INV_VIEW, INV_APPROVE, INV_EXPORT, TALENT_AUDIT_VIEW));
                yield Set.copyOf(set);
            }
            case "INTERVIEWER" -> {
                set.add(DEV_WISH_SELF);
                yield Set.copyOf(set);
            }
            default -> Set.copyOf(set);
        };
    }
}
