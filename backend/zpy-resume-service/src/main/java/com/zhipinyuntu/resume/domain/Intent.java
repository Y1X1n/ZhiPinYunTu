package com.zhipinyuntu.resume.domain;

/**
 * 求职意向（M1_CONTRACTS §5）。
 *
 * @author zhipinyuntu
 */
public class Intent {

    private String expectedCity;
    private String expectedCategory;
    private Integer expectedSalaryMin;
    private Integer expectedSalaryMax;
    private String workType;

    public Intent() {
    }

    public Intent(String expectedCity, String expectedCategory, Integer expectedSalaryMin,
                  Integer expectedSalaryMax, String workType) {
        this.expectedCity = expectedCity;
        this.expectedCategory = expectedCategory;
        this.expectedSalaryMin = expectedSalaryMin;
        this.expectedSalaryMax = expectedSalaryMax;
        this.workType = workType;
    }

    public String getExpectedCity() {
        return expectedCity;
    }

    public void setExpectedCity(String expectedCity) {
        this.expectedCity = expectedCity;
    }

    public String getExpectedCategory() {
        return expectedCategory;
    }

    public void setExpectedCategory(String expectedCategory) {
        this.expectedCategory = expectedCategory;
    }

    public Integer getExpectedSalaryMin() {
        return expectedSalaryMin;
    }

    public void setExpectedSalaryMin(Integer expectedSalaryMin) {
        this.expectedSalaryMin = expectedSalaryMin;
    }

    public Integer getExpectedSalaryMax() {
        return expectedSalaryMax;
    }

    public void setExpectedSalaryMax(Integer expectedSalaryMax) {
        this.expectedSalaryMax = expectedSalaryMax;
    }

    public String getWorkType() {
        return workType;
    }

    public void setWorkType(String workType) {
        this.workType = workType;
    }
}
