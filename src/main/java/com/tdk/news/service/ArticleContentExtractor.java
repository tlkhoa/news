package com.tdk.news.service;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.HashSet;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

/**
 * Kết quả trích xuất: HTML sạch (không script/ads), hình, meta.
 * Port từ C# ArticleContentExtractor sang Java (dùng jsoup thay cho HtmlAgilityPack).
 */
@Service
public class ArticleContentExtractor {

    private static final Set<String> ALLOWED_TAGS = new HashSet<String>();
    static {
        ALLOWED_TAGS.add("p");
        ALLOWED_TAGS.add("h2");
        ALLOWED_TAGS.add("h3");
        ALLOWED_TAGS.add("h4");
        ALLOWED_TAGS.add("blockquote");
        ALLOWED_TAGS.add("img");
        ALLOWED_TAGS.add("ul");
        ALLOWED_TAGS.add("ol");
        ALLOWED_TAGS.add("li");
        ALLOWED_TAGS.add("figure");
        ALLOWED_TAGS.add("figcaption");
        ALLOWED_TAGS.add("a");
        ALLOWED_TAGS.add("strong");
        ALLOWED_TAGS.add("em");
        ALLOWED_TAGS.add("b");
        ALLOWED_TAGS.add("i");
        ALLOWED_TAGS.add("br");
        ALLOWED_TAGS.add("hr");
        ALLOWED_TAGS.add("table");
        ALLOWED_TAGS.add("thead");
        ALLOWED_TAGS.add("tbody");
        ALLOWED_TAGS.add("tr");
        ALLOWED_TAGS.add("td");
        ALLOWED_TAGS.add("th");
        ALLOWED_TAGS.add("caption");
        ALLOWED_TAGS.add("video");
        ALLOWED_TAGS.add("source");
    }

    private static final Set<String> DROP_CLASSES = new HashSet<String>();
    static {
        DROP_CLASSES.add("quang-cao");
        DROP_CLASSES.add("ads");
        DROP_CLASSES.add("advert");
        DROP_CLASSES.add("social");
        DROP_CLASSES.add("share");
        DROP_CLASSES.add("comment");
        DROP_CLASSES.add("related");
        DROP_CLASSES.add("google-news");
        DROP_CLASSES.add("newsletter");
        // RFI và một số trang dùng interstitial/quảng cáo tự quảng bá dạng block
        DROP_CLASSES.add("m-interstitial");
        DROP_CLASSES.add("m-block-ad");
        DROP_CLASSES.add("o-self-promo");
        DROP_CLASSES.add("self-promo");
        // VietnamPlus, Nhân Dân, Tiền Phong và báo tương tự: chia sẻ MXH, quảng cáo in-article, bài liên quan/nhúng
        DROP_CLASSES.add("social-pin");
        DROP_CLASSES.add("sda_middle");
        DROP_CLASSES.add("sda-");
        DROP_CLASSES.add("rennab");
        DROP_CLASSES.add("article-relate");
        DROP_CLASSES.add("box-relate");
        DROP_CLASSES.add("relate");
        DROP_CLASSES.add("gg-prefer");
        // Từ khóa/tag bài viết
        DROP_CLASSES.add("article__tag");
        DROP_CLASSES.add("box-tag");
        DROP_CLASSES.add("article-tags");
        // Khối sidebar/nội dung phụ phổ biến
        DROP_CLASSES.add("box-right-articles");
        DROP_CLASSES.add("cung-chuyen-muc");
        DROP_CLASSES.add("tin-noi-bat");
        DROP_CLASSES.add("doc-nhieu");
    }

    private static final String[] CONTENT_SELECTORS = {
        "article.fck_detail", "div.fck_detail",
        "div.detail-content",
        "div.singular-content",
        "div.content-details__main-content", "div.article__content",
        "div.article__body", "div.cms-body", "div.zce-content-body",
        // VietnamPlus: vùng nội dung chính có class zce-content-body và itemprop articleBody
        "div.zce-content-body[itemprop=articleBody]", "div.article__body.zce-content-body",
        "div[itemprop=articleBody]",
        "div.content-detail", "article.article-content",
        "div.article-content", "div.the-content",
        // RFI (rfi.fr): thân bài thường nằm trong module article-body / t-content__body
        "[data-module=article-body]", "div.t-content__body", "article .t-content__body",
        "article"
    };

    public static class ExtractedArticle {
        public final String html;
        public final int textLength;
        public final int imageCount;
        public final String heroImageUrl;

        public ExtractedArticle(String html, int textLength, int imageCount, String heroImageUrl) {
            this.html = html;
            this.textLength = textLength;
            this.imageCount = imageCount;
            this.heroImageUrl = heroImageUrl;
        }
    }

    /**
     * Trích xuất nội dung bài viết từ trang HTML công khai của báo (không vượt CAPTCHA/paywall):
     * 1. Tìm khối nội dung chính (selector hay gặp ở báo Việt Nam, fallback chấm điểm theo độ dài &lt;p&gt;),
     * 2. Dựng HTML sạch: chỉ giữ tag an toàn (p, h2-h4, img, ul/li, table, a, strong/em…),
     *    mọi thuộc tính ngoài src/alt/href bị loại bỏ, URL tương đối chuyển thành tuyệt đối.
     */
    public ExtractedArticle extract(String html, URL pageUrl) {
        return extract(html, pageUrl, null);
    }

