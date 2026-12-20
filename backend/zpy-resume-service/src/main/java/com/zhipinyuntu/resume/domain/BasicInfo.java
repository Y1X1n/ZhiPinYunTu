package com.zhipinyuntu.resume.domain;

/**
 * 简历基本信息（M1_CONTRACTS §5）。
 *
 * @author zhipinyuntu
 */
public class BasicInfo {

    private String name;
    private String phone;
    private String email;
    private String gender;
    private String birthday;

    public BasicInfo() {
    }

    public BasicInfo(String name, String phone, String email, String gender, String birthday) {
        this.name = name;
        this.phone = phone;
        this.email = email;
        this.gender = gender;
        this.birthday = birthday;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getPhone() {
        return phone;
    }

    public void setPhone(String phone) {
        this.phone = phone;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getGender() {
        return gender;
    }

    public void setGender(String gender) {
        this.gender = gender;
    }

    public String getBirthday() {
        return birthday;
    }

    public void setBirthday(String birthday) {
        this.birthday = birthday;
    }
}
