package com.tdk.news.model;

/** Tài khoản đăng nhập trang quản trị (bảng "Users" trong PostgreSQL). */
public class AdminUser {

    private final Long id;
    private final String username;
    private final String passwordHash;
    private final String displayName;
    private final String role;

    public AdminUser(Long id, String username, String passwordHash, String displayName, String role) {
        this.id = id;
        this.username = username;
        this.passwordHash = passwordHash;
        this.displayName = displayName;
        this.role = role;
    }

    public Long getId() { return id; }
    public String getUsername() { return username; }
    public String getPasswordHash() { return passwordHash; }
    public String getDisplayName() { return displayName; }
    public String getRole() { return role; }
}
