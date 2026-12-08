package com.baixatube.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Busca as informações e os links de stream de um vídeo pela API interna do YouTube
 * (InnerTube), usando clientes que devolvem links diretos sem precisar decifrar assinaturas.
 *
 * O YouTube muda essa API com frequência. Se os downloads pararem de funcionar,
 * normalmente basta atualizar as versões dos clientes em CLIENTS.
 */
public final class YouTube {

    private static final String PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";

    static final class Client {
        final String name, version, userAgent, id;
        final String extraJson;

        Client(String name, String version, String id, String userAgent, String extraJson) {
            this.name = name;
            this.version = version;
            this.id = id;
            this.userAgent = userAgent;
            this.extraJson = extraJson;
        }
    }

    static final Client[] CLIENTS = {
            new Client("ANDROID_VR", "1.65.10", "28",
                    "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                    "\"deviceMake\":\"Oculus\",\"deviceModel\":\"Quest 3\",\"androidSdkVersion\":32,\"osName\":\"Android\",\"osVersion\":\"12L\""),
            new Client("IOS", "20.10.4", "5",
                    "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    "\"deviceMake\":\"Apple\",\"deviceModel\":\"iPhone16,2\",\"osName\":\"iPhone\",\"osVersion\":\"18.3.2.22D82\""),
            new Client("ANDROID", "20.10.38", "3",
                    "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip",
                    "\"androidSdkVersion\":30,\"osName\":\"Android\",\"osVersion\":\"11\""),
    };

    public static final class Format {
        public String url, mime, container, codec, qualityLabel, userAgent;
        public int itag, width, height, fps, bitrate;
        public long contentLength;
        public boolean isVideo() { return mime.startsWith("video/"); }
        public boolean isAudio() { return mime.startsWith("audio/"); }
    }

    public static final class VideoInfo {
        public String id, title, author;
        public int lengthSeconds;
        public final List<Format> formats = new ArrayList<>();
    }

    private static final Pattern ID_PATTERN = Pattern.compile(
            "(?:v=|/shorts/|youtu\\.be/|/embed/|/live/|/v/)([A-Za-z0-9_-]{11})");

    public static String extractId(String text) {
        if (text == null) return null;
        text = text.trim();
        Matcher m = ID_PATTERN.matcher(text);
        if (m.find()) return m.group(1);
        if (text.matches("[A-Za-z0-9_-]{11}")) return text;
        return null;
    }

    /** Tenta cada cliente e fica com o que oferece a maior resolução. */
    public static VideoInfo fetch(String id) throws Exception {
        VideoInfo best = null;
        int bestHeight = -1;
        String lastError = "Nenhum cliente respondeu";
        for (Client c : CLIENTS) {
            try {
                VideoInfo info = fetchWith(id, c);
                int h = 0;
                for (Format f : info.formats) if (f.isVideo()) h = Math.max(h, f.height);
                if (h > bestHeight) {
                    best = info;
                    bestHeight = h;
                }
                if (h >= 2160) break;
            } catch (Exception e) {
                lastError = e.getMessage();
            }
        }
        if (best == null || best.formats.isEmpty()) throw new Exception(lastError);
        return best;
    }

    private static VideoInfo fetchWith(String id, Client c) throws Exception {
        String body = "{\"context\":{\"client\":{\"clientName\":\"" + c.name + "\",\"clientVersion\":\"" + c.version
                + "\"," + c.extraJson + ",\"hl\":\"pt\",\"gl\":\"BR\"}},"
                + "\"videoId\":\"" + id + "\",\"contentCheckOk\":true,\"racyCheckOk\":true,"
                + "\"playbackContext\":{\"contentPlaybackContext\":{\"html5Preference\":\"HTML5_PREF_WANTS\"}}}";

        HttpURLConnection conn = (HttpURLConnection) new URL(PLAYER_URL).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("User-Agent", c.userAgent);
        conn.setRequestProperty("X-YouTube-Client-Name", c.id);
        conn.setRequestProperty("X-YouTube-Client-Version", c.version);
        conn.setRequestProperty("Origin", "https://www.youtube.com");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream in = code < 400 ? conn.getInputStream() : conn.getErrorStream();
        if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) in = new GZIPInputStream(in);
        String text = readAll(in);
        conn.disconnect();
        if (code >= 400) throw new Exception("HTTP " + code + " (" + c.name + ")");

        JSONObject json = new JSONObject(text);
        JSONObject ps = json.optJSONObject("playabilityStatus");
        String status = ps != null ? ps.optString("status") : "";
        if (!"OK".equals(status)) {
            String reason = ps != null ? ps.optString("reason", status) : "sem resposta";
            throw new Exception("Vídeo indisponível: " + reason);
        }

        VideoInfo info = new VideoInfo();
        info.id = id;
        JSONObject vd = json.optJSONObject("videoDetails");
        if (vd != null) {
            info.title = vd.optString("title", id);
            info.author = vd.optString("author", "");
            info.lengthSeconds = vd.optInt("lengthSeconds", 0);
        } else info.title = id;

        JSONObject sd = json.optJSONObject("streamingData");
        if (sd == null) throw new Exception("Sem streams (" + c.name + ")");
        JSONArray af = sd.optJSONArray("adaptiveFormats");
        if (af != null) {
            for (int i = 0; i < af.length(); i++) {
                JSONObject o = af.getJSONObject(i);
                String url = o.optString("url", null);
                if (url == null || url.isEmpty()) continue; // precisaria decifrar assinatura
                Format f = new Format();
                f.url = url;
                f.userAgent = c.userAgent;
                f.itag = o.optInt("itag");
                f.mime = o.optString("mimeType", "");
                f.width = o.optInt("width");
                f.height = o.optInt("height");
                f.fps = o.optInt("fps");
                f.bitrate = o.optInt("bitrate");
                f.qualityLabel = o.optString("qualityLabel", "");
                try {
                    f.contentLength = Long.parseLong(o.optString("contentLength", "0"));
                } catch (NumberFormatException e) {
                    f.contentLength = 0;
                }
                String mt = f.mime;
                int semi = mt.indexOf(';');
                String type = semi > 0 ? mt.substring(0, semi) : mt;
                f.container = type.substring(type.indexOf('/') + 1);
                Matcher m = Pattern.compile("codecs=\"([^\"]+)\"").matcher(mt);
                f.codec = m.find() ? m.group(1) : "";
                if (o.has("drmFamilies") || f.contentLength <= 0) continue;
                info.formats.add(f);
            }
        }
        return info;
    }

    static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toString("UTF-8");
    }
}
