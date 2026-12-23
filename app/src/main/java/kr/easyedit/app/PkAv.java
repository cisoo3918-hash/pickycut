package kr.easyedit.app;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * 12-11 소리 늦음 고침: 폰 AAC 굽개가 소리 맨 앞에 빈 소리 2048칸(앞 채움)을 붙이는데
 * 저장 묶개가 그걸 숨기는 표시를 안 남겨, 어느 재생기든 소리가 화면보다 2048칸 늦게 난다
 * (24000칸이면 0.085초, 44100칸이면 0.046초 — 폰에서 잰 값).
 * 다 구운 파일을 다시 묶으면서 소리 앞 조각 둘(1024칸 x 2)을 버리고 나머지 시각을 그만큼 당긴다.
 * 그림 조각은 손대지 않는다. 실패하면 원래 파일을 그대로 쓴다.
 */
final class PkAv {
    static final String TAG = "pickycut";
    static final int PRIME = 2048, FRAME = 1024;

    static File fixAudioDelay(File in) {
        File out = new File(in.getParentFile(), in.getName() + ".av.mp4");
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer mux = null;
        boolean ok = false;
        try {
            ex.setDataSource(in.getAbsolutePath());
            int n = ex.getTrackCount();
            int[] map = new int[n];
            boolean[] isAud = new boolean[n];
            long[] shift = new long[n];
            int[] drop = new int[n];
            int maxBuf = 4 << 20, rot = 0, aud = 0;
            mux = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            for (int i = 0; i < n; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null) { map[i] = -1; continue; }
                if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxBuf = Math.max(maxBuf, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
                if (mime.startsWith("video/") && f.containsKey(MediaFormat.KEY_ROTATION)) rot = f.getInteger(MediaFormat.KEY_ROTATION);
                if (MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime)) {
                    int sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    isAud[i] = true; drop[i] = PRIME / FRAME; shift[i] = Math.round(PRIME * 1e6 / sr); aud++;
                }
                map[i] = mux.addTrack(f);
                ex.selectTrack(i);
            }
            if (aud == 0) throw new IllegalStateException("no aac track, skip");
            if (rot != 0) mux.setOrientationHint(rot);
            mux.start();
            ByteBuffer buf = ByteBuffer.allocateDirect(maxBuf);
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            int[] seen = new int[n];
            long dropped = 0, written = 0;
            while (true) {
                int ti = ex.getSampleTrackIndex();
                if (ti < 0) break;
                buf.clear();
                int sz = ex.readSampleData(buf, 0);
                if (sz < 0) break;
                long pts = ex.getSampleTime();
                int fl = ex.getSampleFlags();
                if (map[ti] >= 0) {
                    if (isAud[ti] && seen[ti]++ < drop[ti]) { dropped++; ex.advance(); continue; }
                    if (isAud[ti]) pts = Math.max(0, pts - shift[ti]);
                    bi.set(0, sz, pts, (fl & MediaExtractor.SAMPLE_FLAG_SYNC) != 0 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                    mux.writeSampleData(map[ti], buf, bi);
                    written++;
                }
                ex.advance();
            }
            mux.stop();
            ok = true;
            Log.i(TAG, "av: dropped=" + dropped + " written=" + written + " rot=" + rot);
        } catch (Exception e) {
            Log.e(TAG, "av: fix fail, keep original", e);
        } finally {
            try { ex.release(); } catch (Exception ignored) { }
            if (mux != null) try { mux.release(); } catch (Exception ignored) { }
        }
        if (ok && out.length() > 0) { in.delete(); return out; }
        out.delete();
        return in;
    }
}
