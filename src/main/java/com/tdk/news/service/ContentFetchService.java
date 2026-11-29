package com.tdk.news.service;

import com.tdk.news.repository.ArticleRepository;
import com.tdk.news.service.ArticleContentExtractor;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Dịch vụ lazy-load toàn văn bài viết (chiến thuật hybrid).
 *
 * Luồng:
 *   1. Lần đầu mở bài: nếu Content == null hoặc ContentFetchedAt == null → app GET HTML từ Url,
 *      trích xuất phần文章 chính, rồi lưu vào cột "Content" + "ContentFetchedAt".
 *   2. Lần sau mở cùng bài: nếu Content đã có và ContentFetchedAt không null → lấy trực tiếp từ DB,
 *      không gọi lại mạng.
 *
 * Không phụ thuộc thư viện ngoài JDK (HttpURLConnection + regex) để build được trong môi trường
 * không có Maven central.
 */
@Service
@Transactional
public class ContentFetchService {

    private static final int HTTP_TIMEOUT_MS = 10_000;
    private static final int MAX_RESPONSE_BYTES = 2_000_000; // 2 MB
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    // Các thẻ/xu hướng cần loại bỏ (quảngardt, thanh điều hướng, ...).
    private static final String[] REMOVE_TAGS = {
        "script", "style", "noscript", "iframe", "svg",
        "nav", "header", "footer", "aside",
        "button", "input", "form"
    };

    private static final Pattern SCRIPT_STYLE_PATTERN = Pattern.compile(
        "<(script|style|noscript)[\\s\\S]*?</\\1>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]+>");
    private static final Pattern BODY_PATTERN = Pattern.compile(
        "<body[\\s\\S]*?</body>", Pattern.CASE_INSENSITIVE);
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");

    // Đoạn quảng cáo/kết bài hay gặp trên một số báo (VietnamNet dùng CDN mediacdn.vn):
    // từ thẻ <img> đầu tiên có src chứa mediacdn.vn đến hết câu "Chúc bạn đọc báo vui vẻ!".
    private static final Pattern IMG_TRAILER_PATTERN = Pattern.compile(
        "<img\\b[^>]*?\\bsrc=[\"']([^\"']*mediacdn\\.vn[^\"']*)[\"'][^>]*>",
        Pattern.CASE_INSENSITIVE);
    private static final List<Pattern> END_MARKER_PATTERNS = List.of(
        Pattern.compile(Pattern.quote("Chúc bạn đọc báo vui vẻ!"), Pattern.CASE_INSENSITIVE)
    );
    private static final List<Pattern> END_MARKER_PATTERNS1 = List.of(
            Pattern.compile(Pattern.quote("trên Google tìm kiếm. Xem hướng dẫn"), Pattern.CASE_INSENSITIVE)
    );

    // Từ khóa class/id đánh dấu các khối KHÔNG phải nội dung bài (liên quan, quảng cáo, bình luận, sidebar...).
    private static final String[] NON_CONTENT_KEYWORDS = {
        "related", "side-bar", "sidebar", "widget", "advertisement", "ad-",
        "banner-ad", "ad-banner", "comment", "comments", "share", "social",
        "breadcrumb", "navigation", "menu", "author-bio", "about-author",
        "tags", "newsletter", "more-from", "read-also", "xem-them", "bai-lien-quan"
    };
    private static final Pattern NON_CONTENT_BLOCK_PATTERN = Pattern.compile(
        "<(div|section|article|main)[\\s\\S]*?(?:class|id)=\"[^\"]*("
        + String.join("|", NON_CONTENT_KEYWORDS) + ")[^\"]*\"[\\s\\S]*?</\\1>",
        Pattern.CASE_INSENSITIVE);

    private final ArticleRepository articleRepository;
    private final ArticleContentExtractor articleContentExtractor;

    public ContentFetchService(ArticleRepository articleRepository,
                               ArticleContentExtractor articleContentExtractor) {
        this.articleRepository = articleRepository;
        this.articleContentExtractor = articleContentExtractor;
    }

    /**
     * Lấy toàn văn của bài viết theo id.
     * Nếu DB chưa có nội dung (Content rỗng hoặc ContentFetchedAt null) → fetch từ Url, lưu DB, rồi trả về.
     * Nếu DB đã có → trả về nội dung đã lưu.
     *
     * @return nội dung toàn văn (đã làm sạch), hoặc null nếu không lấy được.
     */
    public String fetchContent(Long id) {
        return fetchContent(id, false);
    }

