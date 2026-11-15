-- ============================================================================
--  Tài khoản đăng nhập trang quản trị (/admin)
--  Chạy script này một lần trên database trước khi dùng chức năng đăng nhập.
--
--  Mật khẩu lưu dạng PBKDF2WithHmacSHA256:
--     pbkdf2$<iterations>$<saltBase64>$<hashBase64>
--  (xem com.tdk.news.security.PasswordService)
--
--  Tài khoản mặc định: admin / admin123  → NÊN ĐỔI MẬT KHẨU SAU KHI TRIỂN KHAI.
-- ============================================================================

CREATE TABLE IF NOT EXISTS "Users" (
    "Id"           BIGSERIAL PRIMARY KEY,
    "Username"     VARCHAR(100) NOT NULL,
    "PasswordHash" VARCHAR(255) NOT NULL,
    "DisplayName"  VARCHAR(200),
    "Role"         VARCHAR(50)  NOT NULL DEFAULT 'Admin',
    "CreatedAt"    TIMESTAMP    NOT NULL DEFAULT now()
);

-- Username không phân biệt hoa/thường.
CREATE UNIQUE INDEX IF NOT EXISTS ix_users_username_lower ON "Users" (lower("Username"));

-- Tài khoản mặc định admin / admin123 (chỉ chèn nếu chưa có).
INSERT INTO "Users" ("Username", "PasswordHash", "DisplayName", "Role")
SELECT 'admin',
       'pbkdf2$120000$MlCp4Lv+72qlIYT5rvOgoQ==$a+3uKdtVjbpVZci3hBvbHz/LigjLrBfBhjoXR3ZFIZo=',
       'Quản trị viên',
       'Admin'
WHERE NOT EXISTS (SELECT 1 FROM "Users" WHERE lower("Username") = 'admin');

-- Đổi mật khẩu: tạo hash mới rồi UPDATE.
--   (cách nhanh) chạy:  java GenHash.java <mat-khau-moi>
--   rồi:
-- UPDATE "Users" SET "PasswordHash" = '<chuoi-hash-moi>' WHERE lower("Username") = 'admin';
