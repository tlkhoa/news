package com.tdk.news.security;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Chặn mọi request vào /admin (và /admin/**) khi chưa đăng nhập:
 *  - Request thường (mở trang): redirect sang /login?redirect=...
 *  - Request AJAX (fetch từ trang admin): trả 401 JSON để frontend tự chuyển sang trang đăng nhập.
 */
@Component
public class AdminAuthInterceptor implements HandlerInterceptor {

    /** Session attribute lưu username đang đăng nhập. */
    public static final String SESSION_USER = "ADMIN_USERNAME";
    /** Session attribute lưu tên hiển thị. */
    public static final String SESSION_DISPLAY = "ADMIN_DISPLAY_NAME";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {

        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(SESSION_USER) != null) {
            return true;
        }

        if (isAjax(request)) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"status\":\"unauthenticated\",\"message\":\"Phiên đăng nhập đã hết hạn.\"}");
            return false;
        }

        // Chỉ giữ lại đường dẫn đích khi là GET (POST sau khi login sẽ thành GET → 405).
        String target = "/admin";
        if ("GET".equalsIgnoreCase(request.getMethod())) {
            String uri = request.getRequestURI().substring(request.getContextPath().length());
            String query = request.getQueryString();
            target = (query == null || query.isBlank()) ? uri : uri + "?" + query;
        }

        response.sendRedirect(request.getContextPath() + "/login?redirect="
                + URLEncoder.encode(target, StandardCharsets.UTF_8.name()));
        return false;
    }

    private boolean isAjax(HttpServletRequest request) {
        if (request.getHeader("X-Requested-With") != null) {
            return true;
        }
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("application/json");
    }
}
