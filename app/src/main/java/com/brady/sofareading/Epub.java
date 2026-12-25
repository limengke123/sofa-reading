package com.brady.sofareading;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Minimal reflowable-EPUB parser: metadata, spine XHTML -> paragraphs -> sentences. Pure Java. */
public class Epub {
    public static class ParaData {
        public String section = "";
        public String text = "";
        public List<String> sentences = new ArrayList<>();
        /** True for a heading promoted to its own reading unit: article
         *  headings often carry the thesis ("You aren't where you want to
         *  be because..."), so navigation/AI must not skip them. */
        public boolean heading = false;
        /** False when dash-chunking changed the sentence count vs the old
         *  punctuation-only split, so index-keyed caches/marks from before
         *  may point at a different chunk in this paragraph. */
        public boolean splitStable = true;
    }
    public static class Book {
        public String title = "";
        public String author = "";
        /** Normalized language code (en/fr/es/de/it/ja/zh/...), "" if unknown. */
        public String lang = "";
        public byte[] cover;
        public String coverExt = "jpg";
        public List<ParaData> paras = new ArrayList<>();
        public int wordCount = 0;
    }

    public static Book parse(File file) throws Exception {
        return parse(file, false);
    }

    /** Metadata + cover only, without extracting/splitting the body text.
     *  Used to refresh the bookshelf quickly; the full parse happens when
     *  the book is opened (or in the background to fill in para counts). */
    public static Book parseMetadata(File file) throws Exception {
        return parse(file, true);
    }

