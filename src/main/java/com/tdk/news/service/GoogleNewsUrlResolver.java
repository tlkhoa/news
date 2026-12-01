package com.tdk.news.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class GoogleNewsUrlResolver {

    private static final ObjectMapper mapper = new ObjectMapper();

    private static final HttpClient client =
            HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(20))
                    .build();

    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                    + "AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) "
                    + "Chrome/128.0.0.0 Safari/537.36";

    public static String resolve(String googleNewsUrl)
            throws Exception {

        // 1. Lấy article ID từ Google News URL
        URI uri = URI.create(googleNewsUrl);

        String path = uri.getPath();

        String articleId = path.substring(
                path.lastIndexOf('/') + 1
        );

        if (articleId.isEmpty()) {
            throw new IllegalArgumentException(
                    "Google News article ID is empty"
            );
        }

        // 2. GET trang Google News để lấy signature
        String articlePage =
                "https://news.google.com/rss/articles/"
                        + articleId;

        HttpRequest getRequest =
                HttpRequest.newBuilder()
                        .uri(URI.create(articlePage))
                        .timeout(Duration.ofSeconds(30))
                        .header("User-Agent", USER_AGENT)
                        .header(
                                "Cookie",
                                "CONSENT=YES+cb; SOCS=CAI"
                        )
                        .GET()
                        .build();

        HttpResponse<String> getResponse =
                client.send(
                        getRequest,
                        HttpResponse.BodyHandlers.ofString()
                );

        String html = getResponse.body();

        // Nếu Google redirect thẳng tới publisher
        String finalHost =
                getResponse.uri().getHost();

        if (finalHost != null
                && !finalHost.endsWith("google.com")) {

            return getResponse.uri().toString();
        }

        // 3. Lấy data-n-a-sg và data-n-a-ts
        String signature = extract(
                html,
                "data-n-a-sg=\"([^\"]+)\""
        );

        String timestamp = extract(
                html,
                "data-n-a-ts=\"([^\"]+)\""
        );

        // 4. Tạo garturlreq payload
        String quotedId =
                mapper.writeValueAsString(articleId);

        String quotedSignature =
                mapper.writeValueAsString(signature);

        String inner =
                "[\"garturlreq\","
                        + "[[\"X\",\"X\",[\"X\",\"X\"],"
                        + "null,null,1,1,\"US:en\",null,1,"
                        + "null,null,null,null,null,0,1],"
                        + "\"X\",\"X\",1,[1,1,1],1,1,"
                        + "null,0,0,null,0],"
                        + quotedId + ","
                        + timestamp + ","
                        + quotedSignature
                        + "]";

        // 5. Tạo request f.req
        List<Object> requestData =
                Arrays.asList(
                        Arrays.asList(
                                Arrays.asList(
                                        "Fbv4je",
                                        inner,
                                        null,
                                        "generic"
                                )
                        )
                );

        String jsonBody =
                mapper.writeValueAsString(requestData);

        String formBody =
                "f.req="
                        + URLEncoder.encode(
                        jsonBody,
                        StandardCharsets.UTF_8
                );

        // 6. POST Google batchexecute
        HttpRequest postRequest =
                HttpRequest.newBuilder()
                        .uri(URI.create(
                                "https://news.google.com/"
                                        + "_/DotsSplashUi/data/"
                                        + "batchexecute"
                        ))
                        .timeout(Duration.ofSeconds(30))
                        .header("User-Agent", USER_AGENT)
                        .header(
                                "Cookie",
                                "CONSENT=YES+cb; SOCS=CAI"
                        )
                        .header(
                                "Content-Type",
                                "application/x-www-form-urlencoded"
                        )
                        .POST(
                                HttpRequest.BodyPublishers
                                        .ofString(formBody)
                        )
                        .build();

        HttpResponse<String> postResponse = null;
        int maxAttempts = 3;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            postResponse = client.send(postRequest, HttpResponse.BodyHandlers.ofString());
            int status = postResponse.statusCode();
            if (status == 200) {
                break;
            }
            if ((status == 429 || status == 503) && attempt < maxAttempts) {
                try {
                    Thread.sleep(1000L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Interrupted while retrying Google batchexecute", ie);
                }
                continue;
            }
            throw new RuntimeException("Google HTTP error: " + status);
        }

        String response = postResponse.body();

        // 7. Loại bỏ XSSI prefix
        int jsonStart = response.indexOf("[[");

        if (jsonStart < 0) {
            throw new RuntimeException(
                    "Invalid Google response: "
                            + response
            );
        }

        response = response.substring(jsonStart);

        // 8. Parse JSON response
        JsonNode root =
                mapper.readTree(response);

        JsonNode row =
                root.get(0);

        String resultJson =
                row.get(2).asText();

        JsonNode result =
                mapper.readTree(resultJson);

        if (result.size() < 2) {
            throw new RuntimeException(
                    "Google did not return publisher URL"
            );
        }

        String publisherUrl =
                result.get(1).asText();

        return publisherUrl;
    }

    private static String extract(
            String text,
            String regex
    ) {

        Matcher matcher =
                Pattern.compile(regex)
                        .matcher(text);

        if (!matcher.find()) {
            throw new RuntimeException(
                    "Cannot extract Google attribute: "
                            + regex
            );
        }

        return matcher.group(1);
    }

    public static void main(String[] args) {

        String googleUrl =
                "https://news.google.com/rss/articles/"
                        + "CBMisgFBVV95cUxPeDRPckNHWUdaNkpBdGpZUVNCM251enZVUm4zeGhjMGNpM2JxeEtrZVo2a1BzQ0pyTlZJSjdlY0JMemhoN2ZwMHZ1bGg5YVZwVUYtckFRSkhmTDFLdVVhb2VaZXhKRV9OVEp0eUZVN1FFZE1HZHVJVnluajA2eC1ja0NEY2wwWkFLUkJqQU92SWhobzR3Vjd1ZTBFWWRUeUxCUlU2eElCZVRsZ0g4dGY4aDdB"
                        + "?oc=5";

        try {
            String result =
                    resolve(googleUrl);

            System.out.println(result);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}