    /**
     * Lấy toàn văn của bài viết theo id.
     * Nếu force=true → bỏ qua nội dung đã lưu trong DB, fetch lại từ URL và ghi đè.
     * Nếu force=false → nếu DB đã có nội dung → trả về luôn, không gọi mạng.
     */
    public String fetchContent(Long id, boolean force) {
        var articleOpt = articleRepository.findById(id);
        if (articleOpt.isEmpty()) {
            return null;
        }

        var article = articleOpt.get();
        String content = article.getContent();
        LocalDateTime fetchedAt = article.getContentFetchedAt();

        if (!force && content != null && !content.isBlank() && fetchedAt != null) {
            // Đã có nội dung trong DB → trả về luôn, không gọi mạng.
            return cleanForDisplay(content);
        }

        String url = article.getUrl();
        if (url == null || url.isBlank()) {
            System.err.println("[ContentFetch] id=" + id + " url trống");
            return null;
        }

        System.err.println("[ContentFetch] id=" + id + " force=" + force + " url=" + url);

        try {
            String html = fetchHtml(url);
            if (html == null || html.isBlank()) {
                System.err.println("[ContentFetch] id=" + id + " fetchHtml trả về null/blank");
                return null;
            }
            System.err.println("[ContentFetch] id=" + id + " fetchHtml OK, length=" + html.length());

            // Dùng cùng phương pháp trích xuất với chức năng cập nhật danh sách tin tức (ArticleContentExtractor / Jsoup)
            URL pageUrl = new URL(url);
            ArticleContentExtractor.ExtractedArticle extracted = articleContentExtractor.extract(html, pageUrl);
            if (extracted == null || extracted.textLength < 200) {
                System.err.println("[ContentFetch] id=" + id + " extractor trả về null/quá ngắn (textLength="
                        + (extracted == null ? 0 : extracted.textLength) + ")");
                return null;
            }

            String contentToStore = extracted.html == null ? "" : extracted.html.trim();
            System.err.println("[ContentFetch] id=" + id + " extractor OK, textLength=" + extracted.textLength
                    + ", images=" + extracted.imageCount + ", hero=" + extracted.heroImageUrl);

            // Lưu vào DB để lần sau không cần fetch lại.
            articleRepository.updateContent(id, contentToStore, LocalDateTime.now());
            return contentToStore;
        } catch (Exception e) {
            System.err.println("[ContentFetch] Lỗi fetch nội dung id=" + id + " url=" + url + " | " + e.getMessage());
            return null;
        }
    }

