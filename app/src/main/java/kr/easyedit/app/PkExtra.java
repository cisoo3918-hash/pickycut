package kr.easyedit.app;

// pickycut v2.2: 폰에서 직접 만드는 음악·스티커·목소리 녹음·글 읽어 주기·소리 거르개·사람만 남기기·거꾸로 장면 뽑기.
// 사서 쓰는 소리·그림 없음: 음악·스티커는 전부 코드로 만든다.

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaMetadataRetriever;
import android.media.MediaRecorder;
import android.net.Uri;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.BaseAudioProcessor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class PkExtra {
    static final String TAG = "pickycut";
    static final int SR = 44100;

    private PkExtra() { }

    // ───────────── wav 쓰기 ─────────────
    static void writeWav(File f, float[] mix) throws Exception {
        int n = mix.length, bytes = n * 2;
        try (OutputStream os = new java.io.BufferedOutputStream(new FileOutputStream(f))) {
            ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            h.put("RIFF".getBytes("US-ASCII")).putInt(36 + bytes).put("WAVE".getBytes("US-ASCII"))
                    .put("fmt ".getBytes("US-ASCII")).putInt(16).putShort((short) 1).putShort((short) 1)
                    .putInt(SR).putInt(SR * 2).putShort((short) 2).putShort((short) 16)
                    .put("data".getBytes("US-ASCII")).putInt(bytes);
            os.write(h.array());
            byte[] buf = new byte[bytes];
            for (int i = 0; i < n; i++) {
                int v = (int) Math.max(-32767, Math.min(32767, mix[i] * 32767));
                buf[2 * i] = (byte) v;
                buf[2 * i + 1] = (byte) (v >> 8);
            }
            os.write(buf);
        }
    }

    // ───────────── 음악 (되풀이하는 16박) ─────────────
    static int bpmOf(String kind) { if (PkV23.hasMusic(kind)) return PkV23.bpm(kind); return "calm".equals(kind) ? 72 : "upbeat".equals(kind) ? 128 : 100; }

    static File synthMusic(File dir, String kind) throws Exception {
        if (PkV23.hasMusic(kind)) return PkV23.synthMusic(dir, kind);
        if (!"calm".equals(kind) && !"upbeat".equals(kind)) kind = "beat";
        File f = new File(dir, "pickycut_mu_" + kind + "_v1.wav");
        if (f.exists() && f.length() > 10000) return f;
        int bpm = bpmOf(kind);
        int beat = SR * 60 / bpm, beats = 16, n = beat * beats;
        float[] m = new float[n];
        Random r = new Random(5);
        if ("beat".equals(kind)) {
            double[] bass = {55.0, 55.0, 65.4, 49.0};
            for (int b = 0; b < beats; b++) {
                int at = b * beat, bar = b / 4, pos = b % 4;
                if (pos == 0 || pos == 2) kick(m, at, 0.9f);
                if (pos == 1 || pos == 3) snare(m, at, 0.5f, r);
                hat(m, at, 0.18f, r);
                hat(m, at + beat / 2, 0.12f, r);
                if (pos == 0 || pos == 2) tone(m, at, bass[bar % 4] * 2, beat * 1.6, 0.35f, 0);
            }
        } else if ("calm".equals(kind)) {
            double[][] ch = {{220.0, 261.6, 329.6}, {174.6, 220.0, 261.6}, {261.6, 329.6, 392.0}, {196.0, 246.9, 293.7}};
            for (int bar = 0; bar < 4; bar++) {
                int at = bar * 4 * beat, len = 4 * beat;
                for (double fq : ch[bar]) pad(m, at, len, fq, 0.13f);
                for (int k = 0; k < 8; k++) tone(m, at + k * beat / 2, ch[bar][k % 3] * 2, beat * 0.9, 0.12f, 1);
                tone(m, at, ch[bar][0] / 2, beat * 3.5, 0.2f, 0);
            }
        } else {
            double[] root = {130.8, 196.0, 220.0, 174.6};
            double[][] ch = {{261.6, 329.6, 392.0}, {392.0, 493.9, 587.3}, {440.0, 523.3, 659.3}, {349.2, 440.0, 523.3}};
            for (int b = 0; b < beats; b++) {
                int at = b * beat, bar = b / 4, pos = b % 4;
                kick(m, at, 0.85f);
                hat(m, at + beat / 2, 0.22f, r);
                if (pos == 1 || pos == 3) snare(m, at, 0.45f, r);
                for (int k = 0; k < 2; k++) {
                    int a2 = at + k * beat / 2;
                    tone(m, a2, root[bar] * ((k == 0) ? 0.5 : 1.0), beat * 0.45, 0.3f, 0);
                    tone(m, a2, ch[bar][(b * 2 + k) % 3], beat * 0.35, 0.16f, 1);
                }
            }
        }
        float pk = 0.0001f;
        for (float v : m) pk = Math.max(pk, Math.abs(v));
        float g = 0.8f / pk;
        for (int i = 0; i < n; i++) m[i] *= g;
        writeWav(f, m);
        return f;
    }

    static void kick(float[] m, int at, float g) {
        int n = (int) (SR * 0.28);
        double ph = 0;
        for (int i = 0; i < n && at + i < m.length; i++) {
            double t = (double) i / SR, fq = 45 + 110 * Math.exp(-t * 28);
            ph += 2 * Math.PI * fq / SR;
            m[at + i] += (float) (Math.sin(ph) * Math.exp(-t * 11) * g);
        }
    }

    static void snare(float[] m, int at, float g, Random r) {
        int n = (int) (SR * 0.2);
        for (int i = 0; i < n && at + i < m.length; i++) {
            double t = (double) i / SR;
            m[at + i] += (float) ((r.nextGaussian() * 0.5 + Math.sin(2 * Math.PI * 190 * t) * 0.4) * Math.exp(-t * 20) * g);
        }
    }

    static void hat(float[] m, int at, float g, Random r) {
        int n = (int) (SR * 0.05);
        float prev = 0;
        for (int i = 0; i < n && at + i < m.length; i++) {
            double t = (double) i / SR;
            float x = (float) r.nextGaussian();
            float hp = x - prev;
            prev = x;
            m[at + i] += (float) (hp * Math.exp(-t * 90) * g);
        }
    }

    /** type 0: 사인+약간 겹소리, 1: 뜯는 소리(빨리 사라짐) */
    static void tone(float[] m, int at, double fq, double lenSamples, float g, int type) {
        int n = (int) lenSamples;
        for (int i = 0; i < n && at + i < m.length; i++) {
            double t = (double) i / SR;
            double env = type == 1 ? Math.exp(-t * 7) : Math.min(1, t * 80) * Math.exp(-t * (3.0 / Math.max(0.2, lenSamples / SR)));
            double s = Math.sin(2 * Math.PI * fq * t) + 0.3 * Math.sin(4 * Math.PI * fq * t);
            m[at + i] += (float) (s * env * g);
        }
    }

    static void pad(float[] m, int at, int len, double fq, float g) {
        for (int i = 0; i < len && at + i < m.length; i++) {
            double t = (double) i / SR, x = (double) i / len;
            double env = Math.min(1, x * 6) * Math.min(1, (1 - x) * 6);
            m[at + i] += (float) ((Math.sin(2 * Math.PI * fq * t) + Math.sin(2 * Math.PI * fq * 1.004 * t)) * 0.5 * env * g);
        }
    }

    // ───────────── 스티커 (그려서 만듦) ─────────────
    static final String[] STK = {"ball", "flag", "star", "check", "x", "n1", "n2", "n3", "bubble"};

    /** (cx,cy) 가운데, size 는 한 변 픽셀 */
    static void sticker(Canvas c, String k, float cx, float cy, float size) {
        if (PkV23.hasSticker(k)) { PkV23.drawSticker(c, k, cx, cy, size); return; }
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float r = size / 2f;
        p.setStyle(Paint.Style.FILL);
        switch (k) {
            case "ball": {
                p.setColor(Color.WHITE);
                c.drawCircle(cx, cy, r, p);
                p.setColor(Color.rgb(200, 200, 200));
                for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++)
                    if (Math.abs(i) + Math.abs(j) < 3) c.drawCircle(cx + i * r * 0.45f, cy + j * r * 0.45f, r * 0.09f, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(r * 0.08f); p.setColor(Color.rgb(120, 120, 120));
                c.drawCircle(cx, cy, r, p);
                break;
            }
            case "flag": {
                p.setColor(Color.rgb(60, 60, 60));
                c.drawRect(cx - r * 0.5f, cy - r, cx - r * 0.38f, cy + r, p);
                Path t = new Path();
                t.moveTo(cx - r * 0.38f, cy - r); t.lineTo(cx + r * 0.9f, cy - r * 0.5f); t.lineTo(cx - r * 0.38f, cy); t.close();
                p.setColor(Color.rgb(229, 57, 53));
                c.drawPath(t, p);
                p.setColor(Color.rgb(40, 140, 60));
                c.drawOval(new RectF(cx - r * 0.8f, cy + r * 0.8f, cx + r * 0.6f, cy + r), p);
                break;
            }
            case "star": {
                Path t = new Path();
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2 + i * Math.PI / 5, rr = (i % 2 == 0) ? r : r * 0.42;
                    float x = (float) (cx + rr * Math.cos(a)), y = (float) (cy + rr * Math.sin(a));
                    if (i == 0) t.moveTo(x, y); else t.lineTo(x, y);
                }
                t.close();
                p.setColor(Color.rgb(255, 214, 0));
                c.drawPath(t, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(r * 0.07f); p.setColor(Color.rgb(200, 140, 0));
                c.drawPath(t, p);
                break;
            }
            case "check": {
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
                p.setStrokeWidth(r * 0.32f); p.setColor(Color.rgb(22, 163, 74));
                Path t = new Path();
                t.moveTo(cx - r * 0.7f, cy); t.lineTo(cx - r * 0.2f, cy + r * 0.55f); t.lineTo(cx + r * 0.75f, cy - r * 0.6f);
                c.drawPath(t, p);
                break;
            }
            case "x": {
                p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(r * 0.32f); p.setColor(Color.rgb(229, 57, 53));
                c.drawLine(cx - r * 0.65f, cy - r * 0.65f, cx + r * 0.65f, cy + r * 0.65f, p);
                c.drawLine(cx + r * 0.65f, cy - r * 0.65f, cx - r * 0.65f, cy + r * 0.65f, p);
                break;
            }
            case "n1": case "n2": case "n3": {
                p.setColor(Color.rgb(230, 74, 37));
                c.drawCircle(cx, cy, r, p);
                p.setColor(Color.WHITE);
                p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                p.setTextSize(r * 1.5f);
                p.setTextAlign(Paint.Align.CENTER);
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText(k.substring(1), cx, cy - (fm.ascent + fm.descent) / 2, p);
                break;
            }
            default: {   // bubble
                p.setColor(Color.WHITE);
                RectF rc = new RectF(cx - r, cy - r * 0.7f, cx + r, cy + r * 0.5f);
                c.drawRoundRect(rc, r * 0.35f, r * 0.35f, p);
                Path t = new Path();
                t.moveTo(cx - r * 0.4f, cy + r * 0.45f); t.lineTo(cx - r * 0.7f, cy + r * 0.95f); t.lineTo(cx - r * 0.05f, cy + r * 0.45f); t.close();
                c.drawPath(t, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(r * 0.06f); p.setColor(Color.rgb(60, 60, 60));
                c.drawRoundRect(rc, r * 0.35f, r * 0.35f, p);
                p.setStyle(Paint.Style.FILL); p.setColor(Color.rgb(30, 30, 30));
                p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(r * 0.7f);
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText("굿샷!", cx, (rc.top + rc.bottom) / 2 - (fm.ascent + fm.descent) / 2, p);
            }
        }
    }

    // ───────────── 목소리 녹음 ─────────────
    static class Rec {
        AudioRecord ar;
        Thread th;
        volatile boolean run;
        volatile long frames;
        File f;

        String start(Context ctx, File file) {
            try {
                int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) return "이 폰에서는 녹음을 시작할 수 없어요.";
                ar = new AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SR));
                if (ar.getState() != AudioRecord.STATE_INITIALIZED) { ar.release(); ar = null; return "마이크를 열 수 없어요. 다른 앱이 마이크를 쓰고 있는지 봐 주세요."; }
                f = file;
                run = true;
                frames = 0;
                ar.startRecording();
                final AudioRecord a = ar;
                th = new Thread(() -> {
                    byte[] buf = new byte[8192];
                    try (OutputStream os = new java.io.BufferedOutputStream(new FileOutputStream(file))) {
                        while (run && frames < SR * 120L) {   // 2분까지
                            int n = a.read(buf, 0, buf.length);
                            if (n > 0) { os.write(buf, 0, n); frames += n / 2; }
                            else if (n < 0) break;
                        }
                    } catch (Exception e) { Log.w(TAG, "rec fail " + e); }
                });
                th.start();
                return null;
            } catch (Exception e) {
                Log.w(TAG, "rec start " + e);
                return "녹음을 시작하지 못했어요.";
            }
        }

        double stop() {
            run = false;
            try { if (th != null) th.join(2000); } catch (Exception ignored) { }
            try { if (ar != null) { ar.stop(); ar.release(); } } catch (Exception ignored) { }
            ar = null;
            return frames / (double) SR;
        }
    }

    /** 녹음 pcm(44100 mono 16bit)을 mix 의 at 자리에 더한다 */
    static void addPcm(float[] mix, File pcm, int at, float gain) {
        try (FileInputStream in = new FileInputStream(pcm)) {
            byte[] b = new byte[(int) pcm.length()];
            int got = 0, n;
            while (got < b.length && (n = in.read(b, got, b.length - got)) > 0) got += n;
            int cnt = got / 2;
            for (int i = 0; i < cnt && at + i < mix.length; i++) {
                short v = (short) ((b[2 * i] & 0xff) | (b[2 * i + 1] << 8));
                mix[at + i] += v / 32768f * gain;
            }
        } catch (Exception e) { Log.w(TAG, "addPcm " + e); }
    }

    // ───────────── 글 읽어 주기 ─────────────
    static class Voice { double t; float[] pcm; }

    static TextToSpeech previewTts;

    static void speakPreview(Context ctx, String text) {
        try {
            final String tx = text;
            if (previewTts != null) { previewTts.speak(tx, TextToSpeech.QUEUE_FLUSH, null, "pv"); return; }
            previewTts = new TextToSpeech(ctx.getApplicationContext(), st -> {
                if (st == TextToSpeech.SUCCESS) {
                    previewTts.setLanguage(Locale.KOREAN);
                    previewTts.speak(tx, TextToSpeech.QUEUE_FLUSH, null, "pv");
                }
            });
        } catch (Exception e) { Log.w(TAG, "tts preview " + e); }
    }

    /** 자막마다 한국어 말소리 파일을 만들어 44100 mono 로 돌려 준다. 못 하면 null 과 이유(err[0]). */
    static List<Voice> tts(Context ctx, JSONArray caps, File dir, String[] err) {
        final CountDownLatch init = new CountDownLatch(1);
        final int[] st = {-1};
        final TextToSpeech[] tt = {null};
        List<Voice> out = new ArrayList<>();
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                tt[0] = new TextToSpeech(ctx.getApplicationContext(), s -> { st[0] = s; init.countDown(); });
            });
            if (!init.await(10, TimeUnit.SECONDS) || st[0] != TextToSpeech.SUCCESS || tt[0] == null) {
                err[0] = "이 폰에 글 읽어 주는 기능이 없거나 켜지지 않았어요. 폰 설정에서 '텍스트 음성 변환'을 확인해 주세요.";
                return null;
            }
            TextToSpeech t = tt[0];
            int lr = t.setLanguage(Locale.KOREAN);
            if (lr == TextToSpeech.LANG_MISSING_DATA || lr == TextToSpeech.LANG_NOT_SUPPORTED) {
                err[0] = "이 폰에 한국어 읽기 소리가 없어요. 폰 설정에서 한국어 음성 데이터를 받아 주세요.";
                return null;
            }
            final CountDownLatch[] cur = {null};
            t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { if (cur[0] != null) cur[0].countDown(); }
                @Override public void onError(String id) { if (cur[0] != null) cur[0].countDown(); }
            });
            int made = 0;
            for (int i = 0; i < caps.length() && made < 20; i++) {
                JSONObject c = caps.optJSONObject(i);
                if (c == null) continue;
                String tx = c.optString("t", "").trim();
                if (tx.isEmpty()) continue;
                if (tx.length() > 60) tx = tx.substring(0, 60);
                File f = new File(dir, "pickycut_tts_" + made + ".wav");
                f.delete();
                cur[0] = new CountDownLatch(1);
                int rc = t.synthesizeToFile(tx, null, f, "u" + i);
                if (rc != TextToSpeech.SUCCESS) continue;
                if (!cur[0].await(20, TimeUnit.SECONDS)) continue;
                float[] pcm = readWavMono44k(f);
                if (pcm == null || pcm.length < 100) continue;
                Voice v = new Voice();
                v.t = c.optDouble("s", 0);
                v.pcm = pcm;
                out.add(v);
                made++;
            }
            try { t.shutdown(); } catch (Exception ignored) { }
            if (out.isEmpty()) { err[0] = "글 읽어 주는 소리를 만들지 못했어요. 자막 글을 확인해 주세요."; return null; }
            return out;
        } catch (Exception e) {
            Log.w(TAG, "tts fail " + e);
            err[0] = "글 읽어 주는 소리를 만들다 멈췄어요.";
            return null;
        }
    }

    static float[] readWavMono44k(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int got = 0, n;
            while (got < b.length && (n = in.read(b, got, b.length - got)) > 0) got += n;
            ByteBuffer bb = ByteBuffer.wrap(b, 0, got).order(ByteOrder.LITTLE_ENDIAN);
            if (got < 44 || bb.getInt(0) != 0x46464952) return null;
            int pos = 12, sr = 22050, ch = 1, bits = 16, ds = -1, dl = 0;
            while (pos + 8 <= got) {
                int id = bb.getInt(pos), sz = bb.getInt(pos + 4);
                if (id == 0x20746d66) { ch = bb.getShort(pos + 10); sr = bb.getInt(pos + 12); bits = bb.getShort(pos + 22); }
                else if (id == 0x61746164) { ds = pos + 8; dl = Math.min(sz < 0 ? got : sz, got - ds); break; }
                pos += 8 + sz + (sz & 1);
            }
            if (ds < 0 || bits != 16 || ch < 1) return null;
            int frames = dl / 2 / ch;
            float[] mono = new float[frames];
            for (int i = 0; i < frames; i++) {
                float s = 0;
                for (int c2 = 0; c2 < ch; c2++) s += bb.getShort(ds + (i * ch + c2) * 2) / 32768f;
                mono[i] = s / ch;
            }
            if (sr == SR) return mono;
            int outN = (int) ((long) frames * SR / sr);
            float[] o = new float[outN];
            for (int i = 0; i < outN; i++) {
                double x = (double) i * sr / SR;
                int i0 = (int) x;
                int i1 = Math.min(frames - 1, i0 + 1);
                double fr = x - i0;
                o[i] = (float) (mono[Math.min(frames - 1, i0)] * (1 - fr) + mono[i1] * fr);
            }
            return o;
        } catch (Exception e) {
            Log.w(TAG, "read wav " + e);
            return null;
        }
    }

    // ───────────── 소리 거르개: 낮은 웅웅 빼기·조용할 때 줄이기·목소리 나올 때 원래 소리 낮추기 ─────────────
    static class GainProc extends BaseAudioProcessor {
        final boolean denoise;
        final long[][] duck;       // 이 조각 안의 [시작,끝) us
        final float duckGain;
        long frame = 0;
        float[] hpX, hpY, env, gate;

        GainProc(boolean denoise, long[][] duck, float duckGain) {
            this.denoise = denoise; this.duck = duck; this.duckGain = duckGain;
        }

        @Override
        protected AudioProcessor.AudioFormat onConfigure(AudioProcessor.AudioFormat in) throws AudioProcessor.UnhandledAudioFormatException {
            if (in.encoding != androidx.media3.common.C.ENCODING_PCM_16BIT) throw new AudioProcessor.UnhandledAudioFormatException(in);
            int ch = Math.max(1, in.channelCount);
            hpX = new float[ch]; hpY = new float[ch]; env = new float[ch]; gate = new float[ch];
            java.util.Arrays.fill(gate, 1f);
            frame = 0;
            return in;
        }

        @Override
        public void queueInput(ByteBuffer input) {
            int ch = Math.max(1, inputAudioFormat.channelCount), sr = inputAudioFormat.sampleRate;
            int frames = input.remaining() / (2 * ch);
            if (frames <= 0) return;
            ByteBuffer out = replaceOutputBuffer(frames * 2 * ch).order(ByteOrder.LITTLE_ENDIAN);
            float hpA = (float) Math.exp(-2 * Math.PI * 120.0 / sr);
            float rel = (float) Math.exp(-1.0 / (0.06 * sr)), sm = (float) Math.exp(-1.0 / (0.01 * sr));
            for (int i = 0; i < frames; i++) {
                float dg = 1f;
                if (duck != null && duck.length > 0) {
                    long us = (frame + i) * 1_000_000L / sr;
                    for (long[] d : duck) if (us >= d[0] && us < d[1]) { dg = duckGain; break; }
                }
                for (int c = 0; c < ch; c++) {
                    float x = input.getShort(input.position() + (i * ch + c) * 2) / 32768f;
                    if (denoise) {
                        float y = hpA * (hpY[c] + x - hpX[c]);   // 한 칸 높은 소리만 통과
                        hpX[c] = x; hpY[c] = y;
                        float ax = Math.abs(y);
                        env[c] = Math.max(ax, env[c] * rel);
                        float tg = env[c] < 0.012f ? 0.25f : 1f;
                        gate[c] = tg + (gate[c] - tg) * sm;
                        x = y * gate[c];
                    }
                    x *= dg;
                    int v = Math.round(x * 32768f);
                    out.putShort((short) Math.max(-32768, Math.min(32767, v)));
                }
            }
            frame += frames;
            input.position(input.limit());
            out.flip();
        }
    }

    // ───────────── 거꾸로: 장면 뽑기 ─────────────
    /** a~b(ms) 를 n 장 간격으로 뽑아 거꾸로 순서의 jpg 목록으로. 긴 쪽 maxLong 아래. */
    static List<File> reverseFrames(Context ctx, Uri u, long aMs, long bMs, int n, int srcW, int srcH, File dir, String tag) throws Exception {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        List<File> out = new ArrayList<>();
        try {
            r.setDataSource(ctx, u);
            double k = Math.min(1.0, 1280.0 / Math.max(1, Math.max(srcW, srcH)));
            int w = Math.max(2, (int) Math.round(srcW * k)), h = Math.max(2, (int) Math.round(srcH * k));
            double stepMs = (bMs - aMs) / (double) n;
            for (int i = 0; i < n; i++) {
                long tUs = (long) ((bMs - (i + 0.5) * stepMs) * 1000);
                Bitmap bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, w, h);
                if (bm == null) bm = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, w, h);
                if (bm == null) throw new Exception("frame null");
                File f = new File(dir, "pickycut_rev_" + tag + "_" + i + ".jpg");
                try (OutputStream os = new FileOutputStream(f)) { bm.compress(Bitmap.CompressFormat.JPEG, 90, os); }
                bm.recycle();
                out.add(f);
            }
            return out;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    // ───────────── 사람만 남기기 (폰 안 ML Kit 사람 가르기) ─────────────
    /** mode: blur(배경 흐리게) / dark(배경 어둡게). src 는 지우지 않고 새 그림을 돌려 준다. */
    static Bitmap keepPerson(Bitmap src, String mode) throws Exception {
        int W = src.getWidth(), H = src.getHeight();
        double k = Math.min(1.0, 640.0 / Math.max(W, H));
        Bitmap small = k < 1 ? Bitmap.createScaledBitmap(src, Math.max(2, (int) (W * k)), Math.max(2, (int) (H * k)), true) : src;
        float[] conf;
        int mw, mh;
        com.google.mlkit.vision.segmentation.Segmenter seg = null;
        try {
            com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions opt =
                    new com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions.Builder()
                            .setDetectorMode(com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions.SINGLE_IMAGE_MODE).build();
            seg = com.google.mlkit.vision.segmentation.Segmentation.getClient(opt);
            com.google.mlkit.vision.segmentation.SegmentationMask mk = com.google.android.gms.tasks.Tasks.await(
                    seg.process(com.google.mlkit.vision.common.InputImage.fromBitmap(small, 0)), 40, TimeUnit.SECONDS);
            mw = mk.getWidth(); mh = mk.getHeight();
            ByteBuffer bb = mk.getBuffer();
            bb.rewind();
            conf = new float[mw * mh];
            for (int i = 0; i < conf.length && bb.remaining() >= 4; i++) conf[i] = bb.getFloat();
        } finally {
            if (seg != null) try { seg.close(); } catch (Exception ignored) { }
            if (small != src) small.recycle();
        }
        Bitmap bgBm;
        if ("dark".equals(mode)) {
            bgBm = null;
        } else {
            Bitmap tiny = Bitmap.createScaledBitmap(src, Math.max(2, W / 12), Math.max(2, H / 12), true);
            bgBm = Bitmap.createScaledBitmap(tiny, W, H, true);
            tiny.recycle();
        }
        int[] px = new int[W * H], bp = bgBm == null ? null : new int[W * H];
        src.getPixels(px, 0, W, 0, 0, W, H);
        if (bgBm != null) { bgBm.getPixels(bp, 0, W, 0, 0, W, H); bgBm.recycle(); }
        for (int y = 0; y < H; y++) {
            int my = Math.min(mh - 1, y * mh / H);
            for (int x = 0; x < W; x++) {
                float c = conf[my * mw + Math.min(mw - 1, x * mw / W)];
                float a = (c - 0.3f) / 0.4f;
                a = a < 0 ? 0 : a > 1 ? 1 : a;
                a = a * a * (3 - 2 * a);
                int p = px[y * W + x];
                int q;
                if (bp != null) q = bp[y * W + x];
                else q = Color.rgb((int) (Color.red(p) * 0.3f), (int) (Color.green(p) * 0.3f), (int) (Color.blue(p) * 0.3f));
                int rr = (int) (Color.red(p) * a + Color.red(q) * (1 - a));
                int gg = (int) (Color.green(p) * a + Color.green(q) * (1 - a));
                int bl = (int) (Color.blue(p) * a + Color.blue(q) * (1 - a));
                px[y * W + x] = Color.rgb(rr, gg, bl);
            }
        }
        Bitmap res = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        res.setPixels(px, 0, W, 0, 0, W, H);
        return res;
    }
}
