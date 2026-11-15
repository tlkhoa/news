package com.tdk.news.controller;

import com.tdk.news.model.AdminUser;
import com.tdk.news.repository.UserRepository;
import com.tdk.news.security.AdminAuthInterceptor;
import com.tdk.news.security.PasswordService;
import java.util.Optional;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Đăng nhập / đăng xuất trang quản trị.
 * Tài khoản lấy từ bảng "Users" trong PostgreSQL (xem database/add-users-and-admin-login.sql).
 */
@Controller
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    /** Thời gian sống của phiên đăng nhập: 8 giờ. */
    private static final int SESSION_TIMEOUT_SECONDS = 8 * 60 * 60;

    private final UserRepository userRepository;
    private final PasswordService passwordService;

    public AuthController(UserRepository userRepository, PasswordService passwordService) {
        this.userRepository = userRepository;
        this.passwordService = passwordService;
    }

    /** Trang đăng nhập. Đã đăng nhập rồi thì vào thẳng trang quản trị. */
    @GetMapping("/login")
    public String loginPage(@RequestParam(required = false) String redirect,
                            @RequestParam(required = false) String logout,
                            HttpServletRequest request,
                            Model model) {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(AdminAuthInterceptor.SESSION_USER) != null) {
            return "redirect:/admin";
        }
        model.addAttribute("pageTitle", "Đăng nhập quản trị");
        model.addAttribute("redirect", redirect);
        if (logout != null) {
            model.addAttribute("message", "Đã đăng xuất.");
        }
        return "login";
    }

    /** Xử lý form đăng nhập: kiểm tra user/password trong DB rồi tạo session. */
    @PostMapping("/login")
    public String doLogin(@RequestParam String username,
                          @RequestParam String password,
                          @RequestParam(required = false) String redirect,
                          HttpServletRequest request,
                          Model model) {
        Optional<AdminUser> found = userRepository.findByUsername(username);
        boolean ok = found.isPresent()
                && passwordService.matches(password, found.get().getPasswordHash());

        if (!ok) {
            log.warn("[AUTH] Đăng nhập thất bại cho user='{}' từ {}",
                    username, request.getRemoteAddr());
            model.addAttribute("pageTitle", "Đăng nhập quản trị");
            model.addAttribute("error", "Sai tên đăng nhập hoặc mật khẩu.");
            model.addAttribute("username", username);
            model.addAttribute("redirect", redirect);
            return "login";
        }

        AdminUser user = found.get();
        // Chống session fixation: huỷ session cũ (nếu có) rồi tạo session mới.
        HttpSession oldSession = request.getSession(false);
        if (oldSession != null) {
            oldSession.invalidate();
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(AdminAuthInterceptor.SESSION_USER, user.getUsername());
        session.setAttribute(AdminAuthInterceptor.SESSION_DISPLAY,
                (user.getDisplayName() == null || user.getDisplayName().isBlank())
                        ? user.getUsername() : user.getDisplayName());
        session.setMaxInactiveInterval(SESSION_TIMEOUT_SECONDS);

        log.info("[AUTH] Đăng nhập thành công: {} ({})", user.getUsername(), request.getRemoteAddr());
        return "redirect:" + safeTarget(redirect);
    }

    /** Đăng xuất: huỷ session rồi quay về trang đăng nhập. */
    @PostMapping("/logout")
    public String logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return "redirect:/login?logout=1";
    }

    /** Chỉ chấp nhận đường dẫn nội bộ, tránh open-redirect qua ?redirect=. */
    private static String safeTarget(String redirect) {
        if (redirect == null || redirect.isBlank()) {
            return "/admin";
        }
        String r = redirect.trim();
        if (!r.startsWith("/") || r.startsWith("//") || r.contains("\\")) {
            return "/admin";
        }
        return r;
    }
}