    public ExtractedArticle extract(String html, URL pageUrl, String sourceName) {
        Document doc = Jsoup.parse(html, pageUrl.toString());

        // Xoá phần nhiễu: script, style, quảng cáo, navigation, bình luận…
        dropElements(doc, "script", "style", "noscript", "iframe", "form", "header", "footer", "nav", "aside");
        for (String cls : DROP_CLASSES) {
            dropElementsByClass(doc, cls);
        }

        // RFI (rfi.fr): thân bài nằm trong div.t-content__body, phần lead ở p.t-content__chapo
        // và ảnh chính ở .t-content__main-media — chúng nằm ngoài body nên cần ghép lại.
        String host = pageUrl != null ? pageUrl.getHost().toLowerCase() : "";
        if (host.endsWith("rfi.fr")) {
            ExtractedArticle rfi = extractRfi(doc, pageUrl);
            if (rfi != null) {
                return rfi;
            }
        }

        // Báo Tin tức (TTXVN, baotintuc.vn): sapo nằm ngoài article__body, cần ghép sapo + body.
        if (host.endsWith("baotintuc.vn")) {
            ExtractedArticle btt = extractBaotintuc(doc, pageUrl);
            if (btt != null) {
                return btt;
            }
        }

        // Công an Nhân dân (cand.vn): sapo nằm ngoài article__body, body có toolbar/features cần loại bỏ.
        boolean isCAND = sourceName != null && sourceName.toLowerCase().contains("công an nhân dân");
        if (host.endsWith("cand.vn") || isCAND) {
            ExtractedArticle cand = extractCand(doc, pageUrl);
            if (cand != null) {
                return cand;
            }
        }

        // Dân Việt (danviet.vn): sapo/body có selector riêng.
        boolean isDanVietSource = sourceName != null && sourceName.toLowerCase().contains("dân việt");
        if (host.endsWith("danviet.vn") || isDanVietSource) {
            ExtractedArticle dv = extractDanviet(doc, pageUrl);
            if (dv != null) {
                return dv;
            }
        }

        // Lao Động (laodong.vn): loại bỏ menu chuyên mục/tiêu đề lặp/byline ngày giờ đầu bài.
        boolean isLaoDongSource = sourceName != null && sourceName.toLowerCase().equals("lao động");
        if (host.endsWith("laodong.vn") || isLaoDongSource) {
            ExtractedArticle ld = extractLaodong(doc, pageUrl);
            if (ld != null) {
                return ld;
            }
        }

        // Nhân Dân (nhandan.vn): nội dung bài/video, loại bỏ khối liên quan/sidebar.
        boolean isNhanDanSource = sourceName != null && sourceName.toLowerCase().equals("nhân dân");
        if (host.endsWith("nhandan.vn") || isNhanDanSource) {
            ExtractedArticle nd = extractNhandan(doc, pageUrl);
            if (nd != null) {
                return nd;
            }
        }

        // Sài Gòn Giải Phóng (sggp.org.vn): chỉ lấy sapo + nội dung bài, loại bỏ liên quan/sidebar/quảng cáo.
        boolean isSggpSource = sourceName != null && sourceName.toLowerCase().equals("sài gòn giải phóng");
        if (host.endsWith("sggp.org.vn") || isSggpSource) {
            ExtractedArticle sg = extractSggp(doc, pageUrl);
            if (sg != null) {
                return sg;
            }
        }

        // Thanh Niên (thanhnien.vn): chỉ lấy sapo + nội dung bài, loại bỏ khối gợi ý/liên quan/quảng cáo.
        boolean isThanhnienSource = sourceName != null && sourceName.toLowerCase().equals("thanh niên");
        if (host.endsWith("thanhnien.vn") || isThanhnienSource) {
            ExtractedArticle tn = extractThanhnien(doc, pageUrl);
            if (tn != null) {
                return tn;
            }
        }

        // Tiền Phong (tienphong.vn): chỉ lấy sapo + nội dung bài, loại bỏ liên quan/quảng cáo/box thừa.
        boolean isTienphongSource = sourceName != null && sourceName.toLowerCase().equals("tiền phong");
        if (host.endsWith("tienphong.vn") || isTienphongSource) {
            ExtractedArticle tp = extractTienphong(doc, pageUrl);
            if (tp != null) {
                return tp;
            }
        }

        // Tuổi Trẻ (tuoitre.vn): chỉ lấy sapo + nội dung bài, loại bỏ liên quan/quảng cáo/box thừa.
        boolean isTuoitreSource = sourceName != null && sourceName.toLowerCase().equals("tuổi trẻ");
        if (host.endsWith("tuoitre.vn") || isTuoitreSource) {
            ExtractedArticle tt = extractTuoitre(doc, pageUrl);
            if (tt != null) {
                return tt;
            }
        }

        // VOV (vov.vn): chỉ lấy sapo + nội dung bài, loại bỏ liên quan/quảng cáo/box thừa.
        boolean isVovSource = sourceName != null && (sourceName.toLowerCase().equals("VOV (Đài TNVN)".toLowerCase()) );
        if (host.endsWith("vov.vn") || isVovSource) {
            ExtractedArticle vo = extractVov(doc, pageUrl);
            if (vo != null) {
                return vo;
            }
        }

        // VTC News (vtcnews.vn): chỉ lấy sapo + nội dung bài, loại bỏ liên quan/quảng cáo/box thừa.
        boolean isVtcSource = sourceName != null && sourceName.toLowerCase().equals("VTC News".toLowerCase());
        if (host.endsWith("vtcnews.vn") || isVtcSource) {
            ExtractedArticle vtc = extractVtc(doc, pageUrl);
            if (vtc != null) {
                return vtc;
            }
        }

        // VietnamNet (vietnamnet.vn): sapo ngoài thân bài, loại bỏ bài liên quan nhúng/quảng cáo.
        boolean isVietnamNetSource = sourceName != null && sourceName.toLowerCase().contains("vietnamnet");
        if (host.endsWith("vietnamnet.vn") || isVietnamNetSource) {
            ExtractedArticle vnn = extractVietnamNet(doc, pageUrl);
            if (vnn != null) {
                return vnn;
            }
        }

        // VietnamPlus (vietnamplus.vn/TTXVN): sapo ngoài thân bài, loại bỏ share/quảng cáo/box thừa.
        boolean isVietnamPlusSource = sourceName != null && (sourceName.toLowerCase().equals("VietnamPlus (TTXVN)".toLowerCase()) );
        if (host.endsWith("vietnamplus.vn") || isVietnamPlusSource) {
            ExtractedArticle vnp = extractVietnamPlus(doc, pageUrl);
            if (vnp != null) {
                return vnp;
            }
        }

        // VnExpress (vnexpress.net): sapo trong body, loại bỏ title/box liên quan/quảng cáo/component nhúng.
        boolean isVnExpressSource = sourceName != null && sourceName.toLowerCase().contains("vnexpress");
        if (host.endsWith("vnexpress.net") || isVnExpressSource) {
            ExtractedArticle vne = extractVnExpress(doc, pageUrl);
            if (vne != null) {
                return vne;
            }
        }

        // Tìm khối nội dung chính theo selector hay gặp ở báo Việt Nam.
        Element best = null;
        int bestScore = 0;
        for (String sel : CONTENT_SELECTORS) {
            Elements nodes = doc.select(sel);
            for (Element n : nodes) {
                int score = paragraphTextLength(n);
                if (score > bestScore) {
                    bestScore = score;
                    best = n;
                }
            }
        }

        // Fallback: chấm điểm trên tất cả div/section/article.
        if (best == null || bestScore < 200) {
            Elements candidates = doc.select("div, section, article");
            for (Element n : candidates) {
                int score = paragraphTextLength(n);
                if (score > bestScore) {
                    bestScore = score;
                    best = n;
                }
            }
        }

        if (best == null || bestScore < 200) {
            return null;
        }

        // Nếu chọn trúng t-content__body (RFI hoặc trang tương tự), ghép thêm chapo/main-media.
        if (best.hasClass("t-content__body")) {
            return extractRfiFromBody(doc, pageUrl, best);
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};
        cleanNode(best, pageUrl, sb, imgCount, hero);

        String text = deEntitize(best.text()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractRfi(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.t-content__body, .t-content__body");
        if (body == null) {
            // Một số trang RFI cũ/cấu trúc khác vẫn dùng selector chung
            return null;
        }
        return extractRfiFromBody(doc, pageUrl, body);
    }

    private ExtractedArticle extractRfiFromBody(Document doc, URL pageUrl, Element body) {
        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element chapo = scope.selectFirst("p.t-content__chapo, .t-content__chapo");
        if (chapo != null && !isDescendant(chapo, body)) {
            cleanElement(chapo, pageUrl, sb, imgCount, hero);
        }

        Element mainMedia = scope.selectFirst(".t-content__main-media figure, .t-content__main-media .m-item-image, .t-content__main-media");
        if (mainMedia != null && !isDescendant(mainMedia, body)) {
            cleanElement(mainMedia, pageUrl, sb, imgCount, hero);
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        String text = deEntitize(textFromNodes(chapo, mainMedia, body)).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractBaotintuc(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.article__body[itemprop=articleBody], div.article__body.zce-content-body, div[itemprop=articleBody]");
        if (body == null) {
            return null;
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        // Sapo (lead) nằm ngoài body.
        Element sapo = scope.selectFirst("div.article__sapo, .article__sapo, p.article__sapo");
        if (sapo != null && !isDescendant(sapo, body)) {
            // Bọc sapo thành <p><strong>...</strong></p> nếu là text thuần, hoặc clean nguyên phần tử.
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractCand(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.article__body[itemprop=articleBody], div.article__body.zce-content-body, div[itemprop=articleBody]");
        if (body == null) {
            return null;
        }

        // Loại bỏ toolbar/features/share in-body của CAND.
        body.select(".features, .article__tool, .box-share, .social-share, .related-news, .article__tag, .box-tag").remove();

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element sapo = scope.selectFirst("div.article__sapo, .article__sapo, p.article__sapo");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractDanviet(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.entry-body[data-role=content], div.entry-body, div.dt-content .entry-body");
        if (body == null) {
            return null;
        }

        body.select(".box-related, .related-news, .tags, .line-share, .header_detail, .ads-footer-content, .article__tag, .box-tag").remove();

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element scope = doc.body();

        Element sapo = doc.selectFirst("[data-role=sapo], .detail-sapo, .dt-sapo");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractLaodong(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("#gallery-ctt.art-body, #gallery-ctt, div.art-body, div.article-content, div.detail-content, [data-role=content], div[itemprop=articleBody]");
        if (body == null) {
            return null;
        }

        // Loại bỏ khối không phải nội dung bài theo tag/class (tổng quát, không phụ thuộc chuỗi).
        body.select(
            "h1, .tin-lien-quan, .box-tin-lien-quan, .box-binh-luan, .art-footer, .lst-tags, .lst-share, " +
            ".social-sharing, .google-news, .breadcrumb, .breadcrums, .detail-cate, .article-cate, " +
            ".art-info, .author, .authors, .author-info, .author-meta, .article-meta, .meta, .time, .date, " +
            ".tool, .box-tool, .related-news, .article__tag, .box-tag, .blk-cung-chuyen-muc, .box-cung-chuyen-muc, " +
            ".vinhet-01, .sapo, [data-role=sapo], script, style, noscript, iframe, form"
        ).remove();
        // Bỏ lặp tiêu đề bài (title đã hiển thị ở đầu trang).
        String pageTitle = "";
        Element titleEl = doc.selectFirst("h1.title, h1.article-title, h1");
        if (titleEl != null) pageTitle = titleEl.text().trim();
        if (!pageTitle.isEmpty()) {
            for (Element el : body.select("h1, h2, h3, p, strong")) {
                String t = el.text() == null ? "" : el.text().trim();
                if (!t.isEmpty() && (t.equalsIgnoreCase(pageTitle) || pageTitle.equalsIgnoreCase(t))) {
                    el.remove();
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        // Sapo/chappeau nằm ngoài art-body trên Lao Động.
        Element sapo = doc.selectFirst(".chappeau, .article-sapo, .sapo, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        String html = stripLeadingLaodongByline(sb.toString());
        String text = deEntitize(Jsoup.parse(html).text()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(html, textLen, imgCount[0], hero[0]);
    }

    private static String stripLeadingLaodongByline(String html) {
        if (html == null || html.isBlank()) return html;
        int scanLimit = Math.min(html.length(), 2000);
        String head = html.substring(0, scanLimit);
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
            "(?is).{0,1500}?-\\s*Thứ\\s+[\\p{L}]+,\\s*\\d{1,2}/\\d{1,2}/\\d{4}\\s+\\d{1,2}:\\d{2}\\s*\\(GMT\\+7\\)\\s*(?:<p>\\s*</p>\\s*)?"
        );
        java.util.regex.Matcher m = p.matcher(head);
        if (!m.find()) return html;
        String prefix = head.substring(0, m.start());
        String prefixText = prefix.replaceAll("(?is)<[^>]+>", " ").replaceAll("\\s+", " ").trim();
        if (prefixText.length() > 300) return html;
        return html.substring(m.end());
    }

    private ExtractedArticle extractNhandan(Document doc, URL pageUrl) {
        Element body = doc.selectFirst(".article__body, .detail-content-body, .article-content, .main-content-body, [itemprop=articleBody], .content-detail");
        if (body == null) {
            return null;
        }

        // Giữ lại figure.article__avatar dù nằm trong khối meta/author hoặc ngoài body.
        java.util.List<Element> keptAvatars = new java.util.ArrayList<Element>();
        for (Element av : body.select("figure.article__avatar, .article__avatar")) {
            keptAvatars.add(av.clone());
            av.remove();
        }
        for (Element av : doc.select("figure.article__avatar, .article__avatar")) {
            if (!isDescendant(av, body)) {
                keptAvatars.add(av.clone());
            }
        }

        body.select(
            "h1, .article__meta, .article__tag, .article__relate, .related-news, .box-related, " +
            ".box-tin-lien-quan, .tin-lien-quan, .box-binh-luan, .art-footer, .lst-tags, .lst-share, " +
            ".social-share, .breadcrumb, .author, .time, .date, .tag, .tags, script, style, noscript, iframe, form"
        ).remove();

        for (int i = keptAvatars.size() - 1; i >= 0; i--) {
            body.prependChild(keptAvatars.get(i));
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        // Sapo Nhân Dân thường nằm ngoài body.
        Element sapo = doc.selectFirst(".article__sapo, .sapo, [data-role=sapo], .detail-sapo");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        String html = sb.toString();
        String text = deEntitize(Jsoup.parse(html).text()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(html, textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractSggp(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.article__body[itemprop=articleBody], div.article__body.zce-content-body, div.article__body.cms-body, div[itemprop=articleBody]");
        if (body == null) {
            return null;
        }

        body.select(
            ".related-news, .article__author, .cms-author, .article__tag, .article__share, .social, " +
            ".wrap-comment, .multi-pack-3, .box-heading, .sda_middle, .rennab, [id^=sdaMobile_], " +
            ".box-related, .box-tin-lien-quan, .tin-lien-quan, .article__relate, " +
            "script, style, noscript, iframe, form"
        ).remove();

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element sapo = scope.selectFirst("div.article__sapo, .article__sapo, p.article__sapo, .sapo, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractThanhnien(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.detail-content.afcbc-body[data-role=content], div.detail-content[data-role=content], div#abody, div[data-role=content].detail-content");
        if (body == null) {
            return null;
        }

        body.select(
            ".detail__related, .box-related, .article-relate, .detail-relate, .box-danh-cho-ban, " +
            "[class*=danh-cho-ban], [id*=foryou], [id*=danh-cho-ban], .knswli-right, .box-tinlienquan, " +
            ".morenews, .zone-most-view, .detail__story, .stream-news, .adsbygoogle, " +
            ".box-author, .detail-author, .author-info, .detail__author, .meta-author, " +
            ".box-comment, .detail__comment, .article-comment, .social, .detail__social, .box-social, " +
            ".detail__tag, .article-tag, .box-tag, .tag, .tags, " +
            "script, style, noscript, iframe, form"
        ).remove();

        for (Element e : body.select("div, section, aside")) {
            Element heading = e.selectFirst("h2, h3, h4, .title, .box-title, .box-heading, .box-category__title");
            if (heading != null) {
                String h = heading.text() == null ? "" : heading.text().trim();
                if (h.equalsIgnoreCase("Dành cho bạn") || h.equalsIgnoreCase("Có thể bạn quan tâm")) {
                    e.remove();
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element sapo = scope.selectFirst("div.detail-sapo[data-role=sapo], h2.detail-sapo, .detail-sapo, .sapo, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractTienphong(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.article__body[itemprop=articleBody], div.article__body.zce-content-body.cms-body, div.article__body.cms-body, div.article__body");
        if (body == null) {
            return null;
        }

        body.select(
            ".article__relate, .box-related, .related-news, .story-relate, .article__story, " +
            ".article__tag, .article__author, .box-author, .author-info, " +
            ".article-poll, .box-poll, .poll-box, .social, .article__social, .box-comment, " +
            ".article__recommend, .box-recommend, [id^=sdaWeb_], [id^=sdaMobile_], .rennab, " +
            "script, style, noscript, iframe, form"
        ).remove();

        for (Element e : body.select("div, section, aside")) {
            Element heading = e.selectFirst("h2, h3, h4, .title, .box-title, .box-heading");
            if (heading != null) {
                String h = heading.text() == null ? "" : heading.text().trim();
                if (h.equalsIgnoreCase("Dành cho bạn") || h.equalsIgnoreCase("Có thể bạn quan tâm")) {
                    e.remove();
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element sapo = scope.selectFirst("div.article__sapo.cms-desc, div.article__sapo, .article__sapo, .sapo, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractTuoitre(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.detail-content.afcbc-body[data-role=content], div.detail-content[data-role=content], div.detail__cmain .detail-content");
        if (body == null) {
            return null;
        }

        body.select(
            ".VCSortableInPreviewMode[type=RelatedNews], .VCSortableInPreviewMode[type=RelatedOneNews], " +
            ".VCSortableInPreviewMode[type*=Related], .relate-container, .box-relate, .box-tinlienquan, " +
            ".box-related, .detail__related, .detail__tag, .detail-tab, .box-category, " +
            ".box-author, .detail-author, .author-info, .detail__author, .meta-author, " +
            ".box-comment, .detail__comment, .article-comment, .social, .detail__social, .box-social, " +
            ".tool-bar, .detail__tool, .box-bottom, .box-newsletter, " +
            "script, style, noscript, iframe, form"
        ).remove();

        for (Element e : body.select("div, section, aside")) {
            Element heading = e.selectFirst("h2, h3, h4, .title, .box-title, .box-heading, .box-category__title");
            if (heading != null) {
                String h = heading.text() == null ? "" : heading.text().trim();
                if (h.equalsIgnoreCase("Dành cho bạn") || h.equalsIgnoreCase("Có thể bạn quan tâm")
                    || h.equalsIgnoreCase("Tin liên quan")) {
                    e.remove();
                }
            }
        }

        for (Element e : body.select("p, div, section")) {
            String t = e.text() == null ? "" : e.text().toLowerCase();
            if (t.contains("youvsuniverse.com") || (t.contains("you vs. the universe") && t.contains("trải nghiệm miễn phí"))) {
                e.remove();
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element sapo = scope.selectFirst("h2.detail-sapo[data-role=sapo], p.detail-sapo[data-role=sapo], .detail-sapo[data-role=sapo], .detail-sapo, .sapo, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractVov(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.text-long, div.field--name-body, div.article-content .text-long, .article-body");
        if (body == null) {
            return null;
        }

        body.select(
            ".related-news, .box-related, .box-tinlienquan, .article__relate, .insert-center-related, " +
            ".box-embed, .VCSortableInPreviewMode[type*=Related], .ads, .advertisement, .adsbygoogle, " +
            ".article__tag, .box-tag, .tags, .social, .share, .article__share, .box-comment, .comment, " +
            ".author, .article-author, .article-meta, .breadcrumb, " +
            "[class*=inner-story], [class*=related-story], .story-box, " +
            "script, style, noscript, iframe, form"
        ).remove();

        for (Element e : body.select("div, section, aside, article")) {
            Element heading = e.selectFirst("h2, h3, h4, .title, .box-title, .box-heading");
            if (heading != null) {
                String h = heading.text() == null ? "" : heading.text().trim();
                if (h.equalsIgnoreCase("Tin liên quan") || h.equalsIgnoreCase("Đọc thêm")
                    || h.equalsIgnoreCase("Cùng chuyên mục")) {
                    e.remove();
                }
            }
            if (e.selectFirst(".vovvn-title, a[href*='-post'] .article-title, .article-title a[href*='-post']") != null
                && e.text().length() < 1200) {
                e.remove();
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element sapo = scope.selectFirst("div.article__sapo, p.article__sapo, .article-sapo, .article-summary, .article__summary, .sapo, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractVtc(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.edittor-content[itemprop=articleBody], div.edittor-content, div[itemprop=articleBody]");
        if (body == null) {
            return null;
        }

        body.select(
            ".related-news, .box-related, .box-tinlienquan, .article__relate, .insert-center-related, " +
            ".ads, .advertisement, .adsbygoogle, .article__tag, .box-tag, .tags, " +
            ".social, .share, .article__share, .box-comment, .comment, .author, .article-author, " +
            "script, style, noscript, iframe, form"
        ).remove();

        for (Element e : body.select("div, section, aside")) {
            Element heading = e.selectFirst("h2, h3, h4, .title, .box-title, .box-heading");
            if (heading != null) {
                String h = heading.text() == null ? "" : heading.text().trim();
                if (h.equalsIgnoreCase("Tin liên quan") || h.equalsIgnoreCase("Đọc thêm")
                    || h.equalsIgnoreCase("Xem thêm")) {
                    e.remove();
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();

        Element sapo = scope.selectFirst("h2.sapo, .sapo, .excerpt, .article-sapo, [data-role=sapo]");
        if (sapo == null) {
            Element cw = scope.selectFirst(".content-wrapper h2.font18, .content-wrapper h2, .detail-sapo");
            if (cw != null && !isDescendant(cw, body)) sapo = cw;
        }
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                String prefix = "";
                Element prev = sapo.previousElementSibling();
                if (prev != null) {
                    String pt = prev.text() == null ? "" : prev.text().trim();
                    if (pt.toLowerCase().contains("vtc news")) prefix = pt + " ";
                }
                sb.append("<p>").append(escapeHtml(deEntitize(prefix + sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            String prefix = "";
            Element prev = sapo.previousElementSibling();
            if (prev != null) {
                String pt = prev.text() == null ? "" : prev.text().trim();
                if (pt.toLowerCase().contains("vtc news")) prefix = pt + " ";
            }
            textBuilder.append(prefix).append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractVietnamNet(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.maincontent.main-content, #maincontent.maincontent, #maincontent, div.maincontent, div.ArticleContent, div.article-content[itemprop=articleBody]");
        if (body == null) {
            return null;
        }

        body.select(
            "article[data-vnnembedtype=article], .ck-cms-wiki-news-full, .vnn-template-noneditable[data-vnnembedtype=article], " +
            ".inner-article, .article-relate, .box-tinlienquan, .box-event, .VnnAds, .ads, .advertisement, .adsbygoogle, " +
            ".article__tag, .box-tag, .tags, .social, .share, .article__share, .box-comment, .comment, .author-info, " +
            ".mce-preview-object, script, style, noscript, iframe, form"
        ).remove();

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();
        Element sapo = scope.selectFirst(".content-detail-sapo, .article-sapo, .sapo, h2.sapo, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            // sapo có thể chứa <p>
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractVietnamPlus(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("div.article__body[itemprop=articleBody], div.article__body.zce-content-body, div.article__body");
        if (body == null) {
            return null;
        }

        body.select(
            ".social-pin, .article__social, .social, .share, .article__share, " +
            ".ads, .advertisement, .adsbygoogle, .banner, [data-platform], " +
            ".article__tag, .tags, .box-tag, .article-tags, .article__author, .author, " +
            ".article__relate, .box-relate, .related-news, .insert-center-related, .tlq, " +
            ".box-comment, .comment, script, style, noscript, iframe, form"
        ).remove();

        for (Element e : body.select("div, section, aside")) {
            Element heading = e.selectFirst("h2, h3, h4, .title, .box-title, .box-heading");
            if (heading != null) {
                String h = heading.text() == null ? "" : heading.text().trim();
                if (h.equalsIgnoreCase("Tin liên quan") || h.equalsIgnoreCase("Đọc thêm")
                    || h.equalsIgnoreCase("Xem thêm") || h.equalsIgnoreCase("Cùng chuyên mục")) {
                    e.remove();
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();
        Element sapo = scope.selectFirst(".article__sapo, .sapo, .details__summary, [data-role=sapo]");
        if (sapo != null && !isDescendant(sapo, body)) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        Element leadFigure = scope.selectFirst("figure.article__avatar, .article__avatar figure, .article__avatar");
        if (leadFigure != null && !isDescendant(leadFigure, body) && leadFigure.selectFirst("img") != null) {
            cleanNode(new Element("div").appendChild(leadFigure.clone()), pageUrl, sb, imgCount, hero);
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !isDescendant(sapo, body)) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    private ExtractedArticle extractVnExpress(Document doc, URL pageUrl) {
        Element body = doc.selectFirst("article.fck_detail, div.fck_detail");
        if (body == null) {
            return null;
        }

        body.select(
            "h1.title-detail, h1, .box-tinlienquanv2, .box_brief_info, .wrap-notebox, " +
            "[data-component-type=tin_xemthem], #article-end, .ads, .banner-ads, .advertisement, .adsbygoogle, " +
            ".article__tag, .tags, .box-tag, .social, .share, .article__share, .box-comment, .comment, " +
            "script, style, noscript, iframe, form"
        ).remove();

        for (Element e : body.select("div, section, aside")) {
            Element heading = e.selectFirst("h2, h3, h4, .title, .box-title, .box-heading");
            if (heading != null) {
                String h = heading.text() == null ? "" : heading.text().trim();
                if (h.equalsIgnoreCase("Xem thêm") || h.equalsIgnoreCase("Tin liên quan")
                    || h.equalsIgnoreCase("Đọc thêm")) {
                    e.remove();
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        int[] imgCount = {0};
        String[] hero = {null};

        Element article = body.closest("article");
        Element scope = article != null ? article : doc.body();
        Element sapo = scope.selectFirst("p.description, .sapo, .article__sapo, [data-role=sapo]");
        boolean sapoInBody = sapo != null && isDescendant(sapo, body);
        if (sapo != null && !sapoInBody) {
            String sapoText = sapo.text() == null ? "" : sapo.text().trim();
            if (!sapoText.isEmpty()) {
                sb.append("<p>").append(escapeHtml(deEntitize(sapoText))).append("</p>");
            }
        }

        cleanNode(body, pageUrl, sb, imgCount, hero);

        StringBuilder textBuilder = new StringBuilder();
        if (sapo != null && !sapoInBody) {
            textBuilder.append(sapo.text()).append(' ');
        }
        textBuilder.append(body.text());
        String text = deEntitize(textBuilder.toString()).trim();
        int textLen = text.length();
        if (textLen < 200) {
            return null;
        }

        return new ExtractedArticle(sb.toString(), textLen, imgCount[0], hero[0]);
    }

    /** Làm sạch và xuất một phần tử, giữ lại chính thẻ đó nếu là thẻ được phép. */
    private static void cleanElement(Element el, URL pageUrl, StringBuilder sb,
                                     int[] imgCount, String[] hero) {
        if (el == null) return;
        String tag = el.tagName().toLowerCase();
        if (ALLOWED_TAGS.contains(tag)) {
            if (tag.equals("img")) {
                // Xử lý img qua cleanNode bằng cách bọc tạm
                Element wrapper = new Element("div");
                wrapper.appendChild(el.clone());
                cleanNode(wrapper, pageUrl, sb, imgCount, hero);
                return;
            }
            if (tag.equals("a")) {
                String href = el.attr("href");
                URL linkUri = resolveUrl(pageUrl, href == null ? "" : href);
                if (linkUri != null) {
                    sb.append("<a href=\"").append(escapeHtml(linkUri.toString())).append("\">");
                } else {
                    sb.append("<span>");
                }
                cleanNode(el, pageUrl, sb, imgCount, hero);
                if (linkUri != null) {
                    sb.append("</a>");
                } else {
                    sb.append("</span>");
                }
                return;
            }
            if (tag.equals("br")) { sb.append("<br/>"); return; }
            if (tag.equals("hr")) { sb.append("<hr/>"); return; }
            if (tag.equals("source")) {
                String src = el.attr("src");
                URL srcUri = (src != null && !src.isBlank()) ? resolveUrl(pageUrl, src) : null;
                String type = el.attr("type");
                sb.append("<source");
                if (srcUri != null) sb.append(" src=\"").append(escapeHtml(srcUri.toString())).append("\"");
                if (type != null && !type.isBlank()) sb.append(" type=\"").append(escapeHtml(type.trim())).append("\"");
                sb.append("/>");
                return;
            }
            if (tag.equals("video")) {
                String src = el.attr("src");
                URL srcUri = (src != null && !src.isBlank()) ? resolveUrl(pageUrl, src) : null;
                String poster = el.attr("poster");
                URL posterUri = (poster != null && !poster.isBlank()) ? resolveUrl(pageUrl, poster) : null;
                String type = el.attr("type");
                sb.append("<video");
                if (srcUri != null && !"blob".equalsIgnoreCase(srcUri.getProtocol())) {
                    sb.append(" src=\"").append(escapeHtml(srcUri.toString())).append("\"");
                }
                if (type != null && !type.isBlank()) sb.append(" type=\"").append(escapeHtml(type.trim())).append("\"");
                if (posterUri != null) sb.append(" poster=\"").append(escapeHtml(posterUri.toString())).append("\"");
                if (el.hasAttr("controls") || true) sb.append(" controls");
                String preload = el.attr("preload");
                if (preload != null && !preload.isBlank()) sb.append(" preload=\"").append(escapeHtml(preload.trim())).append("\"");
                String dataWidth = el.attr("data-width");
                if (dataWidth != null && !dataWidth.isBlank()) sb.append(" data-width=\"").append(escapeHtml(dataWidth.trim())).append("\"");
                String dataHeight = el.attr("data-height");
                if (dataHeight != null && !dataHeight.isBlank()) sb.append(" data-height=\"").append(escapeHtml(dataHeight.trim())).append("\"");
                String width = el.attr("width");
                if (width != null && !width.isBlank()) sb.append(" width=\"").append(escapeHtml(width.trim())).append("\"");
                String height = el.attr("height");
                if (height != null && !height.isBlank()) sb.append(" height=\"").append(escapeHtml(height.trim())).append("\"");
                String cls = el.attr("class");
                if (cls != null && !cls.isBlank()) sb.append(" class=\"").append(escapeHtml(cls.trim())).append("\"");
                if (el.hasAttr("playsinline")) sb.append(" playsinline=\"playsinline\"");
                if (el.hasAttr("webkit-playsinline")) sb.append(" webkit-playsinline=\"true\"");
                String style = el.attr("style");
                if (style != null && !style.isBlank()) sb.append(" style=\"").append(escapeHtml(style.trim())).append("\"");
                sb.append(">");
                cleanNode(el, pageUrl, sb, imgCount, hero);
                sb.append("</video>");
                return;
            }
            sb.append('<').append(tag).append('>');
            cleanNode(el, pageUrl, sb, imgCount, hero);
            sb.append("</").append(tag).append('>');
            return;
        }
        cleanNode(el, pageUrl, sb, imgCount, hero);
    }

    private static boolean isDescendant(Element node, Element ancestor) {
        if (node == null || ancestor == null) return false;
        Element p = node.parent();
        while (p != null) {
            if (p == ancestor) return true;
            p = p.parent();
        }
        return false;
    }

    private static String textFromNodes(Element... nodes) {
        StringBuilder sb = new StringBuilder();
        for (Element n : nodes) {
            if (n == null) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(n.text());
        }
        return sb.toString();
    }

    /**
     * Trích xuất tên tác giả từ HTML trang chi tiết.
     * Tìm theo các selector phổ biến của báo Việt Nam, fallback thẻ meta.
     */
    public String extractAuthor(Document doc) {
        String[] selectors = {
            ".author", ".author-name", ".byline", ".writer",
            "[itemprop=author]", ".entry-author", ".article-author",
            ".author-detail", ".post-author", ".tc-author", ".vne-author",
            ".author-info", ".author-wrap", ".article__author", ".detail__author"
        };
        for (String sel : selectors) {
            Element el = doc.selectFirst(sel);
            if (el != null) {
                String text = el.text().trim();
                if (!text.isEmpty()) return text;
            }
        }
        // Fallback: tìm thẻ meta author.
        Element meta = doc.selectFirst("meta[name=author], meta[property=article:author]");
        if (meta != null) {
            String content = meta.attr("content");
            if (content != null && !content.isBlank()) return content.trim();
        }
        return null;
    }

    /* ---------- Noise removal ---------- */

    private static void dropElements(Document doc, String... tags) {
        for (String tag : tags) {
            doc.getElementsByTag(tag).remove();
        }
    }

    private static void dropElementsByClass(Document doc, String cls) {
        // 1) Token khớp chính xác (class="... cls ...")
        String tokenQuery = String.format("[class~=(?:^|\\s)%s(?:\\s|$)]", java.util.regex.Pattern.quote(cls));
        Elements byToken = doc.select(tokenQuery);
        for (Element el : byToken) {
            if (shouldDropElement(el)) {
                el.remove();
            }
        }
        // 2) Token có chứa keyword như một phần (vd: article-relate chứa "relate"/"related", sda_middle chứa "sda")
        //    Dùng selector substring trên thuộc tính class và kiểm tra ranh giới ký tự để tránh match sai.
        String needle = cls.toLowerCase();
        for (Element el : doc.select("[class*=" + cls + "]")) {
            if (el.parent() == null) continue; // đã bị loại bỏ khỏi DOM
            String classAttr = el.className();
            if (classAttr == null || classAttr.isEmpty()) continue;
            String[] tokens = classAttr.toLowerCase().split("\\s+");
            boolean matched = false;
            for (String t : tokens) {
                if (t.equals(needle) || t.contains(needle)) {
                    matched = true;
                    break;
                }
            }
            if (matched && shouldDropElement(el)) {
                el.remove();
            }
        }
    }

    /** Chỉ loại bỏ phần tử khối/nhiễu, tránh xóa nhầm liên kết/thẻ inline trong nội dung (vd: a.cms-relate). */
    private static boolean shouldDropElement(Element el) {
        String tag = el.tagName().toLowerCase();
        // Không xóa cấu trúc gốc hoặc phần tử là/chứa thân bài chính.
        if ("body".equals(tag) || "html".equals(tag)) {
            return false;
        }
        if (el.hasAttr("itemprop") && "articleBody".equalsIgnoreCase(el.attr("itemprop"))) {
            return false;
        }
        if (!el.select("[itemprop=articleBody]").isEmpty()) {
            return false;
        }
        // Không xóa thẻ inline chứa nội dung văn bản; chỉ xóa khi là khối/chứa nhúng
        if ("a".equals(tag) || "span".equals(tag) || "strong".equals(tag) || "em".equals(tag)
                || "b".equals(tag) || "i".equals(tag) || "u".equals(tag) || "small".equals(tag)
                || "mark".equals(tag) || "label".equals(tag)) {
            return false;
        }
        return true;
    }

    private static String extractBackgroundImageUrl(String style) {
        if (style == null || style.isBlank()) return null;
        // match url("...") or url('...') or url(...)
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("background-image\\s*:\\s*url\\((['\"]?)([^)'\"]+)\\1\\)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(style);
        if (m.find()) {
            return m.group(2).trim();
        }
        return null;
    }

    /* ---------- Scoring ---------- */

    private static int paragraphTextLength(Element node) {
        Elements ps = node.select("p, h2, h3, li");
        int sum = 0;
        for (Element p : ps) {
            sum += p.text().length();
        }
        return sum;
    }

    /* ---------- Clean HTML ---------- */

    private static void cleanNode(Element node, URL pageUrl, StringBuilder sb,
                                  int[] imgCount, String[] hero) {
        for (Node child : node.childNodes()) {
            if (child instanceof org.jsoup.nodes.TextNode) {
                String text = deEntitize(((org.jsoup.nodes.TextNode) child).text());
                if (!text.isBlank()) {
                    sb.append(escapeHtml(text));
                }
                continue;
            }
            if (!(child instanceof Element)) {
                continue;
            }
            Element el = (Element) child;
            String tag = el.tagName().toLowerCase();

            if (tag.equals("script") || tag.equals("style") || tag.equals("noscript")
                || tag.equals("iframe") || tag.equals("form")) {
                continue;
            }

            String clsLower = el.className() == null ? "" : el.className().toLowerCase();
            if (clsLower.contains("readmore") || clsLower.contains("return-thread") || clsLower.contains("thread-body")) {
                continue;
            }

            if (!ALLOWED_TAGS.contains(tag)) {
                // Div/video có ảnh nền hoặc poster (vd: video poster) → giữ lại như ảnh.
                String bgUrl = firstNonBlank(
                    el.attr("poster"),
                    el.attr("data-poster"),
                    extractBackgroundImageUrl(el.attr("style"))
                );
                if (bgUrl != null && !bgUrl.isBlank()) {
                    URL imgUri = resolveUrl(pageUrl, bgUrl);
                    if (imgUri != null) {
                        String srcLower = imgUri.toString().toLowerCase();
                        boolean inArticleAvatar = el.closest("figure.article__avatar, .article__avatar") != null;
                        if (!inArticleAvatar && ((srcLower.contains("avatar") && !srcLower.contains("video") && !srcLower.contains("poster"))
                            || srcLower.contains("logo")
                            || srcLower.contains("icon") || srcLower.contains("sprite")
                            || srcLower.contains("placeholder"))) {
                            String alt = escapeHtml(deEntitize(el.attr("aria-label")));
                            if (alt.isBlank()) alt = escapeHtml(deEntitize(el.attr("title")));
                            if (alt.isBlank()) alt = escapeHtml(deEntitize(el.attr("alt")));
                            sb.append("<img src=\"").append(escapeHtml(imgUri.toString()))
                              .append("\" alt=\"").append(alt).append("\" />");
                            imgCount[0]++;
                            if (hero[0] == null) hero[0] = imgUri.toString();
                        }
                    }
                }
                // Không cho phép → unwrap, giữ nội dung con.
                cleanNode(el, pageUrl, sb, imgCount, hero);
                continue;
            }

            if (tag.equals("img")) {
                String src = firstNonBlank(
                    el.attr("data-large-src"),
                    el.attr("data-original"),
                    el.attr("data-src"),
                    el.attr("data-lazy-src")
                );
                if (src == null || src.isBlank()) {
                    src = el.attr("src");
                }
                // Bỏ qua ảnh placeholder data:image/...
                if (src != null && src.toLowerCase().startsWith("data:image/")) {
                    String real = firstNonBlank(
                        el.attr("data-large-src"),
                        el.attr("data-original"),
                        el.attr("data-src"),
                        el.attr("data-lazy-src")
                    );
                    if (real != null && !real.isBlank()) {
                        src = real;
                    }
                }
                if (src == null || src.isBlank() || src.toLowerCase().startsWith("data:image/")) {
                    continue;
                }
                URL imgUri = resolveUrl(pageUrl, src);
                if (imgUri == null) {
                    continue;
                }
                String srcLower = imgUri.toString().toLowerCase();
                boolean inArticleAvatar = el.closest("figure.article__avatar, .article__avatar") != null;
                if (!inArticleAvatar && ((srcLower.contains("avatar") && !srcLower.contains("video") && !srcLower.contains("poster"))
                    || srcLower.contains("logo")
                    || srcLower.contains("icon") || srcLower.contains("sprite")
                    || srcLower.contains("placeholder"))) {
                    continue;
                }
                String alt = escapeHtml(deEntitize(el.attr("alt")));
                sb.append("<img src=\"").append(escapeHtml(imgUri.toString()))
                  .append("\" alt=\"").append(alt).append("\" />");
                imgCount[0]++;
                if (hero[0] == null) {
                    hero[0] = imgUri.toString();
                }
                continue;
            }

            if (tag.equals("a")) {
                String href = el.attr("href");
                URL linkUri = resolveUrl(pageUrl, href == null ? "" : href);
                if (linkUri != null) {
                    sb.append("<a href=\"").append(escapeHtml(linkUri.toString())).append("\">");
                } else {
                    sb.append("<span>");
                }
                cleanNode(el, pageUrl, sb, imgCount, hero);
                if (linkUri != null) {
                    sb.append("</a>");
                } else {
                    sb.append("</span>");
                }
                continue;
            }

            if (tag.equals("ul") || tag.equals("ol") || tag.equals("li") || tag.equals("table")
                || tag.equals("thead") || tag.equals("tbody") || tag.equals("tr")
                || tag.equals("blockquote") || tag.equals("figure") || tag.equals("figcaption")) {
                sb.append('<').append(tag).append('>');
                cleanNode(el, pageUrl, sb, imgCount, hero);
                sb.append("</").append(tag).append('>');
                continue;
            }

            if (tag.equals("td") || tag.equals("th") || tag.equals("caption")) {
                sb.append('<').append(tag).append('>');
                cleanNode(el, pageUrl, sb, imgCount, hero);
                sb.append("</").append(tag).append('>');
                continue;
            }

            if (tag.equals("br")) {
                sb.append("<br/>");
                continue;
            }

            if (tag.equals("hr")) {
                sb.append("<hr/>");
                continue;
            }

            if (tag.equals("source")) {
                String src = el.attr("src");
                URL srcUri = (src != null && !src.isBlank()) ? resolveUrl(pageUrl, src) : null;
                String type = el.attr("type");
                sb.append("<source");
                if (srcUri != null) sb.append(" src=\"").append(escapeHtml(srcUri.toString())).append("\"");
                if (type != null && !type.isBlank()) sb.append(" type=\"").append(escapeHtml(type.trim())).append("\"");
                sb.append("/>");
                continue;
            }

            if (tag.equals("video")) {
                String src = el.attr("src");
                URL srcUri = (src != null && !src.isBlank()) ? resolveUrl(pageUrl, src) : null;
                String poster = el.attr("poster");
                URL posterUri = (poster != null && !poster.isBlank()) ? resolveUrl(pageUrl, poster) : null;
                String type = el.attr("type");
                sb.append("<video");
                if (srcUri != null && !"blob".equalsIgnoreCase(srcUri.getProtocol())) {
                    sb.append(" src=\"").append(escapeHtml(srcUri.toString())).append("\"");
                }
                if (type != null && !type.isBlank()) sb.append(" type=\"").append(escapeHtml(type.trim())).append("\"");
                if (posterUri != null) sb.append(" poster=\"").append(escapeHtml(posterUri.toString())).append("\"");
                if (el.hasAttr("controls") || true) sb.append(" controls");
                String preload = el.attr("preload");
                if (preload != null && !preload.isBlank()) sb.append(" preload=\"").append(escapeHtml(preload.trim())).append("\"");
                String dataWidth = el.attr("data-width");
                if (dataWidth != null && !dataWidth.isBlank()) sb.append(" data-width=\"").append(escapeHtml(dataWidth.trim())).append("\"");
                String dataHeight = el.attr("data-height");
                if (dataHeight != null && !dataHeight.isBlank()) sb.append(" data-height=\"").append(escapeHtml(dataHeight.trim())).append("\"");
                String width = el.attr("width");
                if (width != null && !width.isBlank()) sb.append(" width=\"").append(escapeHtml(width.trim())).append("\"");
                String height = el.attr("height");
                if (height != null && !height.isBlank()) sb.append(" height=\"").append(escapeHtml(height.trim())).append("\"");
                String cls = el.attr("class");
                if (cls != null && !cls.isBlank()) sb.append(" class=\"").append(escapeHtml(cls.trim())).append("\"");
                if (el.hasAttr("playsinline")) sb.append(" playsinline=\"playsinline\"");
                if (el.hasAttr("webkit-playsinline")) sb.append(" webkit-playsinline=\"true\"");
                String style = el.attr("style");
                if (style != null && !style.isBlank()) sb.append(" style=\"").append(escapeHtml(style.trim())).append("\"");
                sb.append(">");
                cleanNode(el, pageUrl, sb, imgCount, hero);
                sb.append("</video>");
                continue;
            }

            // default: giữ thẻ, duyệt con, đóng thẻ.
            sb.append('<').append(tag).append('>');
            cleanNode(el, pageUrl, sb, imgCount, hero);
            sb.append("</").append(tag).append('>');
        }
    }

    /* ---------- Helpers ---------- */

    private static String firstNonBlank(String... values) {
        if (values == null) return null;
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }

    private static URL resolveUrl(URL base, String spec) {
        try {
            return new URL(base, spec);
        } catch (MalformedURLException e) {
            return null;
        }
    }

    private static String deEntitize(String s) {
        // Jsoup's text() already decodes entities, but keep for safety.
        return s == null ? "" : s;
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
