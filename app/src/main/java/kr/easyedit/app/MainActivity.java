package kr.easyedit.app;

// 판157 일감77: 쉬운편집 폰판. 폰은 화면만 — PC 쉬운편집 서버(/폰)를 열고, 폰에서만 되는 셋(영상 고르기·말 듣기·갤러리 저장)을 잇는다.
// 판160 일감79: PC 에 못 닿으면 폰 혼자 길(LocalEdit — Media3 Transformer)로 자르기·빠르기·흑백·소리 크게·자막.

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.speech.RecognizerIntent;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    static final int FILE = 1, SPEECH = 2, PICK_LOCAL = 3, PICK_MUSIC = 4, PICK_PROJ = 5;
    static final String PHONE_PATH = "/%ED%8F%B0";   // "/폰"
    static final String PING_PATH = "/%ED%95%91";    // "/핑"
    // 기본 서버 주소 없음 — 사용자가 직접 넣는다
    static final String[] DEFAULTS = {};

    WebView web;
    ValueCallback<Uri[]> fileCb;
    SharedPreferences prefs;
    String server;
    LocalEdit local;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("easyedit", MODE_PRIVATE);
        local = new LocalEdit(this, this::js);
        // 시험용 debug 판에서만 웹 들여다보기를 켠다(손님 release 판은 꺼짐)
        // 12-02 v2.0: 폰에 시험 표시 파일(Android/data/kr.pickycut.app/files/wvdebug)이 있을 때도 켠다 — adb 로만 만들 수 있음
        java.io.File ext = getExternalFilesDir(null);
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                || (ext != null && new java.io.File(ext, "wvdebug").exists()))
            WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setTextZoom(100);
        CookieManager.getInstance().setAcceptCookie(true);
        web.addJavascriptInterface(new Bridge(), "EasyEditPhone");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("video/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "영상 고르기"), FILE);
                } catch (ActivityNotFoundException e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) showOffline();
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                // 12-01 23시: 같은 와이파이에 컴퓨터가 있어도 폰 혼자 만들기로 갈 수 있게 단추를 붙인다.
                if (url == null || url.startsWith("file:") || url.startsWith("data:")) return;
                v.evaluateJavascript("(function(){if(document.getElementById('폰혼자'))return;var m=document.querySelector('main')||document.body;"
                        + "var b=document.createElement('button');b.id='폰혼자';b.textContent='컴퓨터 없이 폰으로만 만들기';"
                        + "b.style.cssText='display:block;width:100%;min-height:56px;margin:16px 0 24px;border:1px solid #D5D8DC;border-radius:14px;background:#fff;color:#171717;font:inherit;font-size:17px;font-weight:600';"
                        + "b.onclick=function(){EasyEditPhone.goLocal()};m.appendChild(b)})()", null);
            }
        });
        setContentView(web);
        showMessage("컴퓨터를 찾는 중이에요…", false);
        findServer();
    }

    List<String> candidates() {
        List<String> c = new ArrayList<>();
        String mine = prefs.getString("addr", "");
        if (!mine.isEmpty()) c.add(mine);
        for (String d : DEFAULTS) if (!c.contains(d)) c.add(d);
        return c;
    }

    void findServer() {
        new Thread(() -> {
            for (String a : candidates()) {
                try {
                    HttpURLConnection h = (HttpURLConnection) new URL(a + PING_PATH).openConnection();
                    h.setConnectTimeout(2500);
                    h.setReadTimeout(2500);
                    int code = h.getResponseCode();   // 200 이든 403(짝 전)이든 닿은 것
                    h.disconnect();
                    if (code > 0) {
                        server = a;
                        runOnUiThread(() -> web.loadUrl(a + PHONE_PATH));
                        return;
                    }
                } catch (Exception ignored) {
                }
            }
            runOnUiThread(this::showOffline);
        }).start();
    }

    void showOffline() {
        // 판160: 컴퓨터에 못 닿으면 폰 혼자 만들기 화면(자르기·빠르기·흑백·소리·자막). 다른 주소 넣기는 그 화면의 '컴퓨터 다시 찾기' 뒤에.
        server = null;
        web.loadUrl("file:///android_asset/local.html");
    }

    void showMessage(String msg, boolean retry) {
        String html = "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>body{font-family:sans-serif;margin:0;background:#f4f6fb;font-size:21px}header{background:#2563eb;color:#fff;padding:18px 20px;font-size:26px;font-weight:800}"
                + "main{padding:20px}button{display:block;width:100%;border:0;border-radius:16px;padding:20px;font-size:23px;font-weight:800;background:#2563eb;color:#fff;margin:14px 0}"
                + "input{width:100%;font-size:20px;padding:12px;border-radius:12px;border:2px solid #cbd5e1;box-sizing:border-box}small{color:#475569}</style></head><body><header>pickycut</header><main>"
                + "<p>" + msg + "</p>"
                + (retry ? "<button onclick='EasyEditPhone.retry()'>다시 찾기</button>"
                + "<p><small>다른 컴퓨터 주소를 쓰려면(예: http://192.168.0.10:8790)</small></p><input id='a' placeholder='http://...:8790'>"
                + "<button style='background:#e8eefc;color:#1d4ed8' onclick='EasyEditPhone.setAddr(document.getElementById(\"a\").value)'>이 주소로 열기</button>" : "")
                + "</main></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
    }

    void js(String fn, String arg) {
        runOnUiThread(() -> web.evaluateJavascript("window." + fn + "&&window." + fn + "(" + JSONObject.quote(arg) + ")", null));
    }

    // 12-01 v1.5 미리보기: 가로채기 206 은 웹화면이 안 받아 줌(끝부분만 되풀이 요청) → 폰 안 127.0.0.1 전용 영상 창구
    java.net.ServerSocket pvSrv;
    final String pvTok = Long.toHexString(new java.security.SecureRandom().nextLong());

    synchronized String previewUrl() {
        try {
            if (pvSrv == null || pvSrv.isClosed()) {
                pvSrv = new java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"));
                final java.net.ServerSocket ss = pvSrv;
                new Thread(() -> {
                    while (!ss.isClosed()) {
                        try { final java.net.Socket so = ss.accept(); new Thread(() -> pvServe(so)).start(); }
                        catch (Exception e) { if (!ss.isClosed()) android.util.Log.w("pickycut", "pv accept " + e); }
                    }
                }).start();
            }
            return "http://127.0.0.1:" + pvSrv.getLocalPort() + "/" + pvTok + "/src";
        } catch (Exception e) {
            android.util.Log.w("pickycut", "pv server " + e);
            return "";
        }
    }

    void pvServe(java.net.Socket so) {
        try (java.net.Socket s = so) {
            s.setSoTimeout(15000);
            java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(s.getInputStream(), "ISO-8859-1"));
            String line = in.readLine();
            if (line == null) return;
            String range = null, h;
            while ((h = in.readLine()) != null && !h.isEmpty())
                if (h.regionMatches(true, 0, "range:", 0, 6)) range = h.substring(6).trim();
            java.io.OutputStream os = new java.io.BufferedOutputStream(s.getOutputStream(), 65536);
            String[] p = line.split(" ");
            Uri u = null;
            boolean isMusic = false;
            java.io.File recF = null;
            if (p.length >= 2 && p[1].startsWith("/" + pvTok + "/")) {
                String rest = p[1].substring(pvTok.length() + 2);
                int q = rest.indexOf('?');
                if (q >= 0) rest = rest.substring(0, q);
                if (rest.equals("m")) { u = local.music; isMusic = true; }
                else if (rest.equals("src")) u = local.srcUri(local.srcs.size() - 1);
                else if (rest.startsWith("r")) recF = new java.io.File(getCacheDir(), "pickycut_rec_" + rest.substring(1).replaceAll("[^A-Za-z0-9_]", "") + ".pcm");
                else if (rest.startsWith("s")) try { u = local.srcUri(Integer.parseInt(rest.substring(1))); } catch (Exception ignored) { }
            }
            if (recF != null && recF.isFile() && recF.length() > 0) {
                // 녹음(날 소리 .pcm)을 44바이트 머리를 붙여 wav 로 내보냄 (44100Hz 모노 16비트, 앞 30MB까지)
                long dl = Math.min(recF.length(), 30L * 1024 * 1024) & ~1L;
                long total = 44 + dl, start = 0, end = total - 1;
                if (range != null && range.startsWith("bytes=")) {
                    String[] r = range.substring(6).split("-", 2);
                    if (!r[0].trim().isEmpty()) start = Long.parseLong(r[0].trim());
                    else if (r.length > 1 && !r[1].trim().isEmpty()) start = Math.max(0, total - Long.parseLong(r[1].trim()));
                    if (!r[0].trim().isEmpty() && r.length > 1 && !r[1].trim().isEmpty()) end = Math.min(end, Long.parseLong(r[1].trim()));
                }
                if (start > end || start >= total) {
                    os.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + total + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1")); os.flush(); return;
                }
                long len = end - start + 1;
                byte[] wh = new byte[44];
                long rate = 44100, byteRate = rate * 2;
                String tag = "RIFF";
                for (int i = 0; i < 4; i++) wh[i] = (byte) tag.charAt(i);
                long rs = 36 + dl;
                for (int i = 0; i < 4; i++) wh[4 + i] = (byte) ((rs >> (8 * i)) & 255);
                String t2 = "WAVEfmt ";
                for (int i = 0; i < 8; i++) wh[8 + i] = (byte) t2.charAt(i);
                wh[16] = 16; wh[20] = 1; wh[22] = 1;
                for (int i = 0; i < 4; i++) wh[24 + i] = (byte) ((rate >> (8 * i)) & 255);
                for (int i = 0; i < 4; i++) wh[28 + i] = (byte) ((byteRate >> (8 * i)) & 255);
                wh[32] = 2; wh[34] = 16;
                String t3 = "data";
                for (int i = 0; i < 4; i++) wh[36 + i] = (byte) t3.charAt(i);
                for (int i = 0; i < 4; i++) wh[40 + i] = (byte) ((dl >> (8 * i)) & 255);
                String hd = (range != null ? "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + start + "-" + end + "/" + total + "\r\n" : "HTTP/1.1 200 OK\r\n")
                        + "Content-Type: audio/wav\r\nAccept-Ranges: bytes\r\nContent-Length: " + len + "\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
                os.write(hd.getBytes("ISO-8859-1"));
                if (!"HEAD".equals(p[0])) {
                    long pos = start, left = len;
                    if (pos < 44) { int n = (int) Math.min(44 - pos, left); os.write(wh, (int) pos, n); pos += n; left -= n; }
                    if (left > 0) {
                        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(recF, "r")) {
                            raf.seek(pos - 44);
                            byte[] b = new byte[65536];
                            while (left > 0) {
                                int c = raf.read(b, 0, (int) Math.min(b.length, left));
                                if (c <= 0) break;
                                os.write(b, 0, c); left -= c;
                            }
                        }
                    }
                }
                os.flush();
                return;
            }
            if (u == null) {
                os.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes("ISO-8859-1")); os.flush(); return;
            }
            boolean head = "HEAD".equals(p[0]);
            try (android.content.res.AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(u, "r")) {
                long total = afd.getLength();
                if (total < 0) total = afd.getParcelFileDescriptor().getStatSize();
                String mime = getContentResolver().getType(u);
                if (isMusic) { if (mime != null && mime.startsWith("video/")) mime = "video/mp4"; else if (mime == null || !mime.startsWith("audio/")) mime = (u.getPath() != null && u.getPath().endsWith(".wav")) ? "audio/wav" : "audio/mpeg"; }
                else if (mime == null || !mime.startsWith("video/")) mime = "video/mp4";
                long start = 0, end = total - 1;
                if (range != null && range.startsWith("bytes=")) {
                    String[] r = range.substring(6).split("-", 2);
                    if (!r[0].trim().isEmpty()) start = Long.parseLong(r[0].trim());
                    else if (r.length > 1 && !r[1].trim().isEmpty()) start = Math.max(0, total - Long.parseLong(r[1].trim()));
                    if (!r[0].trim().isEmpty() && r.length > 1 && !r[1].trim().isEmpty()) end = Math.min(end, Long.parseLong(r[1].trim()));
                }
                if (start > end || start >= total) {
                    os.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + total + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1")); os.flush(); return;
                }
                long len = end - start + 1;
                String hd = (range != null ? "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + start + "-" + end + "/" + total + "\r\n" : "HTTP/1.1 200 OK\r\n")
                        + "Content-Type: " + mime + "\r\nAccept-Ranges: bytes\r\nContent-Length: " + len + "\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n";
                os.write(hd.getBytes("ISO-8859-1"));
                if (!head) {
                    java.nio.channels.FileChannel ch = new java.io.FileInputStream(afd.getFileDescriptor()).getChannel();
                    long pos = Math.max(0, afd.getStartOffset()) + start, left = len;
                    byte[] b = new byte[65536];
                    while (left > 0) {
                        int c = ch.read(java.nio.ByteBuffer.wrap(b, 0, (int) Math.min(b.length, left)), pos);
                        if (c <= 0) break;
                        os.write(b, 0, c); pos += c; left -= c;
                    }
                }
                os.flush();
            }
        } catch (java.net.SocketException ignored) {
            // 웹화면이 앞부분만 읽고 끊는 것은 정상
        } catch (Exception e) {
            android.util.Log.w("pickycut", "pv serve " + e);
        }
    }

    class Bridge {
        @JavascriptInterface
        public void goLocal() { runOnUiThread(MainActivity.this::showOffline); }

        @JavascriptInterface
        public String previewUrl() { return MainActivity.this.previewUrl(); }

        @JavascriptInterface
        public void listen() {
            runOnUiThread(() -> {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
                i.putExtra(RecognizerIntent.EXTRA_PROMPT, "할 일을 말해 주세요 (예: 자막 넣고 앞 3초 잘라줘)");
                try {
                    startActivityForResult(i, SPEECH);
                } catch (ActivityNotFoundException e) {
                    js("말못받음", "이 폰에는 말 알아듣기가 없어요. 칸에 글로 써 주세요.");
                }
            });
        }

        // 판160: 폰 혼자 길
        @JavascriptInterface
        public void pickLocal() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("video/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "영상 고르기"), PICK_LOCAL);
                } catch (ActivityNotFoundException e) {
                    js("골라짐", LocalEdit.err("이 폰에서 영상 고르기 창을 열 수 없어요."));
                }
            });
        }

        @JavascriptInterface
        public void make(String opt) {
            local.make(opt);
        }

        // 12-02 v2.0: 영상 여러 개·음악·귀·자동자막
        @JavascriptInterface
        public String previewUrlOf(int i) {
            String b = MainActivity.this.previewUrl();
            return b.isEmpty() ? "" : b.substring(0, b.length() - 3) + "s" + i;
        }

        @JavascriptInterface
        public String recUrl(String id) {
            String b = MainActivity.this.previewUrl();
            String safe = id == null ? "" : id.replaceAll("[^A-Za-z0-9_]", "");
            return b.isEmpty() || safe.isEmpty() ? "" : b.substring(0, b.length() - 3) + "r" + safe + "?" + System.currentTimeMillis();
        }

        @JavascriptInterface
        public String musicUrl() {
            String b = MainActivity.this.previewUrl();
            return b.isEmpty() ? "" : b.substring(0, b.length() - 3) + "m?" + System.currentTimeMillis();
        }

        @JavascriptInterface
        public void pickMusic() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("audio/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "노래 고르기"), PICK_MUSIC);
                } catch (ActivityNotFoundException e) {
                    js("음악골라짐", LocalEdit.err("이 폰에서 노래 고르기 창을 열 수 없어요."));
                }
            });
        }

        @JavascriptInterface
        public void findImpact(String json) { local.findImpact(json); }

        // 12-02 v2.3b: 사람 가운데 찾기(자동 가운데 맞춤)
        @JavascriptInterface
        public void findPerson(String json) { local.findPerson(json); }

        // 12-02 v2.2: 폰에서 만든 음악·목소리 녹음·글 읽어 주기·사람만 남기기 미리보기
        @JavascriptInterface
        public void useSynth(String kind) { local.useSynth(kind); }

        // 12-02 v2.3: 조용한 곳 찾기·하이라이트 찾기·다른 영상 소리를 음악으로
        @JavascriptInterface
        public void findQuiet(String json) { local.findQuiet(json); }

        @JavascriptInterface
        public void findHits(String json) { local.findHits(json); }

        @JavascriptInterface
        public void pickMusicFromVideo() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("video/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "소리를 가져올 영상 고르기"), PICK_MUSIC);
                } catch (ActivityNotFoundException e) {
                    js("음악골라짐", LocalEdit.err("이 폰에서 영상 고르기 창을 열 수 없어요."));
                }
            });
        }

        @JavascriptInterface
        public String recStart(String id) { return local.recStart(id); }

        @JavascriptInterface
        public String recStop() { return local.recStop(); }

        @JavascriptInterface
        public void ttsSay(String text) { local.ttsSay(text); }

        @JavascriptInterface
        public void bgPreview(String json) { local.bgPreview(json); }

        // 12-03 v2.4: 점 따라가기·흔들림 미리·목소리 들어 보기·제목 그림 미리
        @JavascriptInterface
        public void trackPoint(String json) { local.trackPoint(json); }

        @JavascriptInterface
        public void stabPreview(String json) { local.stabPreview(json); }

        @JavascriptInterface
        public void voiceTry(String json) { local.voiceTry(json); }

        @JavascriptInterface
        public void cardPreview(String json) { local.cardPreview(json); }

        // 12-03 v2.4: 작업 저장 파일 내보내기(다운로드 폴더)·공유 창으로 보내기·불러오기
        @JavascriptInterface
        public void saveProjectFile(String name, String text) {
            new Thread(() -> {
                try {
                    String safe = (name == null ? "작업" : name).replaceAll("[\\\\/:*?\"<>|]", "_");
                    if (safe.isEmpty()) safe = "작업";
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "pickycut_" + safe + "_" + System.currentTimeMillis() / 1000 + ".pkproj.txt");
                    cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/pickycut");
                    Uri item = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (item == null) throw new Exception("insert null");
                    try (OutputStream os = getContentResolver().openOutputStream(item)) { os.write(text.getBytes("UTF-8")); }
                    js("프로젝트저장됨", new JSONObject().put("ok", true).put("msg", "다운로드 폴더의 pickycut 폴더에 저장했어요.").toString());
                } catch (Throwable e) {
                    js("프로젝트저장됨", LocalEdit.err("파일로 저장하지 못했어요. 폰 저장 공간을 보고 다시 눌러 주세요."));
                }
            }).start();
        }

        @JavascriptInterface
        public void shareText(String title, String text) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_SUBJECT, title);
                    i.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, "보낼 곳 고르기"));
                } catch (Throwable e) {
                    js("프로젝트저장됨", LocalEdit.err("공유 창을 열 수 없어요."));
                }
            });
        }

        @JavascriptInterface
        public void pickProject() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(i, PICK_PROJ);
                } catch (ActivityNotFoundException e) {
                    js("프로젝트읽음", "");
                }
            });
        }

        @JavascriptInterface
        public void autoCaption(String json) { local.autoCaption(json); }

        @JavascriptInterface
        public void listenCaption() {
            runOnUiThread(() -> {
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
                i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);   // 폰 기본 말 알아듣기, 인터넷 없이 되면 그 길
                i.putExtra(RecognizerIntent.EXTRA_PROMPT, "자막으로 넣을 말을 해 주세요");
                try {
                    startActivityForResult(i, SPEECH);
                } catch (ActivityNotFoundException e) {
                    js("말못받음", "이 폰에는 말 알아듣기가 없어요. 칸에 글로 써 주세요.");
                }
            });
        }

        @JavascriptInterface
        public void retry() {
            runOnUiThread(() -> {
                showMessage("컴퓨터를 찾는 중이에요…", false);
                findServer();
            });
        }

        @JavascriptInterface
        public void setAddr(String a) {
            a = a == null ? "" : a.trim();
            while (a.endsWith("/")) a = a.substring(0, a.length() - 1);
            if (!a.matches("https?://[A-Za-z0-9.\\-]+(:\\d{1,5})?")) {
                js("alert", "주소 모양이 이상해요. 예: http://192.168.0.10:8790");
                return;
            }
            prefs.edit().putString("addr", a).apply();
            retry();
        }

        @JavascriptInterface
        public void save(String url, String name) {
            new Thread(() -> saveToGallery(url, name)).start();
        }

        // 판161 일감80: 웹 화면(XHR)으로 올리면 이 폰에서 120~140KB/s(같은 폰 curl 1.1MB/s), 끊기면 100% 에서 끝없이 멈췄다.
        // 자바가 고른 영상을 직접 큰 조각으로 보내고, 끊기면 두 번 더 보내고, 그래도 안 되면 쉬운 말로 알린다.
        @JavascriptInterface
        public boolean canUpload() {
            return picked != null && pickedSize > 0 && server != null;
        }

        @JavascriptInterface
        public void upload(String pathAndQuery) {
            if (!canUpload() || pathAndQuery == null || !pathAndQuery.startsWith("/")) {
                js("올림끝", "{\"코드\":0,\"오류\":\"영상을 다시 골라 주세요.\"}");
                return;
            }
            uploadStop = false;
            final Uri u = picked;
            final long size = pickedSize;
            final String url = server + pathAndQuery;
            new Thread(() -> uploadWithRetry(u, size, url)).start();
        }

        @JavascriptInterface
        public void cancelUpload() {
            uploadStop = true;
            HttpURLConnection h = uploading;
            if (h != null) h.disconnect();
        }
    }

    volatile Uri picked;
    volatile long pickedSize = -1;
    volatile boolean uploadStop;
    volatile HttpURLConnection uploading;
    static final int UPLOAD_TRIES = 3;

    void rememberPicked(Uri u) {
        picked = u;
        pickedSize = -1;
        if (u == null) return;
        try (android.database.Cursor c = getContentResolver().query(u, new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) pickedSize = c.getLong(0);
        } catch (Exception ignored) {
        }
        if (pickedSize <= 0) {
            try (android.content.res.AssetFileDescriptor fd = getContentResolver().openAssetFileDescriptor(u, "r")) {
                if (fd != null) pickedSize = fd.getLength();
            } catch (Exception ignored) {
            }
        }
    }

    void uploadWithRetry(Uri u, long size, String url) {
        String last = "컴퓨터에 닿지 않아요. 컴퓨터가 켜져 있는지, 같은 와이파이인지 봐 주세요.";
        for (int t = 1; t <= UPLOAD_TRIES && !uploadStop; t++) {
            if (t > 1) {
                js("올림진행", "{\"보냄\":0,\"전체\":" + size + ",\"다시\":" + t + "}");
                try { Thread.sleep(2000L * (t - 1)); } catch (InterruptedException ignored) { }
                if (uploadStop) break;
            }
            HttpURLConnection h = null;
            try {
                h = (HttpURLConnection) new URL(url).openConnection();
                uploading = h;
                h.setRequestMethod("POST");
                h.setDoOutput(true);
                h.setConnectTimeout(5000);
                h.setReadTimeout(60000);   // 다 보낸 뒤 답을 60초 넘게 못 받으면 끊긴 것
                h.setFixedLengthStreamingMode(size);
                h.setRequestProperty("Content-Type", "application/octet-stream");
                String c = CookieManager.getInstance().getCookie(url);
                if (c != null) h.setRequestProperty("Cookie", c);
                long sent = 0, lastTell = 0;
                try (InputStream in = getContentResolver().openInputStream(u); OutputStream out = h.getOutputStream()) {
                    if (in == null) throw new java.io.FileNotFoundException();
                    byte[] buf = new byte[1 << 18];
                    int k;
                    while ((k = in.read(buf)) > 0) {
                        if (uploadStop) throw new java.io.InterruptedIOException("stop");
                        out.write(buf, 0, k);
                        sent += k;
                        long now = System.currentTimeMillis();
                        if (now - lastTell > 300) {
                            lastTell = now;
                            js("올림진행", "{\"보냄\":" + sent + ",\"전체\":" + size + ",\"다시\":" + t + "}");
                        }
                    }
                    out.flush();
                }
                if (sent != size) throw new java.io.IOException("short " + sent);
                js("올림진행", "{\"보냄\":" + sent + ",\"전체\":" + size + ",\"다시\":" + t + ",\"답기다림\":true}");
                int code = h.getResponseCode();
                InputStream body = code >= 400 ? h.getErrorStream() : h.getInputStream();
                String text = "";
                if (body != null) {
                    java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int k;
                    while ((k = body.read(buf)) > 0) b.write(buf, 0, k);
                    body.close();
                    text = b.toString("UTF-8");
                }
                JSONObject o = new JSONObject();
                o.put("코드", code);
                o.put("몸", text);
                js("올림끝", o.toString());
                return;   // 서버가 답했으면(거절이어도) 다시 보내지 않는다 — 서버 안내 글을 그대로 보인다
            } catch (java.io.FileNotFoundException e) {
                last = "고른 영상을 열 수 없어요. 다시 골라 주세요.";
                break;
            } catch (Exception e) {
                last = uploadStop ? "보내기를 멈췄어요."
                        : "보내다가 와이파이가 끊겼어요. 와이파이를 보고 '만들기 시작'을 다시 눌러 주세요.";
            } finally {
                uploading = null;
                if (h != null) h.disconnect();
            }
        }
        try {
            JSONObject o = new JSONObject();
            o.put("코드", 0);
            o.put("오류", last);
            js("올림끝", o.toString());
        } catch (Exception ignored) {
        }
    }

    void saveToGallery(String url, String name) {
        if (server == null || !url.startsWith(server + "/")) {
            runOnUiThread(() -> web.evaluateJavascript("window.저장됨&&window.저장됨(false,'이 주소의 영상은 저장할 수 없어요.')", null));
            return;
        }
        if (!name.matches("[\\w가-힣.\\-]{1,80}")) name = "pickycut_" + System.currentTimeMillis() + ".mp4";
        ContentResolver cr = getContentResolver();
        Uri item = null;
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            String c = CookieManager.getInstance().getCookie(url);
            if (c != null) h.setRequestProperty("Cookie", c);
            h.setConnectTimeout(5000);
            h.setReadTimeout(30000);
            if (h.getResponseCode() != 200) throw new Exception("http " + h.getResponseCode());
            ContentValues v = new ContentValues();
            v.put(MediaStore.Video.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            v.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/pickycut");
            v.put(MediaStore.Video.Media.IS_PENDING, 1);
            item = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (item == null) throw new Exception("insert");
            long n = 0;
            try (InputStream in = h.getInputStream(); OutputStream out = cr.openOutputStream(item)) {
                byte[] buf = new byte[1 << 16];
                int k;
                while ((k = in.read(buf)) > 0) {
                    out.write(buf, 0, k);
                    n += k;
                }
            }
            v.clear();
            v.put(MediaStore.Video.Media.IS_PENDING, 0);
            cr.update(item, v, null, null);
            String msg = String.format("갤러리 'pickycut' 앨범에 저장했어요 (%.1fMB).", n / 1048576.0);
            runOnUiThread(() -> web.evaluateJavascript("window.저장됨&&window.저장됨(true," + JSONObject.quote(msg) + ")", null));
        } catch (Exception e) {
            if (item != null) cr.delete(item, null, null);
            String msg = "갤러리에 저장하지 못했어요. 폰 저장 공간과 와이파이를 보고 다시 눌러 주세요.";
            runOnUiThread(() -> web.evaluateJavascript("window.저장됨&&window.저장됨(false," + JSONObject.quote(msg) + ")", null));
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == FILE) {
            Uri[] got = WebChromeClient.FileChooserParams.parseResult(res, data);
            final Uri first = (got != null && got.length > 0) ? got[0] : null;
            picked = null;
            pickedSize = -1;
            if (first != null) new Thread(() -> rememberPicked(first)).start();   // 판161: 자바 직접 올리기용
            if (fileCb != null) fileCb.onReceiveValue(got);
            fileCb = null;
        } else if (req == PICK_LOCAL) {
            Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
            if (u == null) js("골라짐", LocalEdit.err("영상을 고르지 않았어요. 다시 눌러 골라 주세요."));
            else new Thread(() -> local.picked(u)).start();
        } else if (req == PICK_MUSIC) {
            Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
            if (u == null) js("음악골라짐", LocalEdit.err("노래를 고르지 않았어요."));
            else new Thread(() -> local.musicPicked(u)).start();
        } else if (req == PICK_PROJ) {
            Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
            if (u == null) js("프로젝트읽음", "");
            else new Thread(() -> {
                try (InputStream is = getContentResolver().openInputStream(u)) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0 && bo.size() < 8_000_000) bo.write(buf, 0, n);
                    js("프로젝트읽음", bo.toString("UTF-8"));
                } catch (Throwable e) { js("프로젝트읽음", ""); }
            }).start();
        } else if (req == SPEECH) {
            ArrayList<String> r = (res == RESULT_OK && data != null) ? data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) : null;
            if (r != null && !r.isEmpty()) js("말받음", r.get(0));
            else js("말못받음", "말을 못 알아들었어요. 다시 눌러 또박또박 말해 주세요.");
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }
}