    private static Book parse(File file, boolean metadataOnly) throws Exception {
        Book book = new Book();
        try (ZipFile zip = new ZipFile(file)) {
            Map<String, ZipEntry> entries = new HashMap<>();
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                entries.put(normalize(e.getName()), e);
            }
            String container = readText(zip, entries.get("META-INF/container.xml"));
            String opfPath = attr(container, "rootfile", "full-path");
            if (opfPath == null) throw new Exception("不是有效的 EPUB（缺 container.xml）");
            String opf = readText(zip, entries.get(normalize(opfPath)));
            if (opf == null) throw new Exception("不是有效的 EPUB（缺 OPF）");
            String base = dirOf(normalize(opfPath));

            book.title = stripTags(firstGroup(opf, "<dc:title[^>]*>(.*?)</dc:title>"));
            book.author = stripTags(firstGroup(opf, "<dc:creator[^>]*>(.*?)</dc:creator>"));
            book.lang = normalizeLang(stripTags(firstGroup(opf, "<dc:language[^>]*>(.*?)</dc:language>")));
            if (book.title.isEmpty()) book.title = file.getName().replaceAll("(?i)\\.epub$", "");

            Map<String, String[]> manifest = new HashMap<>(); // id -> [href, media-type, properties]
            Matcher items = Pattern.compile("<item\\s+[^>]*>", Pattern.CASE_INSENSITIVE).matcher(opf);
            while (items.find()) {
                String tag = items.group();
                String id = attr(tag, null, "id");
                if (id != null) manifest.put(id, new String[]{attr(tag, null, "href"), attr(tag, null, "media-type"), attr(tag, null, "properties")});
            }
            // cover
            String coverId = null;
            Matcher metas = Pattern.compile("<meta\\s+[^>]*>", Pattern.CASE_INSENSITIVE).matcher(opf);
            while (metas.find()) {
                if ("cover".equals(attr(metas.group(), null, "name"))) coverId = attr(metas.group(), null, "content");
            }
            for (Map.Entry<String, String[]> e : manifest.entrySet()) {
                boolean isCover = e.getKey().equals(coverId)
                        || (e.getValue()[2] != null && e.getValue()[2].contains("cover-image"));
                if (isCover && e.getValue()[0] != null) {
                    ZipEntry ce = entries.get(resolve(base, e.getValue()[0]));
                    if (ce != null) {
                        book.cover = readBytes(zip, ce);
                        String n = ce.getName().toLowerCase();
                        book.coverExt = n.endsWith(".png") ? "png" : "jpg";
                    }
                    break;
                }
            }
            if (metadataOnly) return book;
            // spine in reading order
            List<String> spine = new ArrayList<>();
            Matcher refs = Pattern.compile("<itemref\\s+[^>]*>", Pattern.CASE_INSENSITIVE).matcher(opf);
            while (refs.find()) {
                String idref = attr(refs.group(), null, "idref");
                String[] item = idref == null ? null : manifest.get(idref);
                if (item != null && item[0] != null) spine.add(resolve(base, item[0]));
            }
            String section = "";
            for (String path : spine) {
                String html = readText(zip, entries.get(path));
                if (html == null) continue;
                String lowerPath = path.toLowerCase();
                if (lowerPath.matches(".*(cover|titlepage|title-page|copyright|toc|nav|colophon|frontmatter).*\\.x?html?$")
                        || html.matches("(?is).*epub:type\\s*=\\s*\"(frontmatter|cover|titlepage|copyright-page|toc)\".*")) {
                    continue;
                }
                section = extractBlocks(html, section, book);
            }
        }
        if (book.paras.isEmpty()) throw new Exception("EPUB 里没解析到正文（可能是固定版式或加密书）");
        if (book.lang.isEmpty()) {
            StringBuilder sample = new StringBuilder();
            for (ParaData pd : book.paras) {
                sample.append(pd.text).append(' ');
                if (sample.length() > 8000) break;
            }
            book.lang = detectLanguage(sample.toString());
        }
        return book;
    }

    /** Every real heading is a reading unit, however short; only generic
     *  containers, contents/copyright labels, the book title itself and
     *  bare numbers are not. */
    public static boolean isReadableHeading(String text, String bookTitle) {
        if (text == null) return false;
        String t = text.trim();
        if (t.length() < 2) return false;
        if (t.equals("原文") || t.equals("正文") || t.equals("原文内容")
                || t.equals("正文内容") || t.equals("目录") || t.equals("版权信息")) {
            return false;
        }
        String lower = t.toLowerCase();
        if (lower.equals("contents") || lower.equals("table of contents")
                || lower.equals("copyright") || lower.equals("title page")) {
            return false;
        }
        if (bookTitle != null && t.equalsIgnoreCase(bookTitle.trim())) return false;
        if (t.matches("^\\d{1,4}$")) return false;
        return true;
    }

    static String extractBlocks(String html, String section, Book book) {
        html = html.replaceAll("(?is)<script.*?</script>", " ")
                   .replaceAll("(?is)<style.*?</style>", " ")
                   .replaceAll("(?is)<head.*?</head>", " ")
                   .replaceAll("(?is)<a[^>]*epub:type\\s*=\\s*\"noteref\"[^>]*>.*?</a>", " ")
                   .replaceAll("(?is)<sup[^>]*>.*?</sup>", " ");
        // Stack-based block extraction: text goes to the innermost block,
        // so <blockquote><p>..</p></blockquote> yields the paragraph once.
        Pattern token = Pattern.compile("(?is)<(/?)(h[1-6]|p|li|blockquote|pre)(\\s[^>]*)?>");
        Matcher m = token.matcher(html);
        List<String[]> stack = new ArrayList<>(); // [tag, text]
        int last = 0;
        boolean found = false;
        while (m.find()) {
            String between = html.substring(last, m.start());
            if (!stack.isEmpty()) stack.get(stack.size() - 1)[1] += " " + between;
            last = m.end();
            String tag = m.group(2).toLowerCase();
            if (m.group(1).isEmpty()) {
                stack.add(new String[]{tag, ""});
            } else {
                // pop up to and including the matching tag (tolerates malformed nesting)
                for (int i = stack.size() - 1; i >= 0; i--) {
                    String[] ctx = stack.remove(i);
                    String text = cleanText(ctx[1]);
                    if (ctx[0].startsWith("h")) {
                        // Generated intensive-reading EPUBs wrap the body in a
                        // generic "原文" heading; it is not a real section.
                        if (text.equals("原文") || text.equals("正文")
                                || text.equals("原文内容") || text.equals("正文内容")) {
                            section = "";
                        } else if (!text.isEmpty()) {
                            section = text;
                            if (isReadableHeading(text, book.title)
                                    && (book.paras.isEmpty()
                                        || !book.paras.get(book.paras.size() - 1).text.equals(text))) {
                                ParaData hd = new ParaData();
                                hd.section = section;
                                hd.text = text;
                                hd.heading = true;
                                fillSentences(hd, text);
                                hd.splitStable = false;
                                if (!hd.sentences.isEmpty()) {
                                    book.paras.add(hd);
                                    book.wordCount += text.split("\\s+").length;
                                    found = true;
                                }
                            }
                        }
                    } else if (text.length() >= 2 && !text.equals(section)
                            && !text.matches("^\\d{1,4}$")
                            && (book.paras.isEmpty()
                                || !book.paras.get(book.paras.size() - 1).text.equals(text))) {
                        ParaData pd = new ParaData();
                        pd.section = section;
                        pd.text = text;
                        fillSentences(pd, text);
                        if (!pd.sentences.isEmpty()) {
                            book.paras.add(pd);
                            book.wordCount += text.split("\\s+").length;
                            found = true;
                        }
                    }
                    if (ctx[0].equals(tag)) break;
                }
            }
        }
        if (!found) {
            String text = cleanText(html.replaceAll("(?i)</(div|br|tr)>", "\n"));
            for (String line : text.split("\n")) {
                line = line.trim();
                if (line.length() < 20) continue;
                ParaData pd = new ParaData();
                pd.section = section;
                pd.text = line;
                fillSentences(pd, line);
                if (!pd.sentences.isEmpty()) book.paras.add(pd);
            }
        }
        return section;
    }

    /** Normalize a dc:language value ("fr-FR", "fra", "French") to a code. */
    public static String normalizeLang(String raw) {
        if (raw == null) return "";
        String v = raw.trim().toLowerCase();
        if (v.isEmpty()) return "";
        String[][] names = {
            {"english", "en"}, {"french", "fr"}, {"français", "fr"}, {"spanish", "es"},
            {"español", "es"}, {"german", "de"}, {"deutsch", "de"}, {"italian", "it"},
            {"italiano", "it"}, {"portuguese", "pt"}, {"português", "pt"},
            {"japanese", "ja"}, {"chinese", "zh"}, {"korean", "ko"}, {"russian", "ru"},
            {"dutch", "nl"}, {"arabic", "ar"},
            {"eng", "en"}, {"fra", "fr"}, {"fre", "fr"}, {"spa", "es"}, {"deu", "de"},
            {"ger", "de"}, {"ita", "it"}, {"por", "pt"}, {"jpn", "ja"}, {"zho", "zh"},
            {"chi", "zh"}, {"kor", "ko"}, {"rus", "ru"}, {"nld", "nl"}, {"dut", "nl"},
            {"ara", "ar"},
        };
        for (String[] n : names) if (v.equals(n[0])) return n[1];
        String code = v.split("[-_]")[0];
        return code.matches("[a-z]{2,3}") ? code : "";
    }

    /**
     * Heuristic language detection from a text sample: script first
     * (kana/hangul/cyrillic/CJK), then stopword scoring for Latin-script
     * languages with accent bonuses. Returns "" when unsure.
     */
    public static String detectLanguage(String text) {
        if (text == null || text.trim().length() < 40) return "";
        int kana = 0, hangul = 0, cyrillic = 0, cjk = 0, arabic = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 0x3040 && c <= 0x30FF) || (c >= 0x31F0 && c <= 0x31FF)) kana++;
            else if (c >= 0xAC00 && c <= 0xD7AF) hangul++;
            else if (c >= 0x0400 && c <= 0x04FF) cyrillic++;
            else if (c >= 0x4E00 && c <= 0x9FFF) cjk++;
            else if (c >= 0x0600 && c <= 0x06FF) arabic++;
        }
        if (kana > 10) return "ja";
        if (hangul > 10) return "ko";
        if (cyrillic > 10) return "ru";
        if (arabic > 10) return "ar";
        if (cjk > 10) return "zh";
        String[][] stopwords = {
            {"en", "the and of to in is was for with as by that it from or an be this have not are were but they you he she we"},
            {"fr", "le la les des du est je tu il elle nous vous ils une dans que qui ne pas sur avec aux ce cette sont mais pour plus par au en et"},
            {"es", "el los las una en es que del se por con su al lo como más pero sus ya este esta son para también muy sin sobre entre cuando todo"},
            {"de", "der die das und ist ein eine ich nicht es von zu mit sich des auf für im dem als auch an werden aus er hat dass sie nach wird bei einer einem"},
            {"it", "il lo gli di che è uno con della dei delle per non si come ma anche sono questo questa nel nella più io lui lei noi loro"},
            {"pt", "os as um uma em do da dos das que é não com por para no na como mais ao ele tem seu sua foi são também muito já"},
        };
        Map<String, Integer> score = new HashMap<>();
        Matcher words = Pattern.compile("[a-zà-ÿœæ]+").matcher(text.toLowerCase());
        int total = 0;
        while (words.find() && total < 3000) {
            String w = words.group();
            total++;
            for (String[] lang : stopwords) {
                for (String sw : lang[1].split(" ")) {
                    if (sw.equals(w)) {
                        Integer cur = score.get(lang[0]);
                        score.put(lang[0], cur == null ? 1 : cur + 1);
                        break;
                    }
                }
            }
        }
        // Accent bonuses break ties between close Romance languages.
        String lower = text.toLowerCase();
        score.merge("fr", Math.min(12, countChars(lower, "éèêàçù") * 2), Integer::sum);
        score.merge("es", Math.min(12, countChars(lower, "ñ¡¿") * 3), Integer::sum);
        score.merge("de", Math.min(12, countChars(lower, "äöüß") * 3), Integer::sum);
        score.merge("pt", Math.min(12, countChars(lower, "ãõ") * 3), Integer::sum);
        String best = ""; int bestScore = 0, second = 0;
        for (Map.Entry<String, Integer> e : score.entrySet()) {
            if (e.getValue() > bestScore) { second = bestScore; bestScore = e.getValue(); best = e.getKey(); }
            else if (e.getValue() > second) { second = e.getValue(); }
        }
        if (bestScore >= 6 && bestScore > second * 1.15) return best;
        return "";
    }

    static int countChars(String text, String chars) {
        int n = 0;
        for (int i = 0; i < text.length(); i++) if (chars.indexOf(text.charAt(i)) >= 0) n++;
        return n;
    }

    private static final Pattern ABBREV = Pattern.compile(
            "(?<![\\p{L}])(?:"
            // multi-dot abbreviations first: e.g. i.e. U.S. z.B. d.h. p. ex.
            + "e\\.g|i\\.e|U\\.S|U\\.K|a\\.m|p\\.m|z\\.B|d\\.h|u\\.a|o\\.ä|p\\.\\s?ex|c\\.-à-d|"
            // English
            + "Mr|Mrs|Ms|Dr|Prof|Sr|Jr|St|vs|etc|Fig|Vol|pp|approx|"
            // French
            + "M|Mme|Mmes|Mlle|Mlles|MM|Mgr|art|chap|vol|éd|trad|env|"
            // German
            + "bzw|usw|ca|Nr|Abb|vgl|geb|gest|Dipl|Ing|"
            // Spanish / Portuguese
            + "Sra|Srta|Dra|pág|núm|"
            // Italian
            + "Sig|Dott|Avv|pag"
            + ")\\.",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static void fillSentences(ParaData pd, String text) {
        List<String> base = splitSentencesBase(text);
        pd.sentences = mergeShortSentences(splitDashChunks(base));
        pd.splitStable = base.size() == pd.sentences.size();
    }

    /** Sentence split for Latin/CJK scripts, protecting abbreviations/decimals,
     *  then dash-aware chunking of over-long sentences (see splitDashChunk),
     *  then merging of too-short units into the next one. */
    public static List<String> splitSentences(String text) {
        return mergeShortSentences(splitDashChunks(splitSentencesBase(text)));
    }

    /**
     * A unit of three words or fewer ("No.", "Not really.", "I don't
     * know.") is not worth an AI stop of its own, so it merges forward
     * into the next unit of the same paragraph. Consecutive short units
     * accumulate first ("No. Never." still merges onward; a cluster that
     * grows past three words stands as its own unit). Only units ending
     * in terminal punctuation qualify, so dash-split bullet/clause
     * chunks ("Sleep well", "Reject this -") keep their own stops. A
     * short final unit stays put: merging across paragraphs would break
     * the paragraph highlight/progress structure, a paragraph-final
     * fragment is usually a deliberate punchline, and headings (their
     * own paragraph) must never be merged away.
     */
    static List<String> mergeShortSentences(List<String> units) {
        if (units.size() < 2) return units;
        List<String> out = new ArrayList<>();
        String pending = null;
        for (int i = 0; i < units.size(); i++) {
            String cur = pending == null ? units.get(i) : joinUnits(pending, units.get(i));
            pending = null;
            if (i < units.size() - 1 && wordUnits(cur) <= 3 && endsWithTerminal(cur)) {
                pending = cur;
            } else {
                out.add(cur);
            }
        }
        if (pending != null) out.add(pending);
        return out;
    }

    /** Word count for the short-unit test: letter/digit sequences count
     *  once (apostrophes don't split "don't" / "l'homme"), while scripts
     *  written without spaces (CJK, Thai, Khmer, Myanmar) count per
     *  character, so "好。" is 1 and "我不知道。" is 4. */
    static int wordUnits(String s) {
        int count = 0;
        boolean inWord = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int type = Character.getType(c);
            if (type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK) continue;
            if (isCjk(c) || (c >= 0x0E00 && c <= 0x0E7F)
                    || (c >= 0x1780 && c <= 0x17FF)
                    || (c >= 0x1000 && c <= 0x109F)) {
                count++;
                inWord = false;
            } else if (Character.isLetterOrDigit(c)) {
                if (!inWord) { count++; inWord = true; }
            } else if ((c == '\'' || c == '’') && inWord
                    && i + 1 < s.length() && Character.isLetter(s.charAt(i + 1))) {
                // intra-word apostrophe: keep counting the same word
            } else {
                inWord = false;
            }
        }
        return count;
    }

    /** Join a merged short unit to the next one: a space for spaced
     *  scripts, none after CJK terminal punctuation ("好。我们…" not
     *  "好。 我们…"). */
    private static String joinUnits(String a, String b) {
        String t = a.trim();
        char last = t.isEmpty() ? 0 : t.charAt(t.length() - 1);
        boolean noSpace = last == '。' || last == '！' || last == '？'
                || (!b.isEmpty() && isCjk(b.charAt(0)));
        return noSpace ? a + b : a + " " + b;
    }

    private static boolean endsWithTerminal(String s) {
        String t = s.trim();
        while (!t.isEmpty()
                && "\"'”’»›）)】」』]}".indexOf(t.charAt(t.length() - 1)) >= 0) {
            t = t.substring(0, t.length() - 1).trim();
        }
        if (t.isEmpty()) return false;
        return ".!?。！？…".indexOf(t.charAt(t.length() - 1)) >= 0;
    }

    static List<String> splitSentencesBase(String text) {
        // French typography puts narrow/no-break spaces before punctuation
        // and inside « »; normalize them so the scan below sees plain spaces.
        String t = text.replace("\u200B", "").replace("\uFEFF", "")
                .replaceAll("[\\u00A0\\u2000-\\u200A\\u202F\\u205F]+", " ")
                .replaceAll("\\s+", " ").trim();
        // Shield every dot inside an abbreviation (e.g. -> e\u0001g\u0001)
        Matcher ab = ABBREV.matcher(t);
        StringBuffer shielded = new StringBuffer();
        while (ab.find()) {
            ab.appendReplacement(shielded,
                    Matcher.quoteReplacement(ab.group().replace('.', '\u0001')));
        }
        ab.appendTail(shielded);
        String shield = shielded.toString().replaceAll("(\\d)\\.(\\d)", "$1\u0001$2");
        List<String> out = new ArrayList<>();
        int n = shield.length(), start = 0, i = 0;
        while (i < n) {
            if (".!?。！？…".indexOf(shield.charAt(i)) < 0) { i++; continue; }
            // Consume the whole terminal cluster. An ellipsis may be
            // "...", "…", "……" or spaced ". . ." (Chicago/French style):
            // the spaces between its dots belong to the cluster, otherwise
            // every dot becomes its own "sentence" and navigation stops on
            // each one. A trailing ellipsis after ! ? 。 joins that cluster
            // too ("What? . . ."), never standing alone.
            int j = i, dots = 0, ellipses = 0;
            boolean bang = false, cjkStop = false;
            while (j < n) {
                char d = shield.charAt(j);
                if (d == '.') { dots++; j++; }
                else if (d == '…') { ellipses++; j++; }
                else if (d == '!' || d == '?' || d == '！' || d == '？') { bang = true; j++; }
                else if (d == '。') { cjkStop = true; j++; }
                else if (d == ' ' && j + 1 < n
                        && (shield.charAt(j + 1) == '.' || shield.charAt(j + 1) == '…')
                        && (dots + ellipses > 0 || bang || cjkStop)) j++;
                else break;
            }
            // Closing quotes/brackets after the cluster (« Bonjour. »,
            // “Wait...”) belong to this sentence, not the next one.
            int k = j;
            while (k < n) {
                int save = k;
                while (k < n && shield.charAt(k) == ' ') k++;
                if (k < n && "\"'”’»›）)】」』]}".indexOf(shield.charAt(k)) >= 0) k++;
                else { k = save; break; }
            }
            boolean ellipsis = ellipses > 0 || dots >= 2;
            boolean terminal;
            if (cjkStop) terminal = true;
            else if (bang) {
                // « Viens ! » dit-elle. / “Go!” she said. — a lowercase
                // attribution after ! ? continues the same sentence.
                terminal = !nextMeaningfulIsLowercase(shield, k);
            } else if (!ellipsis) terminal = true; // a single full stop
            else terminal = ellipsisEndsSentence(shield, start, k);
            // A punctuation-only fragment ("...", "— ...") or a bare list
            // marker / initials ("7.", "J. R. R.") never stands alone as a
            // reading unit while more text follows; it attaches forward.
            if (terminal && k < n) {
                String seg = shield.substring(start, k).trim();
                if (!containsLetterOrDigit(seg)
                        || seg.matches("\\d{1,3}[.)]")
                        || seg.matches("(?:\\p{Lu}\\.(?:\\s+|$))+")) terminal = false;
            }
            if (terminal) {
                addSentence(out, shield.substring(start, k));
                start = k;
                while (start < n && shield.charAt(start) == ' ') start++;
                i = start;
            } else {
                i = j; // keep accumulating; closers hold no terminal chars
            }
        }
        if (start < n) {
            String rest = shield.substring(start).trim();
            if (!rest.isEmpty()) {
                if (!containsLetterOrDigit(rest) && !out.isEmpty()) {
                    int last = out.size() - 1;
                    out.set(last, out.get(last) + " " + rest.replace('\u0001', '.'));
                } else addSentence(out, rest);
            }
        }
        if (out.isEmpty() && !t.isEmpty()) out.add(t);
        return out;
    }

    private static void addSentence(List<String> out, String raw) {
        String s = raw.replace('\u0001', '.').trim();
        if (s.isEmpty()) return;
        // A closing guillemet that somehow starts a segment belongs to the
        // previous sentence, not this one.
        if ((s.startsWith("»") || s.startsWith("›")) && !out.isEmpty()) {
            int last = out.size() - 1;
            out.set(last, out.get(last) + " " + s);
        } else out.add(s);
    }

    private static boolean containsLetterOrDigit(String s) {
        for (int i = 0; i < s.length(); i++)
            if (Character.isLetterOrDigit(s.charAt(i))) return true;
        return false;
    }

    private static boolean isCjk(char c) {
        return (c >= 0x3040 && c <= 0x30FF)   // kana
                || (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0x4E00 && c <= 0x9FFF) // han
                || (c >= 0xAC00 && c <= 0xD7AF) // hangul
                || (c >= 0xF900 && c <= 0xFAFF);
    }

    /** True when the next word after position {@code from} starts lowercase
     *  (dialogue attribution: dit-elle, she said, gritó). */
    private static boolean nextMeaningfulIsLowercase(String s, int from) {
        int p = from;
        while (p < s.length() && s.charAt(p) == ' ') p++;
        return p < s.length() && Character.isLowerCase(s.charAt(p));
    }

    /**
     * An ellipsis is a pause, not automatically a full stop. It ends the
     * sentence only when what follows starts a new one: end of paragraph,
     * or a capital/digit (possibly behind an opening quote or dialogue
     * dash). A lowercase or CJK continuation ("Je... je ne sais pas",
     * "我……我不知道", "« ... » dit-elle") keeps the whole sentence as one
     * reading unit instead of leaving a fragment to dissect. English "I"
     * is capitalized mid-sentence, so "I... I think" continues too.
     * A leading/standalone ellipsis (no letters yet) attaches forward.
     */
    private static boolean ellipsisEndsSentence(String s, int segStart, int afterClosers) {
        if (!containsLetterOrDigit(s.substring(segStart, afterClosers))) return false;
        int p = afterClosers;
        while (p < s.length() && s.charAt(p) == ' ') p++;
        if (p >= s.length()) return true;
        if (",;:、，；：!?！？。".indexOf(s.charAt(p)) >= 0) return false;
        int q = p;
        while (q < s.length()
                && " \"'“‘«‹([{（【「『—–-¿¡*_".indexOf(s.charAt(q)) >= 0) q++;
        if (q >= s.length()) return true;
        char first = s.charAt(q);
        if (Character.isLowerCase(first) || isCjk(first)) return false;
        if (Character.isDigit(first)) {
            // "about... 3.5 million" continues; only a list marker
            // ("...”) 7. You defend...") starts a new unit at a digit.
            int r = q;
            while (r < s.length() && Character.isDigit(s.charAt(r))) r++;
            return r < s.length() && (s.charAt(r) == '.' || s.charAt(r) == ')')
                    && r - q <= 3
                    && (r + 1 >= s.length() || s.charAt(r + 1) == ' ');
        }
        if (first == 'I' && (q + 1 >= s.length()
                || !Character.isLetter(s.charAt(q + 1))
                || s.charAt(q + 1) == '\'' || s.charAt(q + 1) == '’')) return false;
        return true;
    }


    /**
     * Authors (Dan Koe especially) join two clauses or flatten a bullet list
     * with " - " instead of terminal punctuation, producing 40-75 word
     * "sentences" that are miserable to dissect one highlight at a time.
     * Split those at the dash, conservatively:
     *  - bullet lists ("- Reject... - Dive...", or 2+ hyphen separators):
     *    every item becomes its own chunk, bullet markers stripped;
     *  - one hyphen in a long sentence (>=24 words): clause split;
     *  - one en/em dash in a very long sentence (>=32 words, both sides
     *    substantial, so "Dissonance – They feel..." labels stay intact);
     *  - paired en/em dashes only when the tail resumes with a conjunction
     *    ("does – we create... – but they don't..."), never for parenthetical
     *    insertions ("resources – which may... – to achieve that").
     * Clause chunks keep the trailing dash so the reader sees the sentence
     * continues; list items do not.
     */
    static List<String> splitDashChunks(List<String> base) {
        List<String> out = new ArrayList<>();
        for (String sentence : base) out.addAll(splitDashChunk(sentence));
        return out;
    }

    static int wordCount(String text) {
        String t = text.trim();
        return t.isEmpty() ? 0 : t.split("\\s+").length;
    }

    static List<String> splitDashChunk(String sentence) {
        String s = sentence.trim();
        boolean listMode = s.matches("^[-–•]\\s+.*");
        String body = listMode ? s.replaceFirst("^[-–•]\\s+", "") : s;
        Matcher m = Pattern.compile("\\s+([-–—])\\s+").matcher(body);
        List<int[]> seps = new ArrayList<>();
        List<String> dashes = new ArrayList<>();
        while (m.find()) {
            seps.add(new int[]{m.start(), m.end()});
            dashes.add(m.group(1));
        }
        List<String> single = new ArrayList<>();
        if (seps.isEmpty()) {
            if (!body.isEmpty()) single.add(body);
            return single;
        }
        List<String> segments = new ArrayList<>();
        int start = 0;
        for (int[] sep : seps) {
            segments.add(body.substring(start, sep[0]).trim());
            start = sep[1];
        }
        segments.add(body.substring(start).trim());

        int hyphenCount = 0;
        for (String d : dashes) if (d.equals("-")) hyphenCount++;
        int total = wordCount(body);
        boolean[] split = new boolean[seps.size()];
        boolean[] clause = new boolean[seps.size()];
        if (listMode || hyphenCount >= 2) {
            for (int i = 0; i < seps.size(); i++) {
                if (dashes.get(i).equals("-")
                        && wordCount(segments.get(i)) >= 2
                        && wordCount(segments.get(i + 1)) >= 2) {
                    split[i] = true;
                }
            }
        } else if (seps.size() == 1) {
            int prev = wordCount(segments.get(0));
            int next = wordCount(segments.get(1));
            if (dashes.get(0).equals("-")) {
                if (total >= 24 && prev >= 4 && next >= 3) split[0] = clause[0] = true;
            } else if (total >= 32 && prev >= 8 && next >= 6) {
                split[0] = clause[0] = true;
            }
        } else if (seps.size() == 2 && hyphenCount == 0 && total >= 32
                && wordCount(segments.get(0)) >= 5
                && wordCount(segments.get(1)) >= 5
                && wordCount(segments.get(2)) >= 5) {
            String first = segments.get(2).trim().split("\\s+")[0]
                    .toLowerCase().replaceAll("[^a-zà-ÿ]", "");
            if (first.matches("but|and|so|yet|however|while|whereas|though|although")) {
                split[0] = clause[0] = true;
                split[1] = clause[1] = true;
            }
        }
        boolean any = false;
        for (boolean b : split) any |= b;
        if (!any) {
            single.add(body);
            return single;
        }
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder(segments.get(0));
        for (int i = 0; i < seps.size(); i++) {
            if (split[i]) {
                if (clause[i]) cur.append(" ").append(dashes.get(i));
                out.add(cur.toString().trim());
                cur = new StringBuilder(segments.get(i + 1));
            } else {
                cur.append(" ").append(dashes.get(i)).append(" ").append(segments.get(i + 1));
            }
        }
        out.add(cur.toString().trim());
        out.removeIf(String::isEmpty);
        return out.isEmpty() ? single : out;
    }

    static String cleanText(String html) {
        String s = html.replaceAll("(?i)<br\\s*/?>", " ");
        s = stripTags(s);
        return s.replaceAll("\\s+", " ").trim();
    }

    static String stripTags(String s) {
        if (s == null) return "";
        s = s.replaceAll("<[^>]+>", " ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
             .replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
             .replace("&#39;", "'").replace("&mdash;", "—").replace("&ndash;", "–")
             .replace("&hellip;", "…").replace("&ldquo;", "“").replace("&rdquo;", "”")
             .replace("&lsquo;", "‘").replace("&rsquo;", "’")
             .replace("&laquo;", "«").replace("&raquo;", "»")
             .replace("&agrave;", "à").replace("&acirc;", "â").replace("&eacute;", "é")
             .replace("&egrave;", "è").replace("&ecirc;", "ê").replace("&euml;", "ë")
             .replace("&icirc;", "î").replace("&iuml;", "ï").replace("&ocirc;", "ô")
             .replace("&ugrave;", "ù").replace("&ucirc;", "û").replace("&uuml;", "ü")
             .replace("&ccedil;", "ç").replace("&oelig;", "œ").replace("&aelig;", "æ")
             .replace("&auml;", "ä").replace("&ouml;", "ö").replace("&szlig;", "ß")
             .replace("&ntilde;", "ñ").replace("&iexcl;", "¡").replace("&iquest;", "¿")
             .replace("&aacute;", "á").replace("&iacute;", "í").replace("&oacute;", "ó")
             .replace("&uacute;", "ú").replace("&atilde;", "ã").replace("&otilde;", "õ");
        Matcher num = Pattern.compile("&#(x?[0-9a-fA-F]+);").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (num.find()) {
            try {
                String g = num.group(1);
                int code = g.startsWith("x") ? Integer.parseInt(g.substring(1), 16) : Integer.parseInt(g);
                num.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf((char) code)));
            } catch (Exception e) {
                num.appendReplacement(sb, " ");
            }
        }
        num.appendTail(sb);
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    static String firstGroup(String text, String regex) {
        if (text == null) return "";
        Matcher m = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.DOTALL).matcher(text);
        return m.find() ? m.group(1) : "";
    }

    static String attr(String xml, String tag, String name) {
        if (xml == null) return null;
        String scope = xml;
        if (tag != null) {
            Matcher tm = Pattern.compile("<" + tag + "\\s+[^>]*>", Pattern.CASE_INSENSITIVE).matcher(xml);
            if (!tm.find()) return null;
            scope = tm.group();
        }
        Matcher m = Pattern.compile(name + "\\s*=\\s*\"([^\"]*)\"|" + name + "\\s*=\\s*'([^']*)'",
                Pattern.CASE_INSENSITIVE).matcher(scope);
        if (!m.find()) return null;
        return m.group(1) != null ? m.group(1) : m.group(2);
    }

    static String normalize(String path) {
        return path.replace('\\', '/').replaceAll("^\\./", "");
    }
    static String dirOf(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? "" : path.substring(0, i + 1);
    }
    static String resolve(String base, String href) {
        try { href = java.net.URLDecoder.decode(href, "UTF-8"); } catch (Exception ignored) {}
        href = href.split("#")[0];
        String joined = href.startsWith("/") ? href.substring(1) : base + href;
        List<String> parts = new ArrayList<>();
        for (String part : joined.split("/")) {
            if (part.equals("..")) { if (!parts.isEmpty()) parts.remove(parts.size() - 1); }
            else if (!part.equals(".") && !part.isEmpty()) parts.add(part);
        }
        return String.join("/", parts);
    }
    static String readText(ZipFile zip, ZipEntry e) throws Exception {
        if (e == null) return null;
        return new String(readBytes(zip, e), StandardCharsets.UTF_8);
    }
    static byte[] readBytes(ZipFile zip, ZipEntry e) throws Exception {
        try (InputStream in = zip.getInputStream(e)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
