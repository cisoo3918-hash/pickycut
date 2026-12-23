package kr.easyedit.app;

// 판160 일감79: 폰 혼자 편집(PC·서버·인터넷 없이).
// 원리: 폰의 영상 풀기·굽기 부품(MediaCodec)을 구글 Media3 Transformer(Apache-2.0)가 묶어 준다.
// 12-02 v2.0: 영상 여러 개·조각 목록(나누기·지우기)·조각마다 빠르기·확대·멈춤 여러 곳,
// 때 맞춘 자막 여러 개·그림, 색 거르개, 장면 바뀔 때 어둡게 넘김, 음악·효과음, 귀(공 맞는 '딱' 찾기), 말 듣고 자막 저절로.
// 옛 판은 LocalEdit.java.bak_1202_v20

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.ChannelMixingAudioProcessor;
import androidx.media3.common.audio.ChannelMixingMatrix;
import androidx.media3.common.audio.SonicAudioProcessor;
import androidx.media3.effect.BitmapOverlay;
import androidx.media3.effect.Brightness;
import androidx.media3.effect.Contrast;
import androidx.media3.effect.Crop;
import androidx.media3.effect.HslAdjustment;
import androidx.media3.effect.OverlayEffect;
import androidx.media3.effect.OverlaySettings;
import androidx.media3.effect.MatrixTransformation;
import androidx.media3.effect.Presentation;
import androidx.media3.effect.ScaleAndRotateTransformation;
import androidx.media3.effect.VideoCompositorSettings;
import androidx.media3.common.util.Size;
import androidx.media3.effect.RgbAdjustment;
import androidx.media3.effect.RgbFilter;
import androidx.media3.effect.SpeedChangeEffect;
import androidx.media3.effect.TextureOverlay;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;

import com.google.common.collect.ImmutableList;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

class LocalEdit {
    static final String TAG = "pickycut";

    interface Ui {
        void call(String fn, String jsonArg);
    }

    static class Src {
        Uri u;
        String name = "영상";
        long ms;
        int w, h;
        double fps = 30;
    }

    final Activity act;
    final Ui ui;
    final Handler main = new Handler(Looper.getMainLooper());
    final List<Src> srcs = new ArrayList<>();
    Uri music;
    String musicName = "";
    long musicMs = 0;
    Transformer running;
    volatile boolean busyEar = false, busyCap = false;

    LocalEdit(Activity a, Ui u) {
        act = a;
        ui = u;
    }

    /** 미리보기 창구용: i 번째 영상 (없으면 null) */
    synchronized Uri srcUri(int i) {
        return i >= 0 && i < srcs.size() ? srcs.get(i).u : null;
    }

    synchronized Src srcAt(int i) {
        return i >= 0 && i < srcs.size() ? srcs.get(i) : null;
    }

    static String err(String msg) {
        try {
            return new JSONObject().put("ok", false).put("msg", msg).toString();
        } catch (Exception e) {
            return "{\"ok\":false}";
        }
    }

