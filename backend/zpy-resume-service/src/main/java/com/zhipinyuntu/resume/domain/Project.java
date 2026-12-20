package com.zhipinyuntu.resume.domain;

/**
 * 项目经历（M1_CONTRACTS §5）。
 *
 * @author zhipinyuntu
 */
public class Project {

    private String name;
    private String role;
    private String startDate;
    private String endDate;
    private String description;

    public Project() {
    }

    public Project(String name, String role, String startDate, String endDate, String description) {
        this.name = name;
        this.role = role;
        this.startDate = startDate;
        this.endDate = endDate;
        this.description = description;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getStartDate() {
        return startDate;
    }

    public void setStartDate(String startDate) {
        this.startDate = startDate;
    }

    public String getEndDate() {
        return endDate;
    }

    public void setEndDate(String endDate) {
        this.endDate = endDate;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }
}
