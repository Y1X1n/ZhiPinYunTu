package com.zhipinyuntu.talent.inventory.core.model;

public record PositionInfo(long id, String positionCode, String positionName, Long orgId,
                           String jobFamily, boolean isKeyPosition, int minSuccessors) {
}