    /** Fetch HTML từ URL, tự giải nén gzip/deflate nếu server nén phản hồi. */
    private String fetchHtml(String urlStr) throws IOException {
        URL url = new URL(urlStr);
        HttpURLConnection con = (HttpURLConnection) url.openConnection();
        con.setRequestMethod("GET");
        con.setRequestProperty("User-Agent", USER_AGENT);
        con.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.7");
        con.setRequestProperty("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8,en;q=0.7");
        // Báo cho server biết chúng ta chấp nhận dữ liệu nén (không yêu cầu br vì JDK thuần không giải nén Brotli)
        con.setRequestProperty("Accept-Encoding", "gzip, deflate, identity");
        con.setRequestProperty("Cache-Control", "no-cache");
        con.setRequestProperty("Pragma", "no-cache");
        con.setRequestProperty("Connection", "keep-alive");
        con.setRequestProperty("Upgrade-Insecure-Requests", "1");
        con.setRequestProperty("Sec-Fetch-Dest", "document");
        con.setRequestProperty("Sec-Fetch-Mode", "navigate");
        con.setRequestProperty("Sec-Fetch-Site", "none");
        con.setRequestProperty("Sec-Fetch-User", "?1");
        con.setRequestProperty("sec-ch-ua", "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"");
        con.setRequestProperty("sec-ch-ua-mobile", "?0");
        con.setRequestProperty("sec-ch-ua-platform", "\"Windows\"");
        try {
            con.setRequestProperty("Referer", url.getProtocol() + "://" + url.getHost() + "/");
        } catch (Exception ignore) {
            // Bỏ qua nếu không dựng được Referer
        }
        con.setConnectTimeout(HTTP_TIMEOUT_MS);
        con.setReadTimeout(HTTP_TIMEOUT_MS);
        con.setInstanceFollowRedirects(true);

        int code = con.getResponseCode();
        if (code < 200 || code >= 400) {
            // Một số trang (vd: RFI) chặn Java HTTP client bằng WAF/TLS fingerprint.
            // Thử fallback bằng Java HttpClient (giống curl), rồi OkHttp trước khi bỏ cuộc.
            if (code == 403 || code == 401 || code == 429) {
                System.err.println("[ContentFetch] HTTP " + code + " khi fetch " + urlStr + ", thử fallback HttpClient");
                String fallback = fetchHtmlWithHttpClient(urlStr);
                if (fallback == null || fallback.isBlank()) {
                    System.err.println("[ContentFetch] thử fallback OkHttp url=" + urlStr);
                    fallback = fetchHtmlWithOkHttp(urlStr);
                }
                if (fallback != null && !fallback.isBlank()) {
                    return fallback;
                }
            }
            throw new IOException("HTTP " + code);
        }

        String contentEncoding = con.getHeaderField("Content-Encoding");
        InputStream rawInput = con.getInputStream();
        InputStream decodedInput = rawInput;

        if (contentEncoding != null) {
            String encoding = contentEncoding.toLowerCase(Locale.ROOT);
            String[] encodings = encoding.split(",");
            // Giải mã theo thứ tự ngược (theo tiêu chuẩn HTTP)
            for (int i = encodings.length - 1; i >= 0; i--) {
                String item = encodings[i].trim();
                if (item.isEmpty() || "identity".equals(item)) {
                    continue;
                }
                if ("gzip".equals(item) || "x-gzip".equals(item)) {
                    decodedInput = new GZIPInputStream(decodedInput);
                } else if ("deflate".equals(item)) {
                    decodedInput = new InflaterInputStream(decodedInput);
                } else {
                    throw new IOException("Unsupported Content-Encoding: " + item);
                }
            }
        }

        // Giới hạn kích thước phản hồi để tránh tấn công bởi dữ liệu quá lớn
        final int MAX_BYTES = MAX_RESPONSE_BYTES;
        InputStream limitedInput = new FilterInputStream(decodedInput) {
            private int total = 0;

            @Override
            public int read() throws IOException {
                int value = super.read();
                if (value != -1) {
                    total++;
                    if (total > MAX_BYTES) {
                        throw new IOException("Response exceeds " + MAX_BYTES + " bytes");
                    }
                }
                return value;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) {
                    return 0;
                }
                int remaining = MAX_BYTES - total;
                int n = super.read(b, off, Math.min(len, remaining + 1));
                if (n == -1) {
                    return -1;
                }
                total += n;
                if (total > MAX_BYTES) {
                    throw new IOException("Response exceeds " + MAX_BYTES + " bytes");
                }
                return n;
            }
        };

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(limitedInput, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int read;
            while ((read = reader.read(buf)) != -1) {
                sb.append(buf, 0, read);
            }
            return sb.toString();
        } finally {
            con.disconnect();
        }
    }

