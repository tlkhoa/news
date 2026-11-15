package com.tdk.news.repository;

import com.tdk.news.model.AdminUser;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Truy vấn bảng "Users" (tài khoản đăng nhập trang quản trị).
 * Bảng này do script database/add-users-and-admin-login.sql tạo ra.
 */
@Repository
public class UserRepository {

    private static final Logger log = LoggerFactory.getLogger(UserRepository.class);

    private static final String SELECT_USER =
            "SELECT \"Id\", \"Username\", \"PasswordHash\", \"DisplayName\", \"Role\" FROM \"Users\"";

    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Tìm tài khoản theo username (không phân biệt hoa/thường). */
    public Optional<AdminUser> findByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        try {
            List<AdminUser> list = jdbc.query(
                    SELECT_USER + " WHERE lower(\"Username\") = lower(?) LIMIT 1",
                    (rs, rowNum) -> new AdminUser(
                            rs.getLong("Id"),
                            rs.getString("Username"),
                            rs.getString("PasswordHash"),
                            rs.getString("DisplayName"),
                            rs.getString("Role")),
                    username.trim());
            return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
        } catch (DataAccessException e) {
            // Chưa chạy script tạo bảng "Users" → coi như không có tài khoản nào.
            log.error("[USER] Không truy vấn được bảng \"Users\": {}", e.getMessage());
            return Optional.empty();
        }
    }
}