    /** 고른 영상을 살펴 목록 끝에 더하고 길이·크기를 화면에 알린다. */
    void picked(Uri u) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(act, u);
            String has = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (!"yes".equals(has) || d == null) throw new Exception("no video");
            Src s = new Src();
            s.u = u;
            s.ms = Long.parseLong(d);
            String w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            s.w = w == null ? 0 : Integer.parseInt(w);
            s.h = h == null ? 0 : Integer.parseInt(h);
            if ("90".equals(rot) || "270".equals(rot)) { int t = s.w; s.w = s.h; s.h = t; }
            try {
                String fc = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
                if (fc != null && s.ms > 0) s.fps = Math.max(10, Math.min(240, Long.parseLong(fc) * 1000.0 / s.ms));
            } catch (Exception ignored) { }
            if (s.ms <= 0) throw new Exception("zero");
            s.name = nameOf(u);
            int idx;
            synchronized (this) { srcs.add(s); idx = srcs.size() - 1; }
            ui.call("골라짐", new JSONObject().put("ok", true).put("i", idx).put("name", s.name)
                    .put("sec", s.ms / 1000.0).put("w", s.w).put("h", s.h).put("fps", s.fps).toString());
            Log.i(TAG, "picked #" + idx + " " + s.name + " ms=" + s.ms + " " + s.w + "x" + s.h + " fps=" + s.fps);
            final int fi = idx;
            new Thread(() -> strip(fi, s.u, s.ms)).start();
        } catch (Exception e) {
            Log.w(TAG, "pick fail " + e);
            ui.call("골라짐", err("이 파일은 영상으로 열 수 없어요. 다른 영상을 골라 주세요."));
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /** 음악 고름: 소리 파일 길이만 재서 알린다. */
    void musicPicked(Uri u) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(act, u);
            String has = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO);
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (!"yes".equals(has) || d == null) throw new Exception("no audio");
            music = u;
            musicMs = Long.parseLong(d);
            musicName = nameOf(u);
            ui.call("음악골라짐", new JSONObject().put("ok", true).put("name", musicName).put("sec", musicMs / 1000.0).toString());
            Log.i(TAG, "music " + musicName + " ms=" + musicMs);
        } catch (Exception e) {
            Log.w(TAG, "music fail " + e);
            ui.call("음악골라짐", err("이 파일은 소리로 열 수 없어요. 다른 노래 파일을 골라 주세요."));
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /** 손잡이 자르기 밑그림: 영상에서 10장을 뽑아 작은 jpg 로 화면에 보낸다. */
    void strip(int idx, Uri u, long ms) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(act, u);
            JSONArray arr = new JSONArray();
            int n = 10;
            for (int i = 0; i < n; i++) {
                long us = (long) ((ms * 1000L) * (i + 0.5) / n);
                Bitmap b = r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160);
                if (b == null) continue;
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, 60, bo);
                b.recycle();
                arr.put("data:image/jpeg;base64," + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP));
            }
            ui.call("줄그림", new JSONObject().put("i", idx).put("a", arr).toString());
        } catch (Exception e) {
            Log.w(TAG, "strip fail " + e);
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    String nameOf(Uri u) {
        try (Cursor c = act.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return "영상";
    }

    // ───────────────────────── 조각 목록 ─────────────────────────
    /** 결과 영상의 한 조각: 영상 조각(a~b, 빠르기) 또는 멈춘 그림(hold). 화면(local.html 조각들())과 같은 규칙으로 나눈다. */
    static class Piece {
        int clip, s;
        boolean still;
        long a, b, hold;        // ms (원본 시각)
        double sp = 1, z = 1, zx = 0, zy = 0;
        long o, d;              // 결과 영상에서 시작·길이 (us)
        boolean clipStart, clipEnd;
        // v2.2
        boolean rev, flip;
        int rot;                // 0/90/180/270 (시계 방향)
        double z2 = 0, zx2 = 0, zy2 = 0;   // 움직이는 확대 끝 값(z2=0 이면 없음)
        String bg = "";         // 멈춤 장면에 사람만 남기기: "" / blur / dark
        // v2.3b
        boolean sub;            // 빠르기 곡선으로 나뉜 뒷 조각(앞 조각과 사이에 넘김 효과 없음)
        String bgv = "";        // 움직이는 영상 배경 지우기: "" / blur / dark (10초까지)
        Object[] stab;          // 흔들림 잡기 표 {t[], dx[], dy[]}
        // v2.4
        boolean smooth;         // 부드러운 슬로우(이웃 장면을 섞어 끼움)
        String card = "";       // 제목 그림 {t,sub,st} JSON
    }

    static List<Piece> pieces(JSONArray clips) {
        List<Piece> out = new ArrayList<>();
        long o = 0;
        for (int ci = 0; ci < clips.length(); ci++) {
            JSONObject c = clips.optJSONObject(ci);
            if (c == null) continue;
            int s = c.optInt("s", 0);
            long a = Math.round(c.optDouble("a", 0) * 1000), b = Math.round(c.optDouble("b", 0) * 1000);
            double sp = clamp(c.optDouble("sp", 1), 0.25, 4, 1);
            double z = clamp(c.optDouble("z", 1), 1, 3, 1);
            double half = 1 / z;
            double zx = clamp(c.optDouble("zx", 0), -1 + half, 1 - half, 0), zy = clamp(c.optDouble("zy", 0), -1 + half, 1 - half, 0);
            if (b - a < 100) continue;
            JSONObject cardJ = c.optJSONObject("card");
            if (cardJ != null) {    // v2.4 제목 그림: 글로 그린 한 장을 b-a 동안 보여 준다
                Piece cp = new Piece();
                cp.clip = ci; cp.s = s; cp.still = true; cp.a = cp.b = a; cp.hold = Math.max(300, Math.min(60000, b - a));
                cp.card = cardJ.toString(); cp.sub = c.optBoolean("sub", false);
                cp.d = cp.hold * 1000L; cp.o = o; o += cp.d; cp.clipStart = cp.clipEnd = true;
                out.add(cp);
                continue;
            }
            boolean rev = c.optBoolean("rev", false);   // v2.4: 거꾸로·배경 지우기 길이 제한 없음(장면 낱장은 디스크에 한 장씩)
            String bgv = c.optString("bgv", "");
            if (!"blur".equals(bgv) && !"dark".equals(bgv)) bgv = "";
            boolean smoothOn = c.optBoolean("sm", false) && sp < 0.999;
            boolean sub = c.optBoolean("sub", false);
            boolean flip = c.optBoolean("flip", false);
            int rot = (((int) Math.round(c.optDouble("rot", 0) / 90.0) % 4 + 4) % 4) * 90;
            double z2 = c.optDouble("z2", 0);
            double zx2 = 0, zy2 = 0;
            if (!Double.isNaN(z2) && z2 >= 1) {
                z2 = clamp(z2, 1, 3, 1);
                double h2 = 1 / z2;
                zx2 = clamp(c.optDouble("zx2", 0), -1 + h2, 1 - h2, 0);
                zy2 = clamp(c.optDouble("zy2", 0), -1 + h2, 1 - h2, 0);
            } else z2 = 0;
            String bg = c.optString("bg", "");
            if (!"blur".equals(bg) && !"dark".equals(bg)) bg = "";
            List<long[]> fr = new ArrayList<>();
            JSONArray fa = rev ? null : c.optJSONArray("fr");
            if (fa != null) for (int k = 0; k < fa.length() && fr.size() < 10; k++) {
                JSONObject f = fa.optJSONObject(k);
                if (f == null) continue;
                long at = Math.round(f.optDouble("at", -1) * 1000), hold = Math.round(clamp(f.optDouble("sec", 0), 0, 5, 0) * 1000);
                if (at < a - 50 || at > b + 50 || hold < 100) continue;
                fr.add(new long[]{Math.max(a, Math.min(b, at)), hold});
            }
            fr.sort((x, y) -> Long.compare(x[0], y[0]));
            List<Piece> mine = new ArrayList<>();
            long cur = a;
            for (long[] f : fr) {
                if (f[0] - cur >= 50) mine.add(vid(ci, s, cur, f[0], sp));
                Piece p = new Piece();
                p.clip = ci; p.s = s; p.still = true; p.a = p.b = f[0]; p.hold = f[1];
                mine.add(p);
                cur = Math.max(cur, f[0]);
            }
            if (b - cur >= 50) mine.add(vid(ci, s, cur, b, sp));
            for (Piece p : mine) {
                p.z = z; p.zx = zx; p.zy = zy;
                p.rev = rev && !p.still; p.flip = flip; p.rot = rot; p.z2 = z2; p.zx2 = zx2; p.zy2 = zy2;
                p.bg = p.still ? bg : "";
                p.bgv = !p.still ? bgv : "";
                p.smooth = smoothOn && !p.still;
                p.sub = sub;
                p.d = p.still ? p.hold * 1000L : Math.round((p.b - p.a) * 1000.0 / p.sp);
                p.o = o;
                o += p.d;
                out.add(p);
            }
            if (!mine.isEmpty()) { mine.get(0).clipStart = true; mine.get(mine.size() - 1).clipEnd = true; }
        }
        return out;
    }

    /** 따라가기 점의 때(결과 영상 us)를 덧그림이 시작한 때 기준으로 바꾼다. */
    static float[][] shiftTp(float[][] tp, long startUs) {
        if (tp == null) return null;
        float[][] r = new float[tp.length][];
        for (int i = 0; i < tp.length; i++) r[i] = new float[]{tp[i][0] - startUs, tp[i][1], tp[i][2]};
        return r;
    }

    static Piece vid(int ci, int s, long a, long b, double sp) {
        Piece p = new Piece();
        p.clip = ci; p.s = s; p.a = a; p.b = b; p.sp = sp;
        return p;
    }

    static double clamp(double v, double lo, double hi, double def) {
        if (Double.isNaN(v)) return def;
        return Math.max(lo, Math.min(hi, v));
    }

    // ───────────────────────── 때 맞춘 덧그림 ─────────────────────────
    /** 조각 안에서 [s,e) 동안만 보이는 그림. 시각은 조각이 처음 받은 프레임 시각을 0 으로 잰다(off: 거꾸로 장면 낱장은 앞 장 길이만큼 더함). */
    static class Timed extends BitmapOverlay {
        final Bitmap bm;
        final long s, e, off;
        final OverlaySettings on, offSet;
        long base = Long.MIN_VALUE;

        Timed(Bitmap bm, long sUs, long eUs, OverlaySettings on) { this(bm, sUs, eUs, on, 0); }

        Timed(Bitmap bm, long sUs, long eUs, OverlaySettings on, long offUs) {
            this.bm = bm;
            this.s = sUs;
            this.e = eUs;
            this.on = on;
            this.off = offUs;
            this.offSet = new OverlaySettings.Builder().setAlphaScale(0f).build();
        }

        @Override
        public Bitmap getBitmap(long pts) { return bm; }

        @Override
        public OverlaySettings getOverlaySettings(long pts) {
            if (base == Long.MIN_VALUE) base = pts;
            long t = pts - base + off;
            return (t >= s && t < e) ? on : offSet;
        }
    }

    /** 장면 넘김(까망·하양): 조각 처음 fin 동안 색→맑음, 끝 fout 동안 맑음→색 */
    static class Fade extends BitmapOverlay {
        final Bitmap bm;
        final long fin, fout, dur, off;
        long base = Long.MIN_VALUE;

        Fade(Bitmap bm, long finUs, long foutUs, long durUs, long offUs) {
            this.bm = bm; fin = finUs; fout = foutUs; dur = durUs; off = offUs;
        }

        @Override
        public Bitmap getBitmap(long pts) { return bm; }

        @Override
        public OverlaySettings getOverlaySettings(long pts) {
            if (base == Long.MIN_VALUE) base = pts;
            long t = pts - base + off;
            float a = 0f;
            if (fin > 0 && t < fin) a = 1f - (float) t / fin;
            if (fout > 0 && t > dur - fout) a = Math.max(a, (float) (t - (dur - fout)) / fout);
            a = Math.max(0f, Math.min(1f, a));
            return new OverlaySettings.Builder().setAlphaScale(a).build();
        }
    }

    /** 움직이는 확대: 조각이 든 장면(clipTotal) 안에서 z1→z2, 가운데 (x1,y1)→(x2,y2). 화면 좌표는 -1~1(위가 +). */
    static class ZoomAnim implements MatrixTransformation {
        final double z1, x1, y1, z2, x2, y2;
        final long total, off;
        final boolean skipZero;
        long base = Long.MIN_VALUE;

        ZoomAnim(double z1, double x1, double y1, double z2, double x2, double y2, long totalUs, long offUs, boolean skipZero) {
            this.z1 = z1; this.x1 = x1; this.y1 = y1; this.z2 = z2; this.x2 = x2; this.y2 = y2;
            this.total = totalUs; this.off = offUs; this.skipZero = skipZero;
        }

        @Override
        public Matrix getMatrix(long pts) {
            Matrix m = new Matrix();
            if (skipZero && pts == 0 && base == Long.MIN_VALUE) return m;   // 틀 잡을 때 부르는 0 은 건너뜀
            if (base == Long.MIN_VALUE) base = pts;
            long t = pts - base + off;
            double f = total > 0 ? Math.max(0, Math.min(1, t / (double) total)) : 0;
            double z = z1 + (z2 - z1) * f, cx = x1 + (x2 - x1) * f, cy = y1 + (y2 - y1) * f;
            m.postTranslate((float) -cx, (float) -cy);
            m.postScale((float) z, (float) z);
            return m;
        }
    }

    /** 장면 넘김(확대·밀기): 조각 처음 fin 동안 들어오고 끝 fout 동안 나간다 */
    static class EdgeFx implements MatrixTransformation {
        final String key; final float aspect;
        final long fin, fout, dur, off;
        final boolean skipZero;
        long base = Long.MIN_VALUE;

        EdgeFx(String key, float aspect, long finUs, long foutUs, long durUs, long offUs, boolean skipZero) {
            this.key = key; this.aspect = aspect; fin = finUs; fout = foutUs; dur = durUs; off = offUs; this.skipZero = skipZero;
        }

        @Override
        public Matrix getMatrix(long pts) {
            Matrix m = new Matrix();
            if (skipZero && pts == 0 && base == Long.MIN_VALUE) return m;
            if (base == Long.MIN_VALUE) base = pts;
            long t = pts - base + off;
            if (fin > 0 && t < fin) PkV23.trMatrix(m, key, true, Math.max(0f, (float) t / fin), aspect);
            if (fout > 0 && t > dur - fout) PkV23.trMatrix(m, key, false, Math.min(1f, (float) (t - (dur - fout)) / fout), aspect);
            return m;
        }
    }
    static class Ov {
        Bitmap bm;
        long s, e;          // 결과 영상 시각 us
        OverlaySettings os;
        // v2.3b 들어오는 움직임·두 점 사이 움직임
        String an = "";
        boolean path;
        float x0, y0, x1, y1;       // 화면 좌표(-1~1), 가운데 기준
        float[][] tp, kf;           // v2.4 따라가기 점(시작 기준 us, 화면 -1~1)·열쇠 움직임(시작 기준 초)
    }

    // ───────────────────────── 만들기 ─────────────────────────
    // 12-02 v2.1: 멈춤 장면 꺼내기·자막·그림 만들기는 무거워서 뒤 줄에서, Transformer 시작만 메인 줄에서(멈춤 많으면 '응답 없음' 막기)
    volatile boolean preparing = false, handed = false;

    void make(String optJson) {
        if (preparing || running != null) { ui.call("다됨", err("이미 만드는 중이에요. 끝날 때까지 기다려 주세요.")); return; }
        preparing = true;
        handed = false;
        new Thread(() -> {
            try {
                makeOnMain(new JSONObject(optJson));
            } catch (Throwable e) {
                Log.e(TAG, "make fail", e);
                ui.call("다됨", err("만들기를 시작하지 못했어요. 앱을 껐다 켜서 다시 해 주세요."));
            } finally {
                if (!handed) preparing = false;
            }
        }).start();
    }

    void makeOnMain(JSONObject o) throws Exception {
        if (running != null) { ui.call("다됨", err("이미 만드는 중이에요. 끝날 때까지 기다려 주세요.")); return; }
        if (srcs.isEmpty()) { ui.call("다됨", err("먼저 '영상 고르기'로 영상을 골라 주세요.")); return; }
        JSONObject cmpReq = o.optJSONObject("cmp");
        if (cmpReq != null) { makeCompare(cmpReq); return; }
        JSONArray clips = o.optJSONArray("clips");
        if (clips == null || clips.length() == 0) { ui.call("다됨", err("남은 조각이 없어요. 영상을 더하거나 되돌리기를 눌러 주세요.")); return; }
        if (clips.length() > 30) { ui.call("다됨", err("조각은 30개까지만 돼요.")); return; }
        for (int i = 0; i < clips.length(); i++) {
            Src s = srcAt(clips.getJSONObject(i).optInt("s", -1));
            if (s == null) { ui.call("다됨", err("고른 영상을 찾지 못했어요. 영상을 다시 골라 주세요.")); return; }
        }
        List<Piece> ps = pieces(clips);
        if (ps.isEmpty()) { ui.call("다됨", err("남기는 부분이 너무 짧아요. 손잡이를 더 벌려 주세요.")); return; }
        long total = ps.get(ps.size() - 1).o + ps.get(ps.size() - 1).d;

        // 결과 크기: 첫 조각 영상 크기(긴 쪽 1920 아래, 짝수)
        // v2.2: 화면 비율(원래/9:16/1:1/16:9)과 채우기(잘라서)·맞추기(검은 띠)
        Src first = srcAt(ps.get(0).s);
        int W = first.w > 0 ? first.w : 1080, H = first.h > 0 ? first.h : 1920;
        if (ps.get(0).rot == 90 || ps.get(0).rot == 270) { int tmp = W; W = H; H = tmp; }
        double k = Math.min(1.0, 1920.0 / Math.max(W, H));
        W = (int) Math.round(W * k) & ~1;
        H = (int) Math.round(H * k) & ~1;
        String ratio = o.optString("ratio", "orig");
        if ("9:16".equals(ratio)) { W = 1080; H = 1920; }
        else if ("1:1".equals(ratio)) { W = 1080; H = 1080; }
        else if ("16:9".equals(ratio)) { W = 1920; H = 1080; }
        reqBitrate = 0; outFps = o.optInt("fps", 0);
        String ql = o.optString("qual", "");
        if (!ql.isEmpty() && !"orig".equals(ql)) {   // v2.3 화질: 720/1080/4k (4k 는 원본이 3000 이상일 때만)
            int srcLong = Math.max(Math.max(first.w, first.h), 1);
            int tgt = "4k".equals(ql) ? 3840 : "720".equals(ql) ? 1280 : 1920;
            if (tgt == 3840 && srcLong < 3000) tgt = 1920;
            double kq = (double) tgt / Math.max(W, H);
            W = (int) Math.round(W * kq) & ~1;
            H = (int) Math.round(H * kq) & ~1;
            reqBitrate = tgt >= 3840 ? 35_000_000 : tgt >= 1920 ? 12_000_000 : 6_000_000;
        }
        final boolean cropFit = "crop".equals(o.optString("fit", "fit"));
        String trk = o.optString("trk", "black");
        long[] cO = new long[clips.length()], cD = new long[clips.length()];
        java.util.Arrays.fill(cO, -1);
        for (Piece p : ps) { if (cO[p.clip] < 0) cO[p.clip] = p.o; cD[p.clip] += p.d; }
        cleanTemp();

        double louder = clamp(o.optDouble("louder", 1), 0, 4, 1);
        String filt = o.optString("filt", "none");
        boolean tr = o.optBoolean("tr", false);

        // 덧그림(자막·그림)을 결과 시각으로 모은다
        List<Ov> ovs = new ArrayList<>();
        JSONArray caps = o.optJSONArray("caps");
        int nCap = 0, nDraw = 0, nAnimStk = 0;
        if (caps != null) for (int i = 0; i < caps.length() && i < 40; i++) {
            JSONObject c = caps.optJSONObject(i);
            if (c == null) continue;
            String t = c.optString("t", "").trim();
            if (t.isEmpty()) continue;
            if (t.length() > 60) t = t.substring(0, 60);
            Ov v = new Ov();
            v.s = Math.round(c.optDouble("s", 0) * 1e6);
            v.e = Math.round(c.optDouble("e", total / 1e6) * 1e6);
            if (v.e - v.s < 100_000) continue;
            float y = (float) clamp(c.optDouble("y", -0.72), -0.9, 0.9, -0.72);
            float sc = (float) clamp(c.optDouble("sc", 1), 0.6, 1.6, 1);
            String cs23 = c.optString("cs", "");
            Bitmap cb23 = cs23.isEmpty() ? null : PkV23.caption(t, W, sc, c.optString("col", "#FFFFFF"), cs23, c.optString("f", "bold"));
            v.bm = cb23 != null ? cb23 : captionBitmap(t, W, sc, c.optString("col", "#FFFFFF"), c.optBoolean("bg", true), c.optString("f", "bold"));
            v.os = new OverlaySettings.Builder().setBackgroundFrameAnchor(0f, y).build();
            v.an = PkV23b.anOf(c.optString("an", ""));
            if (c.has("ex") && c.has("ey")) {
                v.path = true; v.x0 = 0f; v.y0 = y;
                v.x1 = (float) clamp(c.optDouble("ex", 0), -1, 1, 0); v.y1 = (float) clamp(c.optDouble("ey", y), -0.95, 0.95, y);
            }
            if (v.an.isEmpty() && !v.path) { v.x0 = 0f; v.y0 = y; }
            v.tp = shiftTp(PkV24.parseTp(c.optJSONArray("tp")), v.s);
            v.kf = PkV24.parseKf(c.optJSONArray("kf"));
            if (v.tp != null || v.kf != null) { v.x0 = 0f; v.y0 = y; }
            ovs.add(v);
            nCap++;
        }
        JSONArray draws = new JSONArray();
        JSONArray rawDraws = o.optJSONArray("draws");
        if (rawDraws != null) for (int i = 0; i < rawDraws.length() && i < 40; i++) draws.put(rawDraws.opt(i));
        JSONArray rawStk = o.optJSONArray("stk");   // v2.2 스티커: 그림처럼 같은 때끼리 한 장에 그린다
        if (rawStk != null) for (int i = 0; i < rawStk.length() && i < 20; i++) {
            JSONObject sk = rawStk.optJSONObject(i);
            if (sk == null) continue;
            String skAn = PkV23b.anOf(sk.optString("an", ""));
            boolean skPath = sk.has("x2") && sk.has("y2");
            float[][] skTp = shiftTp(PkV24.parseTp(sk.optJSONArray("tp")), Math.round(sk.optDouble("s", 0) * 1e6));
            float[][] skKf = PkV24.parseKf(sk.optJSONArray("kf"));
            if ((!skAn.isEmpty() || skPath || skTp != null || skKf != null) && nAnimStk < 40) {
                // 움직이는 스티커: 따로 작은 그림 한 장씩
                long ss = Math.round(sk.optDouble("s", 0) * 1e6), se = Math.round(sk.optDouble("e", total / 1e6) * 1e6);
                if (se - ss < 100_000) continue;
                float size = Math.max(8f, (float) sk.optDouble("sz", 0.2) * W);
                int side = (int) (size * 1.6f) + 4;
                Bitmap sb = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
                PkExtra.sticker(new Canvas(sb), sk.optString("k", "star"), side / 2f, side / 2f, size);
                Ov sv = new Ov();
                sv.bm = sb; sv.s = ss; sv.e = se; sv.an = skAn; sv.path = skPath; sv.tp = skTp; sv.kf = skKf;
                sv.x0 = (float) (clamp(sk.optDouble("x", 0.5), 0, 1, 0.5) * 2 - 1); sv.y0 = (float) (1 - clamp(sk.optDouble("y", 0.5), 0, 1, 0.5) * 2);
                sv.x1 = (float) (clamp(sk.optDouble("x2", sk.optDouble("x", 0.5)), 0, 1, 0.5) * 2 - 1);
                sv.y1 = (float) (1 - clamp(sk.optDouble("y2", sk.optDouble("y", 0.5)), 0, 1, 0.5) * 2);
                ovs.add(sv);
                nAnimStk++; nDraw++;
                continue;
            }
            JSONObject dd = new JSONObject();
            dd.put("t", "stk").put("k", sk.optString("k", "star")).put("x1", sk.optDouble("x", 0.5)).put("y1", sk.optDouble("y", 0.5))
                    .put("w", sk.optDouble("sz", 0.2)).put("s", sk.optDouble("s", 0)).put("e", sk.optDouble("e", total / 1e6));
            draws.put(dd);
        }
        if (draws.length() > 0) {
            // 같은 때에 보이는 그림끼리 한 장으로 (메모리 아낌)
            java.util.LinkedHashMap<String, JSONArray> groups = new java.util.LinkedHashMap<>();
            for (int i = 0; i < draws.length() && i < 60; i++) {
                JSONObject d = draws.optJSONObject(i);
                if (d == null) continue;
                long s = Math.round(d.optDouble("s", 0) * 1e6), e = Math.round(d.optDouble("e", total / 1e6) * 1e6);
                if (e - s < 100_000) continue;
                String key = s + "_" + e;
                if (!groups.containsKey(key)) groups.put(key, new JSONArray());
                groups.get(key).put(d);
                nDraw++;
            }
            // 12-02 v2.1: 때가 다른 그림마다 영상 크기 그림 한 장(1080x1920 은 8MB) → 12가지까지만
            if (groups.size() > 12) { ui.call("다됨", err("그림이 나오는 때가 12가지를 넘어요. 몇 개를 같은 때로 맞추거나 지워 주세요.")); return; }
            for (java.util.Map.Entry<String, JSONArray> g : groups.entrySet()) {
                String[] se = g.getKey().split("_");
                Ov v = new Ov();
                v.s = Long.parseLong(se[0]);
                v.e = Long.parseLong(se[1]);
                v.bm = drawBitmap(g.getValue(), W, H);
                v.os = new OverlaySettings.Builder().build();
                ovs.add(v);
            }
        }
        // v2.3b 영상 위 영상: 두 번째 영상의 짧은 구간을 장면 낱장으로 미리 뽑는다(최대 5초·8장/초·40장)
        List<Xa> xa = new ArrayList<>();   // v2.4 소리 한 줄에 더 섞을 것(원래 소리·작은 영상 소리·겹친 영상 소리)
        List<File> pipFr = null;
        long pipAt = 0, pipLen = 0;
        boolean pipGreen = false;
        float pipCx = 0, pipCy = 0;
        JSONObject pj = o.optJSONObject("pip");
        if (pj != null && pj.optInt("s", -1) >= 0) {
            Src pSrc = srcAt(pj.optInt("s", -1));
            if (pSrc != null) {
                long pa = Math.round(pj.optDouble("a", 0) * 1000), pb = Math.round(pj.optDouble("b", 0) * 1000);
                // v2.4: 길이 제한 없음 — 결과 영상 끝까지만 맞춘다. 낱장은 초당 15장(디스크에 한 장씩), 소리는 크기(vol) 만큼 섞는다.
                long pipAt0 = Math.round(clamp(pj.optDouble("at", 0), 0, total / 1e6, 0) * 1e6);
                pb = Math.min(pb, pa + Math.max(0, (total - pipAt0) / 1000));
                if (pb - pa >= 300) {
                    double pz = clamp(pj.optDouble("sz", 0.3), 0.1, 0.4, 0.3);
                    int pn = (int) Math.max(2, Math.round((pb - pa) / 1000.0 * 15));
                    if ((long) pn * 40_000L > PkV24.freeBytes(act.getCacheDir()) - 200_000_000L) { ui.call("다됨", err("저장 공간이 모자라요. 작은 영상을 줄여 주세요.")); return; }
                    try { pipFr = PkV23b.pipFrames(act, pSrc.u, pa, pb, pn, (int) Math.round(pz * W), act.getCacheDir(), "0"); }
                    catch (Throwable e) { Log.w(TAG, "pip frames fail " + e); ui.call("다됨", err("작은 영상 장면을 꺼내지 못했어요. 구간을 더 짧게 해 주세요.")); return; }
                    pipAt = pipAt0;
                    pipLen = (pb - pa) * 1000L;
                    double pvol = clamp(pj.optDouble("vol", 0), 0, 2, 0);
                    if (pvol > 0.001) {
                        float[] pa1 = PkV24.decodeAudio(act, pSrc.u, pa, pb);
                        if (pa1 != null) xa.add(new Xa(pa1, pipAt, (float) pvol));
                    }
                    pipGreen = pj.optBoolean("green", false);
                    double px = clamp(pj.optDouble("x", 0.8), pz / 2, 1 - pz / 2, 0.8), py = clamp(pj.optDouble("y", 0.2), 0.05, 0.95, 0.2);
                    pipCx = (float) (px * 2 - 1); pipCy = (float) (1 - py * 2);
                }
            }
        }
        // v2.4 색 보정(밝기·대비·채도·온도·틴트·하이라이트·그림자) → 색 표(LUT), 비네팅·마스크는 영상 전체 덮개 그림
        Mk mk = new Mk();
        double[] cq = PkV24.colorQ(o.optJSONObject("color"));
        if (cq != null) mk.cube = PkV24.colorCube(cq);
        float vigS = (float) clamp(o.optDouble("vig", 0), 0, 1, 0);
        if (vigS > 0.01f) {
            Ov vv = new Ov();
            vv.bm = PkV24.vignette(W, H, vigS); vv.s = 0; vv.e = total; vv.os = new OverlaySettings.Builder().build();
            ovs.add(0, vv);
        }
        PkV24.Mask gmask = PkV24.parseMask(o.optJSONObject("mask"));
        if (gmask != null) {
            Ov mv = new Ov();
            mv.bm = PkV24.maskCover(W, H, gmask, (float) clamp(o.optDouble("maskdim", 0.9), 0, 1, 0.9));
            mv.s = 0; mv.e = total; mv.os = new OverlaySettings.Builder().build();
            ovs.add(0, mv);
        }
        // v2.4 여러 겹 영상: 겹마다 시작·끝·자리·크기·짙음·돌림·열쇠 움직임·마스크·소리. 개수 제한 없음(디스크 남은 만큼)
        JSONArray lyr = o.optJSONArray("layers");
        int nLayers = 0;
        if (lyr != null) for (int li = 0; li < lyr.length(); li++) {
            JSONObject lj = lyr.optJSONObject(li);
            if (lj == null) continue;
            PkV24.LayerSpec L = new PkV24.LayerSpec();
            double lsz = clamp(lj.optDouble("sz", 0.3), 0.08, 1.0, 0.3);
            L.sz = L.baseSz = (float) lsz;
            L.x = (float) clamp(lj.optDouble("x", 0.5), -0.5, 1.5, 0.5); L.y = (float) clamp(lj.optDouble("y", 0.5), -0.5, 1.5, 0.5);
            L.op = (float) clamp(lj.optDouble("op", 1), 0, 1, 1); L.rot = (float) clamp(lj.optDouble("rot", 0), -720, 720, 0);
            L.at = Math.round(clamp(lj.optDouble("at", 0), 0, total / 1e6, 0) * 1e6);
            L.green = lj.optBoolean("green", false);
            L.kf = PkV24.parseKf(lj.optJSONArray("kf"));
            L.mask = PkV24.parseMask(lj.optJSONObject("mask"));
            int lw = (int) Math.max(16, Math.round(lsz * W)) & ~1;
            try {
                if ("card".equals(lj.optString("k", "v"))) {
                    JSONObject cj = lj.optJSONObject("card");
                    if (cj == null) continue;
                    L.frames.add(PkV24.cardFile(act, cj.toString(), lw, Math.max(16, (int) Math.round(lsz * H)) & ~1, 100 + li));
                    L.len = Math.round(clamp(lj.optDouble("len", 3), 0.3, 600, 3) * 1e6);
                } else {
                    Src ls = srcAt(lj.optInt("s", -1));
                    if (ls == null) continue;
                    long la = Math.round(lj.optDouble("a", 0) * 1000), lb = Math.round(lj.optDouble("b", 0) * 1000);
                    lb = Math.min(lb, la + Math.max(0, (total - L.at) / 1000));
                    if (lb - la < 300) continue;
                    int ln = (int) Math.max(2, Math.round((lb - la) / 1000.0 * 15));
                    if ((long) ln * 60_000L > PkV24.freeBytes(act.getCacheDir()) - 200_000_000L) { ui.call("다됨", err("저장 공간이 모자라요. 겹친 영상을 줄여 주세요.")); return; }
                    L.frames = new ArrayList<>(PkV23b.pipFrames(act, ls.u, la, lb, ln, lw, act.getCacheDir(), "L" + li));
                    L.len = (lb - la) * 1000L;
                    double lvol = clamp(lj.optDouble("vol", 0), 0, 2, 0);
                    if (lvol > 0.001) {
                        float[] la1 = PkV24.decodeAudio(act, ls.u, la, lb);
                        if (la1 != null) xa.add(new Xa(la1, L.at, (float) lvol));
                    }
                }
            } catch (Throwable e) {
                Log.w(TAG, "layer fail " + e);
                ui.call("다됨", err("겹친 영상 장면을 꺼내지 못했어요. 그 겹을 줄이거나 지우고 다시 해 주세요."));
                return;
            }
            mk.layers.add(L);
            nLayers++;
        }
        boolean trOn = tr && clips.length() > 1;
        mk.pipFr = pipFr; mk.pipAt = pipAt; mk.pipLen = pipLen; mk.pipGreen = pipGreen; mk.pipCx = pipCx; mk.pipCy = pipCy;
        mk.fps = outFps;
        mk.W = W; mk.H = H; mk.cropFit = cropFit; mk.filt = filt; mk.ovs = ovs; mk.cO = cO; mk.cD = cD;
        if (trOn) {
            for (int i = 0; i < clips.length(); i++) {
                String kk = tkOf(clips.getJSONObject(i), trk);
                if ("black".equals(PkV23.fadeCol(kk)) && mk.black == null) { mk.black = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); mk.black.eraseColor(Color.BLACK); }
                if ("white".equals(PkV23.fadeCol(kk)) && mk.white == null) { mk.white = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); mk.white.eraseColor(Color.WHITE); }
            }
        }

        // 소리 한 줄(효과음·내 목소리·글 읽어 주기)과 원래 소리 낮출 때
        JSONArray sfx = o.optJSONArray("sfx");
        List<long[]> duck = new ArrayList<>();
        String[] mixErr = new String[1];
        // v2.4: 장면을 낱장으로 뽑는 조각(거꾸로·배경 지우기·부드러운 슬로우)은 원래 소리를 따로 꺼내 소리 한 줄에 넣는다
        for (Piece fp : ps) {
            if (fp.still || !(fp.rev || !fp.bgv.isEmpty() || fp.smooth)) continue;
            Src fs = srcAt(fp.s);
            float[] fx0 = fs == null ? null : PkV24.decodeAudio(act, fs.u, fp.a, fp.b);
            if (fx0 == null) continue;
            if (fp.rev) fx0 = PkV24.reverse(fx0);
            if (Math.abs(fp.sp - 1) > 1e-3) fx0 = PkV24.stretch(fx0, 1.0 / fp.sp);
            xa.add(new Xa(fx0, fp.o, (float) louder));
        }
        File mixWav = mixWav(o, caps, total, duck, mixErr, xa);
        if (mixErr[0] != null) { ui.call("다됨", err(mixErr[0])); return; }
        boolean denoise = o.optBoolean("denoise", false);
        OVPITCH = PkV23.pitchOf(o.optString("ovfx", "none"));
        int nSfx = (sfx == null ? 0 : sfx.length());

        // 조각마다 EditedMediaItem
        List<EditedMediaItem> seq = new ArrayList<>();
        int stillNo = 0, revNo = 0, bgNo = 0, stabN = 0;
        boolean stabOn = o.optBoolean("stab", false);
        long fadeUs = 300_000;
        final PkV24.SegHolder sh24 = new PkV24.SegHolder();
        int lastClip = ps.get(ps.size() - 1).clip, firstClip = ps.get(0).clip;
        for (int pi = 0; pi < ps.size(); pi++) {
            Piece p = ps.get(pi);
            Src s = srcAt(p.s);
            String finK = null, foutK = null;
            long fin = 0, fout = 0;
            if (trOn) {
                if (p.clipStart && p.clip != firstClip && !clips.getJSONObject(p.clip).optBoolean("sub", false)) { finK = tkOf(clips.getJSONObject(p.clip), trk); if (!"none".equals(finK)) fin = Math.min(PkV23.trUs(finK), p.d / 2); }
                if (p.clipEnd && p.clip != lastClip && !clips.getJSONObject(ps.get(pi + 1).clip).optBoolean("sub", false)) { foutK = tkOf(clips.getJSONObject(ps.get(pi + 1).clip), trk); if (!"none".equals(foutK)) fout = Math.min(PkV23.trUs(foutK), p.d / 2); }
            }
            if (p.rev || !p.bgv.isEmpty() || p.smooth) {
                // v2.4 낱장 길: 거꾸로·움직이는 영상 배경 지우기·부드러운 슬로우를 한 길로. 길이 제한 없음, 원본 초당 장수(30 이상),
                // 낱장은 한 장씩 디스크에 쓰고 시간은 누적 마이크로초로 맞춘다. 원래 소리는 위에서 따로 꺼내 소리 한 줄에 넣었다.
                int ofps = PkV24.fpsFor(s.fps, outFps);
                List<File> frs;
                try { frs = PkV24.seqFrames(act, s.u, p.a, p.b, p.d, ofps, p.rev, p.smooth, p.bgv, s.w, s.h, act.getCacheDir(), "p" + (revNo++), sh24); }
                catch (Throwable e) { Log.w(TAG, "fpath frames fail " + e); sh24.close(); ui.call("다됨", err("장면을 낱장으로 꺼내지 못했어요. " + (e.getMessage() != null && e.getMessage().contains("공간") ? "저장 공간을 비우고 다시 해 주세요." : "조각을 줄이거나 이 효과를 끄고 해 주세요."))); return; }
                long cumPrev = 0;
                for (int fk = 0; fk < frs.size(); fk++) {
                    long cum = Math.round((fk + 1) * (double) p.d / frs.size());
                    long eachUs = Math.max(1000, cum - cumPrev);
                    List<Effect> fxk = pieceFx(mk, p, cumPrev, finK, foutK, fin, fout, false);
                    seq.add(new EditedMediaItem.Builder(new MediaItem.Builder().setUri(Uri.fromFile(frs.get(fk)))
                            .setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(Math.max(1, eachUs / 1000)).build())
                            .setDurationUs(eachUs).setFrameRate(ofps).setEffects(new Effects(ImmutableList.of(), fxk)).build());
                    cumPrev += eachUs;
                }
                continue;
            }
            if (stabOn && !p.still && stabN < 12) {
                Object[] st = PkV23b.stabTable(act, s.u, p.a, p.b, p.sp, s.w, s.h);
                if (st != null) { p.stab = st; stabN++; }
            }
            List<Effect> fx = pieceFx(mk, p, 0, finK, foutK, fin, fout, true);
            if (p.still) {
                bgErr = null;
                File img;
                if (!p.card.isEmpty()) {
                    try { img = PkV24.cardFile(act, p.card, mk.W, mk.H, 50 + stillNo++); } catch (Exception e) { img = null; bgErr = "제목 그림을 그리지 못했어요."; }
                } else img = freezeFrame(s, p.a, stillNo++, p.bg);
                if (img == null) { ui.call("다됨", err(bgErr != null ? bgErr : "멈출 장면을 꺼내지 못했어요. 장면을 조금 옮겨 다시 골라 주세요.")); return; }
                seq.add(new EditedMediaItem.Builder(new MediaItem.Builder().setUri(Uri.fromFile(img))
                        .setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(p.hold).build())
                        .setDurationUs(p.hold * 1000L)   // 1.4.1 은 이 값이 없으면 ImageAssetLoader checkState 로 터짐(12-02 폰에서 잰 것)
                        .setFrameRate(30).setEffects(new Effects(ImmutableList.of(), fx)).build());
            } else {
                MediaItem.ClippingConfiguration.Builder cb = new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(p.a);
                if (p.b < s.ms - 30) cb.setEndPositionMs(p.b);
                MediaItem mi = new MediaItem.Builder().setUri(s.u).setClippingConfiguration(cb.build()).build();
                List<AudioProcessor> af = audioFx(p.sp, louder);
                List<long[]> mineDuck = new ArrayList<>();
                for (long[] dk : duck) {
                    long s0 = Math.max(dk[0], p.o), e0 = Math.min(dk[1], p.o + p.d);
                    if (e0 > s0) mineDuck.add(new long[]{s0 - p.o, e0 - p.o});
                }
                if (denoise || !mineDuck.isEmpty()) af.add(new PkExtra.GainProc(denoise, mineDuck.toArray(new long[0][]), 0.25f));
                seq.add(new EditedMediaItem.Builder(mi).setEffects(new Effects(af, fx)).build());
            }
        }
        sh24.close();
        List<EditedMediaItemSequence> seqs = new ArrayList<>();
        seqs.add(new EditedMediaItemSequence(seq));

        // 음악: 고른 노래(또는 폰에서 만든 되풀이 음악)를 되풀이하며 깔기
        JSONObject mu = o.optJSONObject("music");
        boolean useMusic = mu != null && mu.optBoolean("on", false) && music != null;
        if (useMusic) {
            double vol = clamp(mu.optDouble("vol", 0.6), 0, 2, 0.6);
            // 12-13 v2.6.1: 되풀이(looping) 칸은 폰에서 MUXING_TIMEOUT 으로 멈춤(음악 셋 다, 음악 빼면 3초 저장).
            // 영상 길이만큼 음악을 이어 붙이고 마지막 조각은 잘라서 되풀이 없이 깐다.
            long mUs = musicMs * 1000L;
            if (mUs >= 500_000L) {
                ImmutableList.Builder<EditedMediaItem> mb = ImmutableList.builder();
                long left = total; int nM = 0;
                while (left > 50_000L && nM < 400) {
                    long piece = Math.min(mUs, left);
                    MediaItem.Builder mib = new MediaItem.Builder().setUri(music);
                    if (piece < mUs) mib.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder().setEndPositionMs(piece / 1000).build());
                    mb.add(new EditedMediaItem.Builder(mib.build()).setRemoveVideo(true)
                            .setEffects(new Effects(volFx(vol), ImmutableList.of())).build());
                    left -= piece; nM++;
                }
                seqs.add(new EditedMediaItemSequence(mb.build()));
            } else {
                seqs.add(new EditedMediaItemSequence(ImmutableList.of(
                        new EditedMediaItem.Builder(new MediaItem.Builder().setUri(music).build()).setRemoveVideo(true)
                                .setEffects(new Effects(volFx(vol), ImmutableList.of())).build()), true));
            }
        }
        if (mixWav != null) {
            seqs.add(new EditedMediaItemSequence(ImmutableList.of(
                    new EditedMediaItem.Builder(new MediaItem.Builder().setUri(Uri.fromFile(mixWav)).setMimeType(MimeTypes.AUDIO_WAV).build())
                            .setRemoveVideo(true).build())));
        }        Composition comp = new Composition.Builder(seqs).experimentalSetForceAudioTrack(true).build();

        // 12-02 v2.1: 만들 때마다 새 이름 — 앞 결과를 저장 중일 때 지우지 않게. 10분 지난 옛 결과만 치운다.
        File[] olds = act.getCacheDir().listFiles((d, nm) -> nm.startsWith("pickycut_out"));
        if (olds != null) for (File f : olds) if (System.currentTimeMillis() - f.lastModified() > 600_000L) f.delete();
        File out = new File(act.getCacheDir(), "pickycut_out_" + System.currentTimeMillis() + ".mp4");
        long t0 = SystemClock.elapsedRealtime();
        final long expectMs = total / 1000;
        String desc = String.format("pieces=%d clips=%d expectMs=%d %dx%d filt=%s tr=%b/%s louder=%.2f caps=%d draws=%d music=%b sfx=%d ratio=%s fit=%s mix=%b denoise=%b seq=%d",
                ps.size(), clips.length(), expectMs, W, H, filt, tr, trk, louder, nCap, nDraw, useMusic, nSfx, ratio, cropFit ? "crop" : "fit", mixWav != null, denoise, seq.size());
        Log.i(TAG, "make start " + desc);
        handed = true;
        main.post(() -> {
          try {
            startTransformer(comp, out, t0, expectMs);
          } catch (Throwable e) {
            Log.e(TAG, "make start fail", e);
            running = null;
            ui.call("다됨", err("만들기를 시작하지 못했어요. 앱을 껐다 켜서 다시 해 주세요."));
          } finally {
            preparing = false;
          }
        });
    }

    // ───────────────────────── v2.2: 조각 효과 묶음·넘김·나란히·녹음 ─────────────────────────
    static class Mk {
        int W, H, fps;
        boolean cropFit;
        String filt = "none";
        List<Ov> ovs;
        Bitmap black, white;
        long[] cO, cD;
        // v2.3b 영상 위 영상
        List<File> pipFr;
        long pipAt, pipLen;
        boolean pipGreen;
        float pipCx, pipCy;
        // v2.4
        List<PkV24.LayerSpec> layers = new ArrayList<>();
        int[][][] cube;
    }

    static String tkOf(JSONObject clip, String def) {
        String k = clip == null ? "" : clip.optString("tk", "");
        if (k.isEmpty()) k = def;
        if (!PkV23.hasTr(k)) k = "black";
        return k;
    }

    /** 한 조각(또는 거꾸로 장면 낱장)에 거는 화면 효과. 순서: 빠르기 → 뒤집기 → 돌리기 → 확대 → 크기 맞춤 → 넘김 → 색 → 덧그림 */
    List<Effect> pieceFx(Mk mk, Piece p, long off, String finK, String foutK, long fin, long fout, boolean speed) {
        List<Effect> fx = new ArrayList<>();
        if (speed && !p.still && Math.abs(p.sp - 1) > 1e-3) fx.add(new SpeedChangeEffect((float) p.sp));
        if (p.stab != null) fx.add(new PkV23b.StabFx((long[]) p.stab[0], (float[]) p.stab[1], (float[]) p.stab[2], PkV23b.STAB_ZOOM, off, (p.o + off) > 0));
        if (p.flip) fx.add(new ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build());
        if (p.rot != 0) fx.add(new ScaleAndRotateTransformation.Builder().setRotationDegrees((360 - p.rot) % 360).build());
        boolean skip0 = (p.o + off) > 0;
        if (p.z2 >= 1) {
            fx.add(new ZoomAnim(p.z, p.zx, p.zy, p.z2, p.zx2, p.zy2, mk.cD[p.clip], (p.o - mk.cO[p.clip]) + off, skip0));
        } else if (p.z > 1.001) {
            double half = 1 / p.z;
            fx.add(new Crop((float) (p.zx - half), (float) (p.zx + half), (float) (p.zy - half), (float) (p.zy + half)));
        }
        fx.add(Presentation.createForWidthAndHeight(mk.W, mk.H, mk.cropFit ? Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP : Presentation.LAYOUT_SCALE_TO_FIT));
        if (fin > 0 && PkV23.isMatrixTr(finK)) fx.add(new EdgeFx(finK, (float) mk.W / mk.H, fin, 0, p.d, off, skip0));
        if (fout > 0 && PkV23.isMatrixTr(foutK)) fx.add(new EdgeFx(foutK, (float) mk.W / mk.H, 0, fout, p.d, off, skip0));
        if (mk.cube != null) fx.add(androidx.media3.effect.SingleColorLut.createFromCube(mk.cube));
        addFilter(fx, mk.filt);
        if (mk.fps == 30) fx.add(androidx.media3.effect.FrameDropEffect.createDefaultFrameDropEffect(30f));
        List<TextureOverlay> mine = new ArrayList<>();
        for (PkV24.LayerSpec L : mk.layers) {   // v2.4 여러 겹 영상(아래부터 차례로)
            long ls0 = Math.max(L.at, p.o), le0 = Math.min(L.at + L.len, p.o + p.d);
            if (le0 - ls0 >= 30_000 && !L.frames.isEmpty()) mine.add(new PkV24.LayerOv(L, p.o, off));
        }
        for (Ov v : mk.ovs) {
            long s0 = Math.max(v.s, p.o), e0 = Math.min(v.e, p.o + p.d);
            if (e0 - s0 < 30_000) continue;
            if (v.an.isEmpty() && !v.path && v.tp == null && v.kf == null) mine.add(new Timed(v.bm, s0 - p.o, e0 - p.o, v.os, off));
            else mine.add(new PkV23b.Anim(v, s0 - p.o, e0 - p.o, v.s - p.o, v.e - p.o, off));
        }
        if (mk.pipFr != null) {
            long ps0 = Math.max(mk.pipAt, p.o), pe0 = Math.min(mk.pipAt + mk.pipLen, p.o + p.d);
            if (pe0 - ps0 >= 30_000) mine.add(new PkV23b.Pip(mk.pipFr, mk.pipAt, mk.pipLen, p.o, off, mk.pipGreen, mk.pipCx, mk.pipCy));
        }
        if (fin > 0 && PkV23.fadeCol(finK) != null)
            mine.add(new Fade("black".equals(PkV23.fadeCol(finK)) ? mk.black : mk.white, fin, 0, p.d, off));
        if (fout > 0 && PkV23.fadeCol(foutK) != null)
            mine.add(new Fade("black".equals(PkV23.fadeCol(foutK)) ? mk.black : mk.white, 0, fout, p.d, off));
        if (!mine.isEmpty()) fx.add(new OverlayEffect(ImmutableList.copyOf(mine)));
        return fx;
    }

    void cleanTemp() {
        File[] fs = act.getCacheDir().listFiles((d, nm) -> nm.startsWith("pickycut_rev_") || nm.startsWith("pickycut_tts_"));
        if (fs != null) for (File f : fs) f.delete();
    }

    // 나란히 보기: 두 스윙을 한 화면에 (왼·오 또는 위·아래), 소리는 첫째 것만
    void makeCompare(JSONObject cmp) {
        try {
            JSONObject ja = cmp.optJSONObject("a"), jb = cmp.optJSONObject("b");
            if (ja == null || jb == null) { ui.call("다됨", err("나란히 볼 영상 둘을 먼저 골라 주세요.")); return; }
            Src sa = srcAt(ja.optInt("s", -1)), sb = srcAt(jb.optInt("s", -1));
            if (sa == null || sb == null) { ui.call("다됨", err("고른 영상을 찾지 못했어요. 영상을 다시 골라 주세요.")); return; }
            final boolean tb = "tb".equals(cmp.optString("mode", "lr"));
            double spA = clamp(ja.optDouble("sp", 1), 0.25, 4, 1), spB = clamp(jb.optDouble("sp", 1), 0.25, 4, 1);
            long aA = Math.round(ja.optDouble("a", 0) * 1000), bA = Math.round(ja.optDouble("b", 0) * 1000);
            long aB = Math.round(jb.optDouble("a", 0) * 1000), bB = Math.round(jb.optDouble("b", 0) * 1000);
            if (bA - aA < 200 || bB - aB < 200) { ui.call("다됨", err("고른 부분이 너무 짧아요.")); return; }
            double lenMs = Math.min((bA - aA) / spA, (bB - aB) / spB);       // 결과 길이(ms): 둘 중 짧은 쪽에 맞춤
            long eA = aA + Math.round(lenMs * spA), eB = aB + Math.round(lenMs * spB);
            final int OW = tb ? 1080 : 1920, OH = tb ? 1920 : 1080, CW = tb ? 1080 : 960, CH = tb ? 960 : 1080;
            EditedMediaItem ia = cmpItem(sa, ja, aA, eA, spA, CW, CH, true);
            EditedMediaItem ib = cmpItem(sb, jb, aB, eB, spB, CW, CH, false);
            VideoCompositorSettings vcs = new VideoCompositorSettings() {
                @Override public Size getOutputSize(List<Size> inputSizes) { return new Size(OW, OH); }
                @Override public OverlaySettings getOverlaySettings(int inputId, long presentationTimeUs) {
                    float ax = tb ? 0f : (inputId == 0 ? -0.5f : 0.5f), ay = tb ? (inputId == 0 ? 0.5f : -0.5f) : 0f;
                    return new OverlaySettings.Builder().setBackgroundFrameAnchor(ax, ay).build();
                }
            };
            List<EditedMediaItemSequence> seqs = new ArrayList<>();
            seqs.add(new EditedMediaItemSequence(ImmutableList.of(ia)));
            seqs.add(new EditedMediaItemSequence(ImmutableList.of(ib)));
            Composition comp = new Composition.Builder(seqs).setVideoCompositorSettings(vcs).experimentalSetForceAudioTrack(true).build();
            File[] olds = act.getCacheDir().listFiles((d, nm) -> nm.startsWith("pickycut_out"));
            if (olds != null) for (File f : olds) if (System.currentTimeMillis() - f.lastModified() > 600_000L) f.delete();
            File out = new File(act.getCacheDir(), "pickycut_out_" + System.currentTimeMillis() + ".mp4");
            long t0 = SystemClock.elapsedRealtime();
            final long expectMs = Math.round(lenMs);
            Log.i(TAG, "make compare " + (tb ? "tb" : "lr") + " lenMs=" + expectMs + " " + OW + "x" + OH);
            handed = true;
            main.post(() -> {
                try {
                    startTransformer(comp, out, t0, expectMs);
                } catch (Throwable e) {
                    Log.e(TAG, "compare start fail", e);
                    running = null;
                    ui.call("다됨", err("나란히 만들기를 시작하지 못했어요. 두 영상을 짧게 골라 다시 해 주세요."));
                } finally {
                    preparing = false;
                }
            });
        } catch (Throwable e) {
            Log.e(TAG, "compare fail", e);
            ui.call("다됨", err("나란히 만들기를 시작하지 못했어요."));
        }
    }

    EditedMediaItem cmpItem(Src s, JSONObject j, long a, long b, double sp, int cw, int ch, boolean keepAudio) {
        List<Effect> fx = new ArrayList<>();
        if (Math.abs(sp - 1) > 1e-3) fx.add(new SpeedChangeEffect((float) sp));
        if (j.optBoolean("flip", false)) fx.add(new ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build());
        int rot = (((int) Math.round(j.optDouble("rot", 0) / 90.0) % 4 + 4) % 4) * 90;
        if (rot != 0) fx.add(new ScaleAndRotateTransformation.Builder().setRotationDegrees((360 - rot) % 360).build());
        fx.add(Presentation.createForWidthAndHeight(cw, ch, Presentation.LAYOUT_SCALE_TO_FIT));
        MediaItem.ClippingConfiguration.Builder cb = new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(a);
        if (b < s.ms - 30) cb.setEndPositionMs(b);
        MediaItem mi = new MediaItem.Builder().setUri(s.u).setClippingConfiguration(cb.build()).build();
        EditedMediaItem.Builder eb = new EditedMediaItem.Builder(mi);
        if (keepAudio) eb.setEffects(new Effects(audioFx(sp, 1), fx));
        else eb.setRemoveAudio(true).setEffects(new Effects(ImmutableList.of(), fx));
        return eb.build();
    }

    // 폰에서 만든 되풀이 음악(비트·잔잔·신남): 노래 파일 대신 이 소리를 깐다
    void useSynth(String kind) {
        new Thread(() -> {
            try {
                File f = PkExtra.synthMusic(act.getCacheDir(), kind);
                music = Uri.fromFile(f);
                int bpm = PkExtra.bpmOf(kind);
                musicMs = 16L * 60000L / bpm;
                String nm = PkV23.hasMusic(kind) ? PkV23.musicName(kind) : "calm".equals(kind) ? "잔잔한 음악" : "upbeat".equals(kind) ? "신나는 음악" : "비트 음악";
                musicName = nm;
                ui.call("음악골라짐", new JSONObject().put("ok", true).put("name", nm).put("sec", musicMs / 1000.0)
                        .put("kind", "calm".equals(kind) || "upbeat".equals(kind) || PkV23.hasMusic(kind) ? kind : "beat").put("bpm", bpm).toString());
            } catch (Throwable e) {
                Log.w(TAG, "synth fail " + e);
                ui.call("음악골라짐", err("음악을 만들지 못했어요. 폰 저장 공간을 보고 다시 해 주세요."));
            }
        }).start();
    }

    PkExtra.Rec rec;

    /** 녹음 시작: 마이크 허락이 없으면 허락을 부탁하고 쉬운 말로 알린다. 돌려주는 값은 {ok} 또는 {ok:false,msg} */
    String recStart(String id) {
        if (rec != null) return err("이미 녹음하는 중이에요.");
        if (act.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            main.post(() -> act.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 77));
            return err("마이크를 쓰게 허락해 주세요. 허락한 뒤 녹음 단추를 다시 눌러 주세요.");
        }
        String safe = id.replaceAll("[^A-Za-z0-9_]", "");
        if (safe.isEmpty()) safe = "x";
        PkExtra.Rec r = new PkExtra.Rec();
        String e = r.start(act, new File(act.getCacheDir(), "pickycut_rec_" + safe + ".pcm"));
        if (e != null) return err(e);
        rec = r;
        return "{\"ok\":true}";
    }

    String recStop() {
        PkExtra.Rec r = rec;
        rec = null;
        if (r == null) return err("녹음 중이 아니에요.");
        double sec = r.stop();
        try { return new JSONObject().put("ok", true).put("sec", sec).toString(); } catch (Exception e) { return "{\"ok\":true}"; }
    }

    void ttsSay(String text) { PkExtra.speakPreview(act, text); }

    /** 사람만 남기기 미리보기: 멈출 장면 한 장을 작게 뽑아 보여 준다 */
    void bgPreview(String json) {
        new Thread(() -> {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                JSONObject q = new JSONObject(json);
                Src s = srcAt(q.optInt("s", -1));
                if (s == null) { ui.call("배경미리", err("영상을 먼저 골라 주세요.")); return; }
                r.setDataSource(act, s.u);
                double k = Math.min(1.0, 540.0 / Math.max(1, Math.max(s.w, s.h)));
                Bitmap b = r.getScaledFrameAtTime(Math.round(q.optDouble("at", 0) * 1e6), MediaMetadataRetriever.OPTION_CLOSEST,
                        Math.max(2, (int) (s.w * k)), Math.max(2, (int) (s.h * k)));
                if (b == null) { ui.call("배경미리", err("장면을 꺼내지 못했어요.")); return; }
                Bitmap nb;
                try { nb = PkExtra.keepPerson(b, q.optString("mode", "blur")); }
                catch (Throwable e) { b.recycle(); Log.w(TAG, "bg preview fail " + e); ui.call("배경미리", err("사람만 남기기를 하지 못했어요. 사람이 크게 나온 장면으로 해 보세요.")); return; }
                b.recycle();
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                nb.compress(Bitmap.CompressFormat.JPEG, 70, bo);
                nb.recycle();
                ui.call("배경미리", new JSONObject().put("ok", true).put("url", "data:image/jpeg;base64," + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP)).toString());
            } catch (Throwable e) {
                Log.w(TAG, "bg preview " + e);
                ui.call("배경미리", err("사람만 남기기를 하지 못했어요."));
            } finally {
                try { r.release(); } catch (Exception ignored) { }
            }
        }).start();
    }
    int reqBitrate = 0, outFps = 0;
    static float OVPITCH = 1f;

    void startTransformer(Composition comp, File out, long t0, long expectMs) {
        Transformer.Builder tb = new Transformer.Builder(act);
        if (reqBitrate > 0)
            tb.setEncoderFactory(new androidx.media3.transformer.DefaultEncoderFactory.Builder(act)
                    .setRequestedVideoEncoderSettings(new androidx.media3.transformer.VideoEncoderSettings.Builder().setBitrate(reqBitrate).build()).build());
        running = tb
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(new Transformer.Listener() {
                    @Override
                    public void onCompleted(Composition c, ExportResult r) {
                        running = null;
                        double sec = (SystemClock.elapsedRealtime() - t0) / 1000.0;
                        Log.i(TAG, "make done sec=" + sec + " outMs=" + r.durationMs + " expectMs=" + expectMs + " bytes=" + r.fileSizeBytes);
                        new Thread(() -> save(out, sec, r.durationMs)).start();
                    }

                    @Override
                    public void onError(Composition c, ExportResult r, ExportException e) {
                        running = null;
                        Log.e(TAG, "make error code=" + e.errorCode + " " + e.getErrorCodeName(), e);
                        // Media3: 2xxx 파일 읽기 · 3xxx 풀기(디코더) · 4xxx 굽기(인코더) · 5xxx~ 처리·저장
                        String m = e.errorCode >= 3000 && e.errorCode < 4000
                                ? "이 영상은 폰에서 풀 수 없는 모양이에요. 다른 영상을 골라 주세요."
                                : e.errorCode >= 2000 && e.errorCode < 3000
                                ? "영상 파일을 읽지 못했어요. 영상을 다시 골라 주세요."
                                : "만들다 멈췄어요(" + e.getErrorCodeName() + "). 폰 저장 공간을 보고 다시 눌러 주세요.";
                        ui.call("다됨", err(m));
                    }
                }).build();
        running.start(comp, out.getAbsolutePath());
        poll();
    }

    static void addFilter(List<Effect> fx, String f) {
        switch (f) {
            case "gray": fx.add(RgbFilter.createGrayscaleFilter()); break;
            case "warm": fx.add(new RgbAdjustment.Builder().setRedScale(1.1f).setBlueScale(0.88f).build()); break;
            case "cool": fx.add(new RgbAdjustment.Builder().setRedScale(0.9f).setBlueScale(1.1f).build()); break;
            case "vivid":
                fx.add(new HslAdjustment.Builder().adjustSaturation(30f).build());
                fx.add(new Contrast(0.1f));
                break;
            case "bright": fx.add(new Brightness(0.1f)); break;
            case "soft":
                fx.add(new Contrast(-0.12f));
                fx.add(new HslAdjustment.Builder().adjustSaturation(-15f).build());
                break;
            default: PkV23.addFilter(fx, f); break;
        }
    }

    void poll() {
        main.postDelayed(() -> {
            Transformer t = running;
            if (t == null) return;
            ProgressHolder p = new ProgressHolder();
            if (t.getProgress(p) == Transformer.PROGRESS_STATE_AVAILABLE) ui.call("진행", String.valueOf(p.progress));
            poll();
        }, 400);
    }

    /** 조각마다 새 소리 거르개 (Sonic 은 상태가 있어 같이 쓰면 안 됨) */
    static List<AudioProcessor> audioFx(double speed, double louder) {
        List<AudioProcessor> a = new ArrayList<>();
        if (Math.abs(speed - 1) > 1e-3 || Math.abs(OVPITCH - 1f) > 1e-3) {
            SonicAudioProcessor s = new SonicAudioProcessor();
            s.setSpeed((float) speed);
            s.setPitch(OVPITCH);
            a.add(s);
        }
        if (Math.abs(louder - 1) > 1e-3) a.addAll(volFx(louder));
        return a;
    }

    static List<AudioProcessor> volFx(double vol) {
        ChannelMixingAudioProcessor m = new ChannelMixingAudioProcessor();
        // 12-02 v2.1: 1~2 채널만 있으면 5.1 소리 영상에서 만들기가 터짐 → 8 채널까지
        for (int ch = 1; ch <= 8; ch++)
            m.putChannelMixingMatrix(ChannelMixingMatrix.create(ch, ch).scaleBy((float) vol));
        List<AudioProcessor> a = new ArrayList<>();
        a.add(m);
        return a;
    }

    /** 멈출 장면 한 장을 영상 크기 jpg 로 뽑는다. */
    String bgErr = null;

    File freezeFrame(Src s, long atMs, int no, String bg) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(act, s.u);
            Bitmap b = r.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
            if (b == null) b = r.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) return null;
            if (s.w > 0 && s.h > 0 && (b.getWidth() != s.w || b.getHeight() != s.h)) {
                Bitmap sc = Bitmap.createScaledBitmap(b, s.w, s.h, true);
                b.recycle();
                b = sc;
            }
            if (bg != null && !bg.isEmpty()) {
                try {
                    Bitmap nb = PkExtra.keepPerson(b, bg);
                    b.recycle();
                    b = nb;
                } catch (Throwable e) {
                    Log.w(TAG, "keepPerson fail " + e);
                    bgErr = "사람만 남기기를 하지 못했어요. 사람이 크게 나온 장면으로 다시 골라 보세요.";
                    b.recycle();
                    return null;
                }
            }
            File f = new File(act.getCacheDir(), "pickycut_freeze_" + no + ".jpg");
            try (OutputStream os = new FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.JPEG, 95, os); }
            Log.i(TAG, "freeze frame " + atMs + "ms " + b.getWidth() + "x" + b.getHeight());
            b.recycle();
            return f;
        } catch (Exception e) {
            Log.w(TAG, "freeze frame fail " + e);
            return null;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /** 그리기 그림: 화면에서 그린 모양(0~1 자리, 굵기는 폭 대비)을 영상 크기 투명 그림에 */
    static Bitmap drawBitmap(JSONArray a, int W, int H) {
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < a.length(); i++) {
            JSONObject s = a.optJSONObject(i);
            if (s == null) continue;
            float x1 = (float) s.optDouble("x1", 0) * W, y1 = (float) s.optDouble("y1", 0) * H;
            float x2 = (float) s.optDouble("x2", 0) * W, y2 = (float) s.optDouble("y2", 0) * H;
            float w = Math.max(1f, (float) s.optDouble("w", 0.01) * W);
            try { p.setColor(Color.parseColor(s.optString("c", "#E53935"))); } catch (Exception e) { p.setColor(Color.RED); }
            p.setStrokeWidth(w);
            String t = s.optString("t", "line");
            if ("stk".equals(t)) {
                PkExtra.sticker(c, s.optString("k", "star"), x1, y1, Math.max(8f, (float) s.optDouble("w", 0.2) * W));
            } else if ("circle".equals(t)) {
                c.drawCircle(x1, y1, Math.max(2f, (float) Math.hypot(x2 - x1, y2 - y1)), p);
            } else {
                c.drawLine(x1, y1, x2, y2, p);
                if ("arrow".equals(t)) {
                    double ang = Math.atan2(y2 - y1, x2 - x1), L = Math.max(w * 3.5, W * 0.05);
                    c.drawLine(x2, y2, (float) (x2 - L * Math.cos(ang - 0.45)), (float) (y2 - L * Math.sin(ang - 0.45)), p);
                    c.drawLine(x2, y2, (float) (x2 - L * Math.cos(ang + 0.45)), (float) (y2 - L * Math.sin(ang + 0.45)), p);
                }
            }
        }
        return b;
    }

    static Bitmap captionBitmap(String text, int videoW) { return captionBitmap(text, videoW, 1f, "#FFFFFF", true, "bold"); }

    /** 자막 그림: 글 + 검은 테두리 + (띠). 글꼴 bold/normal/serif, 영상 폭의 88% 안에 들게 글 크기를 줄인다. */
    static Bitmap captionBitmap(String text, int videoW, float scale, String col, boolean band, String font) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Typeface tf = "serif".equals(font) ? Typeface.create(Typeface.SERIF, Typeface.BOLD)
                : "normal".equals(font) ? Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                : Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
        p.setTypeface(tf);
        float size = videoW * 0.07f * scale;
        p.setTextSize(size);
        float maxW = videoW * 0.88f;
        while (p.measureText(text) > maxW && size > 12) { size *= 0.92f; p.setTextSize(size); }
        Paint.FontMetrics fm = p.getFontMetrics();
        int pad = (int) (size * 0.45f);
        int w = (int) (p.measureText(text) + pad * 2), h = (int) (fm.descent - fm.ascent + pad * 2);
        Bitmap b = Bitmap.createBitmap(Math.max(w, 2), Math.max(h, 2), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        if (band) {
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(Color.argb(150, 0, 0, 0));
            c.drawRoundRect(new RectF(0, 0, w, h), size * 0.3f, size * 0.3f, bg);
        }
        float y = pad - fm.ascent;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(size * 0.12f);
        p.setColor(Color.BLACK);
        c.drawText(text, pad, y, p);
        p.setStyle(Paint.Style.FILL);
        int fc;
        try { fc = Color.parseColor(col); } catch (Exception e) { fc = Color.WHITE; }
        p.setColor(fc);
        c.drawText(text, pad, y, p);
        return b;
    }

    // ───────────────────────── 효과음 (폰에서 직접 만든 소리) ─────────────────────────
    static final int SR = 44100;

    /** 효과음 + 내 목소리(녹음) + 글 읽어 주기 소리를 한 줄 wav 로. 아무것도 없으면 null. 원래 소리 낮출 때(duck)도 모은다. */
    static class Xa {
        final float[] pcm; final long atUs; final float g;
        Xa(float[] pcm, long atUs, float g) { this.pcm = pcm; this.atUs = atUs; this.g = g; }
    }

    File mixWav(JSONObject o, JSONArray caps, long totalUs, List<long[]> duck, String[] err, List<Xa> xa) {
        try {
            JSONArray sfx = o.optJSONArray("sfx"), rec = o.optJSONArray("rec");
            JSONObject ttsO = o.optJSONObject("tts");
            boolean ttsOn = ttsO != null && ttsO.optBoolean("on", false) && caps != null;
            boolean duckOn = o.optBoolean("duck", false);
            boolean hasSfx = sfx != null && sfx.length() > 0, hasRec = rec != null && rec.length() > 0;
            boolean hasXa = xa != null && !xa.isEmpty();
            if (!hasSfx && !hasRec && !ttsOn && !hasXa) return null;
            int n = (int) Math.min((long) SR * 600, totalUs * SR / 1_000_000L);   // 12-02 v2.1: 영상보다 길면 결과가 늘어남
            float[] mix = new float[n];
            java.util.Random rnd = new java.util.Random(7);
            if (hasSfx) for (int i = 0; i < sfx.length() && i < 60; i++) {
                JSONObject s = sfx.optJSONObject(i);
                if (s == null) continue;
                int at = (int) (clamp(s.optDouble("t", 0), 0, 600, 0) * SR);
                float g = (float) clamp(s.optDouble("v", 0.8), 0, 1.5, 0.8);
                float[] snd = sfxSound(s.optString("k", "ding"), rnd);
                for (int j = 0; j < snd.length && at + j < n; j++) mix[at + j] += snd[j] * g;
            }
            if (hasXa) for (Xa x : xa) {
                int at = (int) (x.atUs * SR / 1_000_000L);
                for (int j = 0; j < x.pcm.length && at + j < n; j++) mix[at + j] += x.pcm[j] * x.g;
            }
            if (hasRec) for (int i = 0; i < rec.length() && i < 20; i++) {
                JSONObject r = rec.optJSONObject(i);
                if (r == null) continue;
                File pcm = new File(act.getCacheDir(), "pickycut_rec_" + r.optString("id", "x").replaceAll("[^A-Za-z0-9_]", "") + ".pcm");
                if (!pcm.exists() || pcm.length() < 400) continue;
                double t = clamp(r.optDouble("t", 0), 0, 600, 0);
                float g = (float) clamp(r.optDouble("v", 1), 0, 2, 1);
                String vfx = r.optString("fx", "none");
                double recSec = pcm.length() / 2.0 / SR;
                if (!vfx.isEmpty() && !"none".equals(vfx)) {   // v2.3 목소리 바꾸기
                    float[] x = PkV23.voice(PkV23.loadPcm(pcm), vfx);
                    int at2 = (int) (t * SR);
                    for (int j = 0; j < x.length && at2 + j < n; j++) mix[at2 + j] += x[j] * g;
                    recSec = x.length / (double) SR;
                } else PkExtra.addPcm(mix, pcm, (int) (t * SR), g);
                if (duckOn) duck.add(new long[]{(long) (t * 1e6), (long) ((t + recSec) * 1e6)});
            }
            if (ttsOn) {
                List<PkExtra.Voice> vs = PkExtra.tts(act, caps, act.getCacheDir(), err);
                if (vs == null) return null;
                for (PkExtra.Voice v : vs) {
                    int at = (int) (Math.max(0, v.t) * SR);
                    for (int j = 0; j < v.pcm.length && at + j < n; j++) mix[at + j] += v.pcm[j] * 0.9f;
                    if (duckOn) duck.add(new long[]{(long) (v.t * 1e6), (long) ((v.t + v.pcm.length / (double) SR) * 1e6)});
                }
            }
            float pk = 0;
            for (float v : mix) pk = Math.max(pk, Math.abs(v));
            if (pk > 0.98f) { float g = 0.98f / pk; for (int i = 0; i < n; i++) mix[i] *= g; }
            File f = new File(act.getCacheDir(), "pickycut_sfx.wav");
            PkExtra.writeWav(f, mix);
            return f;
        } catch (Exception e) {
            Log.w(TAG, "mix wav fail " + e);
            err[0] = "소리를 한 줄로 합치지 못했어요.";
            return null;
        }
    }
    /** 딩(종)·휙(바람)·짝(박수)·뿅(올라가는 소리)·딱(공 맞는 소리) */
    static float[] sfxSound(String k, java.util.Random rnd) {
        float[] z23 = PkV23.sfx(k, rnd);
        if (z23 != null) return z23;
        int n;
        float[] o;
        switch (k) {
            case "whoosh": {
                n = (int) (SR * 0.45);
                o = new float[n];
                float lp = 0;
                for (int i = 0; i < n; i++) {
                    double t = (double) i / n;
                    double env = Math.sin(Math.PI * t) * Math.sin(Math.PI * t);
                    float a = (float) (0.05 + 0.25 * t);   // 갈수록 밝게
                    lp += a * ((float) rnd.nextGaussian() - lp);
                    o[i] = (float) (lp * env * 0.9);
                }
                return o;
            }
            case "clap": {
                n = (int) (SR * 0.25);
                o = new float[n];
                int[] starts = {0, (int) (SR * 0.012), (int) (SR * 0.024)};
                for (int st : starts)
                    for (int i = st; i < n; i++) {
                        double t = (i - st) / (double) SR;
                        o[i] += (float) (rnd.nextGaussian() * Math.exp(-t * (st == starts[2] ? 18 : 120)) * 0.35);
                    }
                return o;
            }
            case "pop": {
                n = (int) (SR * 0.18);
                o = new float[n];
                double ph = 0;
                for (int i = 0; i < n; i++) {
                    double t = (double) i / SR;
                    double f = 500 + 2500 * t / 0.18;
                    ph += 2 * Math.PI * f / SR;
                    o[i] = (float) (Math.sin(ph) * Math.exp(-t * 14) * 0.6);
                }
                return o;
            }
            case "tock": {
                n = (int) (SR * 0.12);
                o = new float[n];
                for (int i = 0; i < n; i++) {
                    double t = (double) i / SR;
                    o[i] = (float) ((Math.sin(2 * Math.PI * 1800 * t) * 0.5 + rnd.nextGaussian() * 0.5) * Math.exp(-t * 60) * 0.8);
                }
                return o;
            }
            default: {   // ding
                n = (int) (SR * 0.9);
                o = new float[n];
                for (int i = 0; i < n; i++) {
                    double t = (double) i / SR;
                    o[i] = (float) ((Math.sin(2 * Math.PI * 1318.5 * t) * 0.6 + Math.sin(2 * Math.PI * 2637 * t) * 0.25
                            + Math.sin(2 * Math.PI * 3955.5 * t) * 0.1) * Math.exp(-t * 4.5) * 0.55);
                }
                return o;
            }
        }
    }

    // ───────────────────────── 귀: 소리 풀기 ─────────────────────────
    static class Pcm {
        short[] d;      // 16kHz 한 줄
        long t0Us;      // 첫 표본의 원본 시각
    }

    /** 영상 소리를 startUs~endUs 만큼 풀어 16kHz 한 줄(모노)로. 소리가 없으면 null. */
    static Pcm pcm16k(android.content.Context ctx, Uri u, long startUs, long endUs) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        try {
            ex.setDataSource(ctx, u, null);
            int track = -1;
            MediaFormat f = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat g = ex.getTrackFormat(i);
                String m = g.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) { track = i; f = g; break; }
            }
            if (track < 0) return null;
            ex.selectTrack(track);
            dec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME));
            dec.configure(f, null, null, 0);
            dec.start();
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            int sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE), ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            boolean isFloat = false;
            // 12-02 v2.1: 원래 빠르기(48k) 통째로 모으면 10분에 100MB 넘음 → 풀면서 바로 16k 로 (시각 기준 평균)
            long capN = Math.min((endUs - startUs) * 16000L / 1_000_000L + 2, 16000L * 610);
            short[] d = new short[(int) Math.max(capN, 16)];
            int curI = -1, curCnt = 0, maxI = -1;
            float curSum = 0;
            long firstUs = -1;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEnd = false, outEnd = false;
            long guard = SystemClock.elapsedRealtime();
            while (!outEnd && SystemClock.elapsedRealtime() - guard < 120_000) {
                if (!inEnd) {
                    int ii = dec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(ii);
                        int sz = ex.readSampleData(ib, 0);
                        long t = ex.getSampleTime();
                        if (sz < 0 || t > endUs + 200_000) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEnd = true;
                        } else {
                            dec.queueInputBuffer(ii, 0, sz, t, 0);
                            ex.advance();
                        }
                    }
                }
                int oi = dec.dequeueOutputBuffer(info, 5000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        isFloat = of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT;
                } else if (oi >= 0) {
                    ByteBuffer ob = dec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ByteBuffer bb = ob.slice().order(ByteOrder.nativeOrder());
                        int frames = isFloat ? info.size / 4 / ch : info.size / 2 / ch;
                        for (int j = 0; j < frames; j++) {
                            long t = info.presentationTimeUs + (long) j * 1_000_000L / sr;
                            if (t < startUs || t >= endUs) continue;
                            float sum = 0;
                            for (int c = 0; c < ch; c++)
                                sum += isFloat ? bb.getFloat((j * ch + c) * 4) * 32767f : bb.getShort((j * ch + c) * 2);
                            if (firstUs < 0) firstUs = t;
                            int idx = (int) ((t - firstUs) * 16000L / 1_000_000L);
                            if (idx != curI) {
                                if (curI >= 0 && curI < d.length && curCnt > 0) {
                                    d[curI] = (short) Math.max(-32768, Math.min(32767, curSum / curCnt));
                                    maxI = Math.max(maxI, curI);
                                }
                                curI = idx; curSum = 0; curCnt = 0;
                            }
                            curSum += sum / ch;
                            curCnt++;
                        }
                    }
                    dec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outEnd = true;
                }
            }
            if (curI >= 0 && curI < d.length && curCnt > 0) {
                d[curI] = (short) Math.max(-32768, Math.min(32767, curSum / curCnt));
                maxI = Math.max(maxI, curI);
            }
            if (maxI < 0) return null;
            if (maxI + 1 < d.length) d = Arrays.copyOf(d, maxI + 1);
            Pcm p = new Pcm();
            p.d = d;
            p.t0Us = firstUs;
            return p;
        } finally {
            try { if (dec != null) { dec.stop(); dec.release(); } } catch (Exception ignored) { }
            ex.release();
        }
    }

    // ───────────────────────── 귀: 공 맞는 '딱' 찾기 ─────────────────────────
    /** 쉬운편집.py 임팩트찾기 를 그대로 옮김: 10ms 창 에너지가 앞 300ms 평균의 12배 넘게 튀고, 전체 최댓값의 25% 넘고,
     *  중앙값보다 20dB 크고, 0.06~0.12초 뒤 8dB 넘게 사그라드는 곳. 비율 큰 차례로 후보 목록. */
    static List<double[]> impactCandidates(short[] a) {
        int win = 160, n = a.length / win;
        List<double[]> res = new ArrayList<>();
        if (n < 50) return res;
        double[] e = new double[n];
        for (int i = 0; i < n; i++) {
            double s = 0;
            for (int j = 0; j < win; j++) { double v = a[i * win + j] / 32768.0; s += v * v; }
            e[i] = s / win + 1e-9;
        }
        double[] sorted = e.clone();
        Arrays.sort(sorted);
        double med = sorted[n / 2], max = sorted[n - 1];
        double run = 0;
        double[] prev = new double[n];
        for (int i = 0; i < n; i++) {
            // 파이썬: 앞[0]=e[0], 앞[i]=sum(e[i-30..i-1])/30 (앞쪽은 0 으로 채움)
            prev[i] = i == 0 ? e[0] : run / 30;
            run += e[i];
            if (i >= 30) run -= e[i - 30];
        }
        for (int i = 0; i < n; i++) {
            double after;
            if (i + 12 <= n) { after = 0; for (int j = i + 6; j < i + 12; j++) after += e[j]; after /= 6; } else after = e[i];
            double ratio = e[i] / (prev[i] + 1e-9);
            if (ratio > 12 && e[i] > max * 0.25 && e[i] > med * 100 && e[i] > after * 6.3)
                res.add(new double[]{i * win / 16000.0, ratio});
        }
        res.sort((x, y) -> Double.compare(y[1], x[1]));
        return res;
    }

    /** 쉬운편집.py 움직임비: 그 앞뒤 0.4초 화면 변화가 영상 보통 변화의 몇 배인지 (스윙 0.97~4.32, 화면녹화 딸깍 0.56) */
    static double motionRatio(MediaMetadataRetriever r, long aMs, long bMs, long tMs) {
        long step = 66;
        java.util.HashMap<Long, int[]> cache = new java.util.HashMap<>();
        List<Double> local = new ArrayList<>(), glob = new ArrayList<>();
        for (long t = Math.max(aMs, tMs - 400); t + step <= Math.min(bMs, tMs + 400); t += step) {
            double d = frameDiff(r, cache, t, t + step);
            if (d >= 0) local.add(d);
        }
        int pairs = 24;
        for (int i = 0; i < pairs; i++) {
            long t = aMs + (long) ((bMs - aMs - step) * (i + 0.5) / pairs);
            double d = frameDiff(r, cache, t, t + step);
            if (d >= 0) glob.add(d);
        }
        if (local.isEmpty() || glob.size() < 5) return 99;
        double mx = 0;
        for (double v : local) mx = Math.max(mx, v);
        java.util.Collections.sort(glob);
        double med = glob.get(glob.size() / 2);
        return mx / (med + 0.05);
    }

    static double frameDiff(MediaMetadataRetriever r, java.util.HashMap<Long, int[]> cache, long t1, long t2) {
        int[] a = gray(r, cache, t1), b = gray(r, cache, t2);
        if (a == null || b == null || a.length != b.length) return -1;
        long s = 0;
        for (int i = 0; i < a.length; i++) s += Math.abs(a[i] - b[i]);
        return (double) s / a.length;
    }

    static int[] gray(MediaMetadataRetriever r, java.util.HashMap<Long, int[]> cache, long tMs) {
        if (cache.containsKey(tMs)) return cache.get(tMs);
        int[] g = null;
        try {
            Bitmap b = r.getScaledFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 96, 96);
            if (b != null) {
                Bitmap s = Bitmap.createScaledBitmap(b, 96, Math.max(8, 96 * b.getHeight() / Math.max(1, b.getWidth())), true);
                int[] px = new int[s.getWidth() * s.getHeight()];
                s.getPixels(px, 0, s.getWidth(), 0, 0, s.getWidth(), s.getHeight());
                g = new int[px.length];
                for (int i = 0; i < px.length; i++) {
                    int c = px[i];
                    g[i] = (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000;
                }
                if (s != b) s.recycle();
                b.recycle();
            }
        } catch (Exception ignored) { }
        cache.put(tMs, g);
        return g;
    }

    /** v2.3b 사람 가운데 찾기: {s,a,b} 원본 초 → '사람찾음' {ok,s,cx,cy,hf,n} (cx·cy 0~1 화면 비율, hf 사람 키/화면 키) */
    // ───────────────────────── v2.4 ─────────────────────────
    volatile boolean busyTrack = false;
    volatile android.media.AudioTrack voiceTrk;

    /** 고른 점(x,y 0~1)을 a~b 초 동안 따라간다. 결과: {ok, pts:[[원본초,x,y]...]} */
    void trackPoint(String json) {
        if (busyTrack) { ui.call("추적됨", err("지금 따라가는 중이에요. 조금만 기다려 주세요.")); return; }
        busyTrack = true;
        new Thread(() -> {
            try {
                JSONObject q = new JSONObject(json);
                Src s = srcAt(q.optInt("s", -1));
                if (s == null) { ui.call("추적됨", err("영상을 먼저 골라 주세요.")); return; }
                long aMs = Math.max(0, Math.round(q.optDouble("a", 0) * 1000)), bMs = Math.min(s.ms, Math.round(q.optDouble("b", s.ms / 1000.0) * 1000));
                if (bMs - aMs < 300) { ui.call("추적됨", err("따라갈 구간이 너무 짧아요.")); return; }
                List<float[]> r = PkV24.track(act, s.u, aMs, bMs, clamp(q.optDouble("x", 0.5), 0, 1, 0.5), clamp(q.optDouble("y", 0.5), 0, 1, 0.5), s.w, s.h);
                JSONArray pts = new JSONArray();
                for (float[] p : r) pts.put(new JSONArray().put(Math.round(p[0] * 1000) / 1000.0).put(Math.round(p[1] * 1000) / 1000.0).put(Math.round(p[2] * 1000) / 1000.0));
                ui.call("추적됨", new JSONObject().put("ok", true).put("pts", pts).put("tag", q.optString("tag", "")).toString());
            } catch (Throwable e) {
                Log.w(TAG, "track fail " + e);
                ui.call("추적됨", err("점을 따라가지 못했어요. 점을 다른 곳(더 또렷한 곳)에 찍어 다시 해 주세요."));
            } finally { busyTrack = false; }
        }).start();
    }

    /** 흔들림 잡기 미리보기: 결과 시각(초)별 이동값을 화면에 알린다. 화면이 영상에 그대로 입혀 보여 준다. */
    void stabPreview(String json) {
        new Thread(() -> {
            try {
                JSONObject q = new JSONObject(json);
                Src s = srcAt(q.optInt("s", -1));
                if (s == null) { ui.call("흔들잡기미리", err("영상을 먼저 골라 주세요.")); return; }
                long aMs = Math.max(0, Math.round(q.optDouble("a", 0) * 1000)), bMs = Math.min(s.ms, Math.round(q.optDouble("b", s.ms / 1000.0) * 1000));
                Object[] st = PkV23b.stabTable(act, s.u, aMs, bMs, clamp(q.optDouble("sp", 1), 0.25, 4, 1), s.w, s.h);
                if (st == null) { ui.call("흔들잡기미리", err("이 구간은 너무 짧거나 흔들림을 잴 수 없어요.")); return; }
                long[] t = (long[]) st[0]; float[] dx = (float[]) st[1], dy = (float[]) st[2];
                JSONArray ta = new JSONArray(), xa2 = new JSONArray(), ya = new JSONArray();
                for (int i = 0; i < t.length; i++) { ta.put(t[i] / 1e6); xa2.put(dx[i]); ya.put(dy[i]); }
                ui.call("흔들잡기미리", new JSONObject().put("ok", true).put("t", ta).put("dx", xa2).put("dy", ya).put("zoom", PkV23b.STAB_ZOOM).toString());
            } catch (Throwable e) {
                ui.call("흔들잡기미리", err("흔들림을 재지 못했어요."));
            }
        }).start();
    }

    /** 목소리 바꾸기 들어 보기: 내 녹음(id) 또는 고른 영상 소리 앞 4초에 효과(fx)를 걸어 바로 틀어 준다. */
    void voiceTry(String json) {
        new Thread(() -> {
            try {
                JSONObject q = new JSONObject(json);
                String fx = q.optString("fx", "none");
                float[] x = null;
                String id = q.optString("id", "").replaceAll("[^A-Za-z0-9_]", "");
                if (!id.isEmpty()) {
                    File pcm = new File(act.getCacheDir(), "pickycut_rec_" + id + ".pcm");
                    if (pcm.exists() && pcm.length() > 400) x = PkV23.loadPcm(pcm);
                }
                if (x == null) {
                    Src s = srcAt(q.optInt("s", -1));
                    if (s != null) {
                        long aMs = Math.max(0, Math.round(q.optDouble("a", 0) * 1000));
                        x = PkV24.decodeAudio(act, s.u, aMs, Math.min(s.ms, aMs + 4000));
                    }
                }
                if (x == null || x.length < 2000) { ui.call("목소리들음", err("들려 줄 소리가 없어요. 녹음을 먼저 하거나 소리 있는 영상을 골라 주세요.")); return; }
                if (x.length > SR * 8) x = java.util.Arrays.copyOf(x, SR * 8);
                if (!fx.isEmpty() && !"none".equals(fx)) x = PkV23.voice(x, fx);
                short[] pcm16 = new short[x.length];
                float pk = 0;
                for (float v : x) pk = Math.max(pk, Math.abs(v));
                float g = pk > 0.98f ? 0.98f / pk : 1f;
                for (int i = 0; i < x.length; i++) pcm16[i] = (short) Math.max(-32767, Math.min(32767, x[i] * g * 32767));
                android.media.AudioTrack old = voiceTrk;
                if (old != null) { try { old.stop(); old.release(); } catch (Throwable ignored) { } }
                android.media.AudioTrack at = new android.media.AudioTrack.Builder()
                        .setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build())
                        .setAudioFormat(new android.media.AudioFormat.Builder().setSampleRate(SR).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).build())
                        .setBufferSizeInBytes(pcm16.length * 2).setTransferMode(android.media.AudioTrack.MODE_STATIC).build();
                at.write(pcm16, 0, pcm16.length);
                voiceTrk = at;
                at.play();
                ui.call("목소리들음", new JSONObject().put("ok", true).put("sec", pcm16.length / (double) SR).toString());
            } catch (Throwable e) {
                Log.w(TAG, "voiceTry fail " + e);
                ui.call("목소리들음", err("목소리를 들려 주지 못했어요."));
            }
        }).start();
    }

    /** 제목 그림 미리보기: 폰이 그린 그림을 작은 jpg(base64)로 화면에 보낸다. */
    void cardPreview(String json) {
        new Thread(() -> {
            try {
                JSONObject q = new JSONObject(json);
                Bitmap b = PkV24.titleCard(540, q.optInt("h", 960), q.optString("t", ""), q.optString("sub", ""), q.optString("st", "navy"));
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, 80, bo);
                b.recycle();
                ui.call("제목미리", new JSONObject().put("ok", true).put("b64", android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP)).toString());
            } catch (Throwable e) {
                ui.call("제목미리", err("제목 그림을 그리지 못했어요."));
            }
        }).start();
    }

    void findPerson(String json) {
        if (busyEar) { ui.call("사람찾음", err("지금 찾는 중이에요. 조금만 기다려 주세요.")); return; }
        busyEar = true;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject(json);
                Src s = srcAt(o.optInt("s", 0));
                if (s == null) { ui.call("사람찾음", err("영상을 먼저 골라 주세요.")); return; }
                long aMs = Math.max(0, Math.round(o.optDouble("a", 0) * 1000));
                long bMs = Math.min(s.ms, Math.round(o.optDouble("b", s.ms / 1000.0) * 1000));
                if (bMs - aMs < 200) { ui.call("사람찾음", err("조각이 너무 짧아요.")); return; }
                float[] r = PkV23b.personCenter(act, s.u, aMs, bMs, s.w, s.h);
                if (r == null) { ui.call("사람찾음", err("사람을 찾지 못했어요. 확대 자리는 손으로 골라 주세요.")); return; }
                ui.call("사람찾음", new JSONObject().put("ok", true).put("s", o.optInt("s", 0)).put("cx", Math.round(r[0] * 1000) / 1000.0)
                        .put("cy", Math.round(r[1] * 1000) / 1000.0).put("hf", Math.round(r[2] * 1000) / 1000.0).put("n", (int) r[3]).toString());
            } catch (Throwable e) {
                Log.w(TAG, "person fail", e);
                ui.call("사람찾음", err("사람 찾기에 실패했어요. 다른 조각으로 해 보세요."));
            } finally {
                busyEar = false;
            }
        }).start();
    }

    /** 화면에서 부름: {s, a, b} (원본 초) → '딱찾음' {ok, at(원본 초), ratio, motion, msg} */
    void findImpact(String json) {
        if (busyEar) { ui.call("딱찾음", err("지금 찾는 중이에요. 조금만 기다려 주세요.")); return; }
        busyEar = true;
        new Thread(() -> {
            long t0 = SystemClock.elapsedRealtime();
            try {
                JSONObject o = new JSONObject(json);
                Src s = srcAt(o.optInt("s", 0));
                if (s == null) { ui.call("딱찾음", err("영상을 먼저 골라 주세요.")); return; }
                long aMs = Math.max(0, Math.round(o.optDouble("a", 0) * 1000));
                long bMs = Math.min(s.ms, Math.round(o.optDouble("b", s.ms / 1000.0) * 1000));
                if (bMs - aMs > 600_000) bMs = aMs + 600_000;
                Pcm p = pcm16k(act, s.u, aMs * 1000L, bMs * 1000L);
                if (p == null) { ui.call("딱찾음", err("이 영상에는 소리가 없어서 '딱' 소리를 못 찾아요.")); return; }
                List<double[]> cand = impactCandidates(p.d);
                Log.i(TAG, "ear cand=" + cand.size() + " pcm=" + p.d.length + " t0=" + p.t0Us);
                if (cand.isEmpty()) { ui.call("딱찾음", err("공 맞는 '딱' 소리를 못 찾았어요. 장면을 손으로 골라 주세요.")); return; }
                // v2.5: 그림을 차례대로 한 번만 풀어 잼(옛 길은 2초 기준점 영상에서 77초·값 어긋남)
                List<Long> cms = new ArrayList<>();
                for (int i = 0; i < cand.size() && i < 3; i++) cms.add(Math.round((p.t0Us / 1e6 + cand.get(i)[0]) * 1000));
                java.util.HashMap<Long, int[]> fr = PkEar.grab(act, s.u, PkEar.allTimes(aMs, bMs, cms));
                double[] gs = fr == null ? null : PkEar.globalStats(fr, aMs, bMs);
                Log.i(TAG, "ear grab frames=" + (fr == null ? -1 : fr.size()) + " med=" + (gs == null ? -1 : gs[0]) + " p75=" + (gs == null ? -1 : gs[1]) + " ms=" + (SystemClock.elapsedRealtime() - t0));
                if (gs != null) {
                    for (int i = 0; i < cms.size(); i++) {
                        double at = cms.get(i) / 1000.0;
                        double[] j = PkEar.judge(fr, gs, aMs, bMs, cms.get(i));
                        Log.i(TAG, "ear try at=" + at + " ratio=" + cand.get(i)[1] + " motion=" + j[0] + " locmax=" + j[2] + " ok=" + j[1]);
                        if (j[1] > 0) {
                            ui.call("딱찾음", new JSONObject().put("ok", true).put("s", o.optInt("s", 0)).put("at", Math.round(at * 1000) / 1000.0)
                                    .put("ratio", Math.round(cand.get(i)[1] * 10) / 10.0).put("motion", Math.round(j[0] * 100) / 100.0)
                                    .put("sec", (SystemClock.elapsedRealtime() - t0) / 1000.0).toString());
                            return;
                        }
                    }
                    ui.call("딱찾음", err("'딱' 소리는 있는데 그때 스윙 움직임이 안 보여요. 장면을 손으로 골라 주세요."));
                    return;
                }
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(act, s.u);
                    for (int i = 0; i < cand.size() && i < 3; i++) {
                        double at = p.t0Us / 1e6 + cand.get(i)[0];
                        double mv = motionRatio(r, aMs, bMs, Math.round(at * 1000));
                        Log.i(TAG, "ear try at=" + at + " ratio=" + cand.get(i)[1] + " motion=" + mv);
                        if (mv >= 0.8 && mv <= 8.0) {
                            ui.call("딱찾음", new JSONObject().put("ok", true).put("s", o.optInt("s", 0)).put("at", Math.round(at * 1000) / 1000.0)
                                    .put("ratio", Math.round(cand.get(i)[1] * 10) / 10.0).put("motion", Math.round(mv * 100) / 100.0)
                                    .put("sec", (SystemClock.elapsedRealtime() - t0) / 1000.0).toString());
                            return;
                        }
                    }
                } finally {
                    try { r.release(); } catch (Exception ignored) { }
                }
                ui.call("딱찾음", err("'딱' 소리는 있는데 그때 스윙 움직임이 안 보여요. 장면을 손으로 골라 주세요."));
            } catch (Exception e) {
                Log.w(TAG, "ear fail", e);
                ui.call("딱찾음", err("소리를 읽지 못했어요. 다른 영상으로 해 보세요."));
            } finally {
                busyEar = false;
            }
        }).start();
    }

    // ───────────────────────── v2.3: 조용한 곳 빼기 · 공 맞는 곳(하이라이트) 찾기 ─────────────────────────
    /** {s,a,b,min} 원본 초 → '조용찾음' {ok,s,runs:[[시작,끝]...] 원본 초} */
    void findQuiet(String json) {
        if (busyEar) { ui.call("조용찾음", err("지금 찾는 중이에요. 조금만 기다려 주세요.")); return; }
        busyEar = true;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject(json);
                Src s = srcAt(o.optInt("s", 0));
                if (s == null) { ui.call("조용찾음", err("영상을 먼저 골라 주세요.")); return; }
                long aMs = Math.max(0, Math.round(o.optDouble("a", 0) * 1000));
                long bMs = Math.min(s.ms, Math.round(o.optDouble("b", s.ms / 1000.0) * 1000));
                if (bMs - aMs > 600_000) bMs = aMs + 600_000;
                Pcm p = pcm16k(act, s.u, aMs * 1000L, bMs * 1000L);
                if (p == null) { ui.call("조용찾음", err("이 영상에는 소리가 없어서 조용한 곳을 못 찾아요.")); return; }
                List<double[]> q = PkV23.quietRuns(p.d, Math.max(0.3, o.optDouble("min", 0.8)));
                JSONArray arr = new JSONArray();
                for (int i = 0; i < q.size() && i < 30; i++)
                    arr.put(new JSONArray().put(Math.round((p.t0Us / 1e6 + q.get(i)[0]) * 1000) / 1000.0).put(Math.round((p.t0Us / 1e6 + q.get(i)[1]) * 1000) / 1000.0));
                Log.i(TAG, "quiet runs=" + q.size());
                ui.call("조용찾음", new JSONObject().put("ok", true).put("s", o.optInt("s", 0)).put("runs", arr).toString());
            } catch (Throwable e) {
                Log.w(TAG, "quiet fail", e);
                ui.call("조용찾음", err("소리를 읽지 못했어요. 다른 영상으로 해 보세요."));
            } finally {
                busyEar = false;
            }
        }).start();
    }

    /** {s,a,b} 원본 초 → '하이라이트찾음' {ok,s,hits:[원본 초...]} (딱 소리 + 그때 움직임 확인, 3초 안 겹침 빼고 여섯 곳까지) */
    void findHits(String json) {
        if (busyEar) { ui.call("하이라이트찾음", err("지금 찾는 중이에요. 조금만 기다려 주세요.")); return; }
        busyEar = true;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject(json);
                Src s = srcAt(o.optInt("s", 0));
                if (s == null) { ui.call("하이라이트찾음", err("영상을 먼저 골라 주세요.")); return; }
                long aMs = Math.max(0, Math.round(o.optDouble("a", 0) * 1000));
                long bMs = Math.min(s.ms, Math.round(o.optDouble("b", s.ms / 1000.0) * 1000));
                if (bMs - aMs > 600_000) bMs = aMs + 600_000;
                Pcm p = pcm16k(act, s.u, aMs * 1000L, bMs * 1000L);
                if (p == null) { ui.call("하이라이트찾음", err("이 영상에는 소리가 없어서 '딱' 소리를 못 찾아요.")); return; }
                List<double[]> cand = impactCandidates(p.d);
                List<Double> hits = new ArrayList<>();
                // v2.5: 후보 열넷·전체 쌍을 한 번에 차례대로 풀고, 보통 변화도 한 번만 잰다
                List<Long> cms = new ArrayList<>();
                for (int i = 0; i < cand.size() && i < 14; i++) cms.add(Math.round((p.t0Us / 1e6 + cand.get(i)[0]) * 1000));
                java.util.HashMap<Long, int[]> fr = cms.isEmpty() ? null : PkEar.grab(act, s.u, PkEar.allTimes(aMs, bMs, cms));
                double[] gs = fr == null ? null : PkEar.globalStats(fr, aMs, bMs);
                Log.i(TAG, "hits cand=" + cms.size() + " frames=" + (fr == null ? -1 : fr.size()));
                if (gs != null) {
                    for (int i = 0; i < cms.size() && hits.size() < 6; i++) {
                        double at = cms.get(i) / 1000.0;
                        boolean near = false;
                        for (double h : hits) if (Math.abs(h - at) < 3.0) near = true;
                        if (near) continue;
                        if (PkEar.judge(fr, gs, aMs, bMs, cms.get(i))[1] > 0) hits.add(at);
                    }
                    cand = new ArrayList<>();   // 옛 길 건너뜀
                }
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try {
                    r.setDataSource(act, s.u);
                    for (int i = 0; i < cand.size() && i < 14 && hits.size() < 6; i++) {
                        double at = p.t0Us / 1e6 + cand.get(i)[0];
                        boolean near = false;
                        for (double h : hits) if (Math.abs(h - at) < 3.0) near = true;
                        if (near) continue;
                        double mv = motionRatio(r, aMs, bMs, Math.round(at * 1000));
                        if (mv >= 0.8 && mv <= 8.0) hits.add(Math.round(at * 1000) / 1000.0);
                    }
                } finally {
                    try { r.release(); } catch (Exception ignored) { }
                }
                java.util.Collections.sort(hits);
                if (hits.isEmpty()) { ui.call("하이라이트찾음", err("공 맞는 곳을 못 찾았어요. 장면을 손으로 골라 주세요.")); return; }
                JSONArray arr = new JSONArray();
                for (double h : hits) arr.put(h);
                ui.call("하이라이트찾음", new JSONObject().put("ok", true).put("s", o.optInt("s", 0)).put("hits", arr).toString());
            } catch (Throwable e) {
                Log.w(TAG, "hits fail", e);
                ui.call("하이라이트찾음", err("소리를 읽지 못했어요. 다른 영상으로 해 보세요."));
            } finally {
                busyEar = false;
            }
        }).start();
    }

    // ───────────────────────── 말 듣고 자막 저절로 ─────────────────────────
    static class Seg {
        long a, b;      // 원본 us
        double outS, outE;
        short[] pcm;
        String text;
    }

    /** 말소리 덩어리 찾기: 30ms 창 에너지가 바닥보다 크게 오른 곳, 0.5초 넘게 쉬면 끊고, 7초 넘으면 자른다. */
    static List<int[]> speechRuns(short[] a) {
        int win = 480, n = a.length / win;
        List<int[]> res = new ArrayList<>();
        if (n < 5) return res;
        double[] e = new double[n];
        for (int i = 0; i < n; i++) {
            double s = 0;
            for (int j = 0; j < win; j++) { double v = a[i * win + j] / 32768.0; s += v * v; }
            e[i] = s / win + 1e-10;
        }
        double[] so = e.clone();
        Arrays.sort(so);
        double floor = so[n / 5], thr = Math.max(floor * 8, 2e-5);
        int i = 0;
        while (i < n) {
            if (e[i] < thr) { i++; continue; }
            int st = i, last = i;
            while (i < n && (i - last) * 30 < 500 && (i - st) * 30 < 7000) { if (e[i] >= thr) last = i; i++; }
            if ((last - st + 1) * 30 >= 300) res.add(new int[]{Math.max(0, st * win - 3200), Math.min(a.length, (last + 1) * win + 3200)});
            i = last + 1;
        }
        return res;
    }

    void autoCaption(String json) {
        if (busyCap) { ui.call("자동자막", err("지금 듣는 중이에요. 조금만 기다려 주세요.")); return; }
        if (Build.VERSION.SDK_INT < 33) { ui.call("자동자막", err("이 기능은 안드로이드 13 이상 폰에서 돼요.")); return; }
        if (act.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            main.post(() -> act.requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 77));
            ui.call("자동자막", err("말 알아듣기 허락 창이 떠요. '허용'을 누른 뒤 다시 눌러 주세요."));
            return;
        }
        busyCap = true;
        new Thread(() -> {
            try {
                JSONObject o = new JSONObject(json);
                List<Piece> ps = pieces(o.getJSONArray("clips"));
                List<Seg> segs = new ArrayList<>();
                바깥:
                for (Piece p : ps) {
                    if (p.still) continue;
                    if (segs.size() >= 40) break;
                    Src s = srcAt(p.s);
                    if (s == null) continue;
                    Pcm pc = pcm16k(act, s.u, p.a * 1000L, p.b * 1000L);
                    if (pc == null) continue;
                    for (int[] run : speechRuns(pc.d)) {
                        Seg g = new Seg();
                        g.pcm = Arrays.copyOfRange(pc.d, run[0], run[1]);
                        g.a = pc.t0Us + run[0] * 1_000_000L / 16000;
                        g.b = pc.t0Us + run[1] * 1_000_000L / 16000;
                        g.outS = (p.o + (g.a - p.a * 1000L) / p.sp) / 1e6;
                        g.outE = Math.min((p.o + p.d) / 1e6, (p.o + (g.b - p.a * 1000L) / p.sp) / 1e6);
                        segs.add(g);
                        if (segs.size() >= 40) break 바깥;
                    }
                }
                Log.i(TAG, "cap segs=" + segs.size());
                if (segs.isEmpty()) { busyCap = false; ui.call("자동자막", err("말소리를 못 찾았어요. 소리가 있는 영상인지 봐 주세요.")); return; }
                ui.call("진행글", "말소리 " + segs.size() + "곳을 듣는 중이에요");
                final boolean onDev = SpeechRecognizer.isOnDeviceRecognitionAvailable(act);
                main.post(() -> recog(segs, 0, onDev, SystemClock.elapsedRealtime(), new int[]{0}));
            } catch (Exception e) {
                Log.w(TAG, "cap fail", e);
                busyCap = false;
                ui.call("자동자막", err("소리를 읽지 못했어요. 다른 영상으로 해 보세요."));
            }
        }).start();
    }

    /** 덩어리 하나씩 폰 말 알아듣기에 소리를 직접 흘려 넣는다(마이크 안 씀). 메인 줄에서만 부른다. */
    void recog(List<Seg> segs, int k, boolean onDev, long t0, int[] lastErr) {
        if (k >= segs.size()) {
            try {
                JSONArray items = new JSONArray();
                int got = 0;
                for (Seg g : segs) {
                    if (g.text == null || g.text.trim().isEmpty()) continue;
                    String t = g.text.trim();
                    if (t.length() > 60) t = t.substring(0, 60);
                    items.put(new JSONObject().put("t", t).put("s", Math.round(g.outS * 100) / 100.0).put("e", Math.round(g.outE * 100) / 100.0));
                    got++;
                }
                Log.i(TAG, "cap done got=" + got + "/" + segs.size() + " onDev=" + onDev + " lastErr=" + lastErr[0]);
                busyCap = false;
                if (got == 0) {
                    String m = (lastErr[0] == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || lastErr[0] == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
                            ? "폰에 한국어 말 알아듣기 자료가 아직 없어요. 와이파이에서 한 번 받으면 그다음부터 인터넷 없이 돼요."
                            : "말을 알아듣지 못했어요(" + lastErr[0] + "). 말소리가 또렷한 영상으로 해 보세요.";
                    if (onDev && Build.VERSION.SDK_INT >= 33 && (lastErr[0] == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || lastErr[0] == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) {
                        try {
                            SpeechRecognizer dl = SpeechRecognizer.createOnDeviceSpeechRecognizer(act);
                            dl.triggerModelDownload(recIntent(null));
                            dl.destroy();
                        } catch (Exception ignored) { }
                    }
                    ui.call("자동자막", err(m));
                    return;
                }
                ui.call("자동자막", new JSONObject().put("ok", true).put("items", items).put("engine", onDev ? "폰 안" : "폰 기본")
                        .put("n", segs.size()).put("sec", (SystemClock.elapsedRealtime() - t0) / 1000.0).toString());
            } catch (Exception e) {
                busyCap = false;
                ui.call("자동자막", err("자막을 만들지 못했어요."));
            }
            return;
        }
        Seg g = segs.get(k);
        ui.call("진행글", "말 듣는 중 " + (k + 1) + " / " + segs.size());
        final boolean[] done = {false};
        final String[] part = {null};
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            final SpeechRecognizer sr = onDev ? SpeechRecognizer.createOnDeviceSpeechRecognizer(act) : SpeechRecognizer.createSpeechRecognizer(act);
            Runnable next = () -> {
                if (done[0]) return;
                done[0] = true;
                try { sr.destroy(); } catch (Exception ignored) { }
                try { pipe[0].close(); } catch (Exception ignored) { }   // 12-02 v2.1: 다 듣고 나서 닫는다(먼저 닫으면 빈 소리)
                main.post(() -> recog(segs, k + 1, onDev, t0, lastErr));
            };
            sr.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle b) { }
                public void onBeginningOfSpeech() { }
                public void onRmsChanged(float v) { }
                public void onBufferReceived(byte[] b) { }
                public void onEndOfSpeech() { }
                public void onPartialResults(Bundle b) {   // v2.5: 마지막 결과가 비면 중간 결과를 쓴다
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).trim().isEmpty()) part[0] = r.get(0);
                }
                public void onEvent(int t, Bundle b) { }

                public void onError(int code) {
                    Log.w(TAG, "rec err seg" + k + " code=" + code);
                    lastErr[0] = code;
                    next.run();
                }

                public void onResults(Bundle b) {
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && r.get(0) != null && !r.get(0).trim().isEmpty()) g.text = r.get(0);
                    else if (part[0] != null) g.text = part[0];
                    Log.i(TAG, "rec seg" + k + " '" + g.text + "' final=" + r + " part=" + part[0] + " keys=" + b.keySet());
                    next.run();
                }
            });
            sr.startListening(recIntent(pipe[0]));
            final short[] pcm = g.pcm;
            new Thread(() -> {
                try (OutputStream os = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    byte[] buf = new byte[(pcm.length + 16000) * 2];   // 끝에 1초 고요
                    for (int i = 0; i < pcm.length; i++) { buf[2 * i] = (byte) pcm[i]; buf[2 * i + 1] = (byte) (pcm[i] >> 8); }
                    // v2.5: 한꺼번에 쓰면 폰 말 알아듣기가 4ms 만에 끝(EOF)으로 보고 빈 결과(12-11 잼) → 실제 빠르기로 0.1초씩
                    for (int off = 0; off < buf.length && !done[0]; off += 3200) {
                        os.write(buf, off, Math.min(3200, buf.length - off));
                        os.flush();
                        Thread.sleep(100);
                    }
                } catch (Exception ignored) { }
            }).start();
            long limit = pcm.length / 16 + 15000;   // 말 길이 + 15초
            main.postDelayed(() -> { if (!done[0]) { Log.w(TAG, "rec timeout seg" + k); try { sr.cancel(); } catch (Exception ignored) { } next.run(); } }, limit);
        } catch (Exception e) {
            Log.w(TAG, "rec start fail", e);
            lastErr[0] = -1;
            main.post(() -> recog(segs, k + 1, onDev, t0, lastErr));
        }
    }

    static Intent recIntent(ParcelFileDescriptor src) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        if (src != null) {   // v2.5: 영상 소리는 끝까지 듣게(말 사이 쉼에서 일찍 끝내지 않게), 중간 결과도 받기
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000);
        }
        if (src != null && Build.VERSION.SDK_INT >= 33) {
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, src);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000);
        }
        return i;
    }

    /** 다 구운 파일을 갤러리 Movies/pickycut 에 넣는다. */
    void save(File f, double sec, long outMs) {
        String name = "pickycut_" + new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.KOREA).format(new java.util.Date()) + ".mp4";
        ContentResolver cr = act.getContentResolver();
        Uri item = null;
        f = PkAv.fixAudioDelay(f); // 12-11 소리 앞 채움 2048칸 떼서 화면과 맞춤
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Video.Media.DISPLAY_NAME, name);
            v.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            v.put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/pickycut");
            v.put(MediaStore.Video.Media.IS_PENDING, 1);
            item = cr.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (item == null) throw new Exception("insert");
            long n = 0;
            try (InputStream in = new FileInputStream(f); OutputStream o = cr.openOutputStream(item)) {
                byte[] buf = new byte[1 << 16];
                int k;
                while ((k = in.read(buf)) > 0) { o.write(buf, 0, k); n += k; }
            }
            v.clear();
            v.put(MediaStore.Video.Media.IS_PENDING, 0);
            cr.update(item, v, null, null);
            f.delete();
            Log.i(TAG, "saved Movies/pickycut/" + name + " bytes=" + n);
            ui.call("다됨", new JSONObject().put("ok", true).put("name", name).put("sec", sec)
                    .put("outSec", outMs / 1000.0)
                    .put("msg", String.format("다 됐어요! %.1f초 걸렸어요. 갤러리 'pickycut' 앨범에 %s (%.1f초, %.1fMB) 저장했어요.", sec, name, outMs / 1000.0, n / 1048576.0)).toString());
        } catch (Exception e) {
            Log.e(TAG, "save fail", e);
            if (item != null) try { cr.delete(item, null, null); } catch (Exception ignored) { }
            ui.call("다됨", err("만들기는 됐는데 갤러리에 넣지 못했어요. 폰 저장 공간을 보고 다시 눌러 주세요."));
        }
    }
}
