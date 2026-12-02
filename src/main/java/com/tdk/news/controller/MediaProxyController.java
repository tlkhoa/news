package com.tdk.news.controller;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

@RestController
@RequestMapping("/media")
public class MediaProxyController {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @GetMapping("/proxy")
    public ResponseEntity<byte[]> proxy(@RequestParam("url") String rawUrl, HttpServletRequest request) {
        try {
            URI uri = URI.create(rawUrl);
            if (!isAllowed(uri)) {
                return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("Invalid URL".getBytes(StandardCharsets.UTF_8));
            }
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "Mozilla/5.0")
                    .header("Accept", "*/*")
                    .GET()
                    .build();
            HttpResponse<byte[]> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return ResponseEntity.status(resp.statusCode()).body(new byte[0]);
            }
            String contentType = resp.headers().firstValue("content-type").orElse("application/octet-stream");
            byte[] body = resp.body();
            boolean isM3u8 = contentType.toLowerCase(Locale.ROOT).contains("mpegurl")
                    || contentType.toLowerCase(Locale.ROOT).contains("application/vnd.apple.mpegurl")
                    || uri.getPath().toLowerCase(Locale.ROOT).contains(".m3u8");
            if (isM3u8) {
                String text = new String(body, StandardCharsets.UTF_8);
                String rewritten = rewriteM3u8(text, uri, request);
                body = rewritten.getBytes(StandardCharsets.UTF_8);
                contentType = "application/vnd.apple.mpegurl; charset=utf-8";
            }
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.CONTENT_TYPE, contentType);
            headers.setCacheControl(CacheControl.noCache().getHeaderValue());
            return new ResponseEntity<>(body, headers, HttpStatus.OK);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new byte[0]);
        }
    }

    private boolean isAllowed(URI uri) {
        try {
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) return false;
            String host = uri.getHost();
            if (host == null || host.isBlank()) return false;
            InetAddress addr = InetAddress.getByName(host);
            if (addr.isAnyLocalAddress() || addr.isLoopbackAddress() || addr.isLinkLocalAddress() || addr.isSiteLocalAddress()) {
                return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String rewriteM3u8(String text, URI base, HttpServletRequest request) {
        StringBuilder out = new StringBuilder();
        String[] lines = text.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                out.append(line);
            } else if (trimmed.startsWith("#")) {
                out.append(rewriteTagUris(line, base, request));
            } else {
                out.append(proxyUrl(resolve(base, trimmed), request));
            }
            if (i < lines.length - 1) out.append("\n");
        }
        return out.toString();
    }

    private String rewriteTagUris(String line, URI base, HttpServletRequest request) {
        String result = line;
        result = rewriteAttrUri(result, "URI=\"", base, request);
        return result;
    }

    private String rewriteAttrUri(String line, String attr, URI base, HttpServletRequest request) {
        int idx = 0;
        StringBuilder sb = new StringBuilder();
        while (idx < line.length()) {
            int found = line.indexOf(attr, idx);
            if (found < 0) { sb.append(line.substring(idx)); break; }
            int valueStart = found + attr.length();
            int valueEnd = line.indexOf('"', valueStart);
            if (valueEnd < 0) { sb.append(line.substring(idx)); break; }
            String uriValue = line.substring(valueStart, valueEnd);
            sb.append(line, idx, valueStart);
            sb.append(proxyUrl(resolve(base, uriValue), request));
            sb.append('"');
            idx = valueEnd + 1;
        }
        return sb.length() == 0 ? line : sb.toString();
    }

    private String resolve(URI base, String ref) {
        try {
            URI resolved = base.resolve(ref.trim());
            return resolved.toString();
        } catch (Exception e) {
            return ref;
        }
    }

    private String proxyUrl(String absoluteUrl, HttpServletRequest request) {
        try {
            String encoded = URLEncoder.encode(absoluteUrl, StandardCharsets.UTF_8.toString());
            return "/media/proxy?url=" + encoded;
        } catch (Exception e) {
            return absoluteUrl;
        }
    }
}