        /**
     * Fallback dùng Java 11 HttpClient, cấu hình tối giản giống curl để tăng khả năng qua WAF.
     */
    private String fetchHtmlWithHttpClient(String urlStr) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_2)
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofMillis(HTTP_TIMEOUT_MS))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(urlStr))
                    .timeout(Duration.ofMillis(HTTP_TIMEOUT_MS))
                    .header("User-Agent", "curl/8.4.0")
                    .header("Accept", "*/*")
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            int code = resp.statusCode();
            if (code < 200 || code >= 400) {
                System.err.println("[ContentFetch] HttpClient fallback HTTP " + code + " url=" + urlStr);
                return null;
            }
            byte[] body = resp.body() == null ? new byte[0] : resp.body();
            if (body.length > MAX_RESPONSE_BYTES) {
                throw new IOException("Response exceeds " + MAX_RESPONSE_BYTES + " bytes");
            }
            String contentEncoding = resp.headers().firstValue("Content-Encoding").orElse(null);
            InputStream decoded = new java.io.ByteArrayInputStream(body);
            if (contentEncoding != null) {
                String encoding = contentEncoding.toLowerCase(Locale.ROOT);
                String[] encodings = encoding.split(",");
                for (int i = encodings.length - 1; i >= 0; i--) {
                    String item = encodings[i].trim();
                    if (item.isEmpty() || "identity".equals(item)) continue;
                    if ("gzip".equals(item) || "x-gzip".equals(item)) {
                        decoded = new GZIPInputStream(decoded);
                    } else if ("deflate".equals(item)) {
                        decoded = new InflaterInputStream(decoded);
                    } else {
                        System.err.println("[ContentFetch] HttpClient fallback unsupported encoding: " + item);
                        return null;
                    }
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            int total = 0;
            try (InputStream in = decoded) {
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_RESPONSE_BYTES) {
                        throw new IOException("Response exceeds " + MAX_RESPONSE_BYTES + " bytes");
                    }
                    bos.write(buf, 0, n);
                }
            }
            return bos.toString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.err.println("[ContentFetch] HttpClient fallback lỗi url=" + urlStr + " | " + e.getMessage());
            return null;
        }
    }

    /**
     * Fallback dùng OkHttp với header tối giản giống curl.
     */
    private String fetchHtmlWithOkHttp(String urlStr) {
        try {
            OkHttpClient client = new OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(Duration.ofMillis(HTTP_TIMEOUT_MS))
                    .readTimeout(Duration.ofMillis(HTTP_TIMEOUT_MS))
                    .build();
            Request request = new Request.Builder()
                    .url(urlStr)
                    .header("User-Agent", "curl/8.4.0")
                    .header("Accept", "*/*")
                    .get()
                    .build();
            try (Response resp = client.newCall(request).execute()) {
                int code = resp.code();
                if (code < 200 || code >= 400) {
                    System.err.println("[ContentFetch] OkHttp fallback HTTP " + code + " url=" + urlStr);
                    return null;
                }
                byte[] body = resp.body() == null ? new byte[0] : resp.body().bytes();
                if (body.length > MAX_RESPONSE_BYTES) {
                    throw new IOException("Response exceeds " + MAX_RESPONSE_BYTES + " bytes");
                }
                return new String(body, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            System.err.println("[ContentFetch] OkHttp fallback lỗi url=" + urlStr + " | " + e.getMessage());
            return null;
        }
    }

/**
     * Trích xuất phần文章 chính từ HTML bằng regex (không dùng Jsoup).
     * Chiến thuật:
     *   1. Loại bỏ script/style/noscript và các thẻ không cần.
     *   2. Ưu tiên thẻ <article>, sau đó <main>, fallback lấy phần tử có văn bản dài nhất.
     *   3. Loại bỏ các thẻ HTML còn lại, giữ lại cấu trúc đoạn văn cơ bản.
     */
    private String extractMainContent(String html) {
        // Bước 1: xóa script, style, noscript cùng nội dung bên trong.
        String cleaned = SCRIPT_STYLE_PATTERN.matcher(html).replaceAll("");

        // Bước 2: xóa toàn bộ các khối không phải nội dung bài (theo thẻ).
        for (String tag : REMOVE_TAGS) {
            cleaned = cleaned.replaceAll("(?i)<" + tag + "[\\s\\S]*?</" + tag + ">", "");
            cleaned = cleaned.replaceAll("(?i)</?" + tag + "[^>]*>", "");
        }

        // Bước 3: xóa các khối đánh dấu là phụ (bài liên quan, quảng cáo, bình luận, sidebar...).
        cleaned = NON_CONTENT_BLOCK_PATTERN.matcher(cleaned).replaceAll("");

        // Bước 4: chọn vùng chứa nội dung chính.
        //   Ưu tiên thẻ <article>, sau đó <main>. Nếu có nhiều khối, lấy khối có văn bản dài nhất
        //   (tránh bị bẫy vào thẻ <article> nhỏ của khổ bài liên quan bên cạnh).
        String mainHtml = pickLargestBlock(cleaned, "article", "main");

        if (mainHtml == null || stripTags(mainHtml).length() < 200) {
            // Fallback: lấy toàn bộ body (đã được xóa các khối phụ ở trên).
            Matcher body = BODY_PATTERN.matcher(cleaned);
            mainHtml = body.find() ? body.group() : cleaned;
        }

        // Bước 5: chuyển HTML sang văn bản có cấu trúc đơn giản.
        String text = toReadableText(mainHtml);
        return WHITESPACE_PATTERN.matcher(text).replaceAll(" ").trim();
    }

    /**
     * Tìm tất cả các khối của các thẻ cho trước, trả về khối có văn bản sạch dài nhất.
     * Dùng để chọn <article> hay <main> chứa bài viết chính thay vì khối con nhỏ bên cạnh.
     */
    private String pickLargestBlock(String html, String... tags) {
        String best = null;
        int bestLen = -1;
        for (String tag : tags) {
            Pattern p = Pattern.compile("<" + tag + "[\\s\\S]*?</" + tag + ">", Pattern.CASE_INSENSITIVE);
            Matcher m = p.matcher(html);
            while (m.find()) {
                String block = m.group();
                int len = stripTags(block).replaceAll("\\s+", " ").trim().length();
                if (len > bestLen) {
                    bestLen = len;
                    best = block;
                }
            }
        }
        return best;
    }

    /** Chuyển HTML sang văn bản có cấu trúc (giữ ngắt dòng cho p, br, h1-h6...). */
    private static String toReadableText(String html) {
        // Thay các thẻ khối bằng ký tự ngắt dòng.
        String s = html
            .replaceAll("(?i)</?(p|div|h[1-6]|li|tr|blockquote|section)[^>]*>", "\n")
            .replaceAll("(?i)<br\\s*/?>", "\n")
            .replaceAll("(?i)</?article[^>]*>", "\n")
            .replaceAll("(?i)</?main[^>]*>", "\n");

        // Xóa tất cả thẻ HTML còn lại.
        s = TAG_PATTERN.matcher(s).replaceAll("");

        // Giải mã một số thực thể HTML phổ biến.
        s = s.replace("&nbsp;", " ")
             .replace("&amp;", "&")
             .replace("&lt;", "<")
             .replace("&gt;", ">")
             .replace("&quot;", "\"")
             .replace("&#39;", "'")
             .replace("&apos;", "'");

        return s;
    }

    /** Loại bỏ tất cả thẻ HTML, trả về văn bản thô. */
    private static String stripTags(String html) {
        return TAG_PATTERN.matcher(html).replaceAll(" ");
    }

    /**
     * Xóa bỏ các thẻ <img> có src không cùng domain với trang gốc.
     * Giữ lại ảnh tương đối (/path) và ảnh thuộc cùng host.
     */
    private static String filterExternalImages(String html, String pageUrl) {
        if (html == null || pageUrl == null || pageUrl.isBlank()) {
            return html;
        }
        String baseHost;
        try {
            baseHost = new URL(pageUrl).getHost();
            if (baseHost == null) {
                return html;
            }
        } catch (MalformedURLException e) {
            return html;
        }
        baseHost = baseHost.toLowerCase();

        Pattern imgPattern = Pattern.compile(
            "<img[^>]+src=[\"']([^\"']+)[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
        Matcher m = imgPattern.matcher(html);
        StringBuilder result = new StringBuilder();
        int lastEnd = 0;
        while (m.find()) {
            String src = m.group(1);
            boolean keep = true;
            if (src != null && !src.isBlank()) {
                String s = src.trim();
                // Ảnh tương đối (bắt đầu bằng '/' hoặc không có scheme) → cùng domain, giữ lại.
                if (s.startsWith("/") || !s.matches("(?i)^(https?|ftp)://.*")) {
                    keep = true;
                } else {
                    // Ảnh tuyệt đối → so sánh host.
                    try {
                        URL u = new URL(s);
                        String h = u.getHost();
                        keep = (h != null && h.toLowerCase().equals(baseHost));
                    } catch (MalformedURLException ex) {
                        keep = false;
                    }
                }
            }
            if (!keep) {
                // Xóa toàn bộ thẻ img này.
                result.append(html, lastEnd, m.start());
                lastEnd = m.end();
            }
        }
        if (lastEnd == 0) {
            return html;
        }
        result.append(html, lastEnd, html.length());
        return result.toString();
    }

    /**
     * Làm sạch nội dung trước khi hiển thị: xoá đoạn quảng cáo/kết bài hay gặp
     * trên một số báo — từ thẻ img đầu tiên có src chứa mediacdn.vn đến hết một
     * trong các câu kết: "Chúc bạn đọc báo vui vẻ!" hoặc "trên Google tìm kiếm. Xem hướng dẫn".
     * Trả về nguyên chuỗi nếu không tìm thấy đoạn cần xoá.
     */
    public String cleanForDisplay(String html) {
        String str1= removeMediacdnTrailer(html, END_MARKER_PATTERNS);
        str1= removeMediacdnTrailer(str1, END_MARKER_PATTERNS1);
        return str1;
    }

    private static String removeMediacdnTrailer(String html, List<Pattern> endMarkers) {
        if (html == null || html.isBlank()) {
            return html;
        }
        Matcher img = IMG_TRAILER_PATTERN.matcher(html);
        if (!img.find()) {
            return html;
        }
        int start = img.start();
        int endPos = -1;
        for (Pattern p : endMarkers) {
            Matcher m = p.matcher(html);
            m.region(start, html.length());
            if (m.find() && (endPos == -1 || m.end() < endPos)) {
                endPos = m.end();
            }
        }
        if (endPos == -1) {
            return html;
        }
        return html.substring(0, start) + html.substring(endPos);
    }

    /* ---------- Kết quả ---------- */

    @Data
    @AllArgsConstructor
    @NoArgsConstructor
    public static class FetchResult {
        private Long articleId;
        private boolean fetched;      // true nếu đã có nội dung (từ DB hoặc vừa fetch)
        private boolean justFetched;  // true nếu vừa fetch từ mạng (không phải từ DB)
        private String content;
        private String note;
    }
}
