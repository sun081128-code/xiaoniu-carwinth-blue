package com.example.carwithin;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

public final class Avc {
    private Avc() {}
    /** Android encoder output may be Annex-B or 4-byte length-prefixed AVC. Refuse unknown framing. */
    public static byte[] annexB(byte[] bytes) {
        if(bytes.length==0)return bytes;
        if(startLength(bytes,0)>0)return bytes.clone();
        ByteArrayOutputStream out=new ByteArrayOutputStream();int at=0;
        while(at<bytes.length) {
            if(bytes.length-at<4)throw new IllegalArgumentException("H.264 长度前缀不完整");
            long size=((bytes[at]&255L)<<24)|((bytes[at+1]&255L)<<16)|((bytes[at+2]&255L)<<8)|(bytes[at+3]&255L);
            at+=4;
            if(size<=0 || size>bytes.length-at)throw new IllegalArgumentException("未知 H.264 封装");
            out.write(new byte[]{0,0,0,1},0,4);out.write(bytes,at,(int)size);at+=(int)size;
        }
        return out.toByteArray();
    }
    public static byte[] bytes(ByteBuffer b) {ByteBuffer c=b.duplicate();byte[] out=new byte[c.remaining()];c.get(out);return out;}
    public static boolean hasNal(byte[] b,int type) {
        for(int i=0;i<b.length-3;i++) {
            int n=startLength(b,i);
            if(n>0 && i+n<b.length && (b[i+n]&31)==type)return true;
        }
        return false;
    }
    public static byte[] join(byte[] a,byte[] b) {
        byte[] c=new byte[a.length+b.length];System.arraycopy(a,0,c,0,a.length);System.arraycopy(b,0,c,a.length,b.length);return c;
    }
    public static byte[] parameterSet(byte[] data, int type) {
        for (int i = 0; i < data.length - 3; i++) {
            int prefix = startLength(data, i);
            if (prefix == 0 || i + prefix >= data.length || (data[i + prefix] & 31) != type) continue;
            int end = i + prefix + 1;
            while (end < data.length && startLength(data, end) == 0) end++;
            return java.util.Arrays.copyOfRange(data, i, end);
        }
        return null;
    }
    /** Ordered Annex-B NAL segments of one frame; offsets retain the original start code. */
    private static java.util.List<int[]> nalSegments(byte[] data) {
        java.util.List<int[]> segments = new java.util.ArrayList<>();
        if (data == null || data.length < 4) return segments;
        int first = -1;
        for (int i = 0; i < data.length - 3; i++) {
            if (startLength(data, i) > 0) { first = i; break; }
        }
        if (first != 0) return segments; // Fail closed on unknown leading framing.
        int at = 0;
        while (at < data.length - 3) {
            int prefix = startLength(data, at);
            if (prefix == 0) {
                at++;
                continue;
            }
            int payload = at + prefix;
            if (payload >= data.length) break;
            int next = payload + 1;
            while (next < data.length - 2 && startLength(data, next) == 0) next++;
            if (next >= data.length - 2) next = data.length;
            segments.add(new int[]{at, next, data[payload] & 31});
            at = next;
        }
        return segments;
    }

    private static byte[] segmentBytes(byte[] data, int[] segment) {
        return java.util.Arrays.copyOfRange(data, segment[0], segment[1]);
    }

    /**
     * Produces an Annex-B key access unit ordered SPS, PPS, then every other NAL in its
     * original order. Missing parameter sets are taken only from the matching SPS/PPS NALs
     * of the codec configuration (never by blindly prepending the whole csd). Parameter
     * sets already present in the frame are kept without duplication, including encoder
     * auto-inserted SPS/PPS. If no valid ordered frame can be built it is returned unchanged.
     */
    public static byte[] ensureParameterSets(byte[] frame, byte[] csd) {
        if (frame == null) return null;
        java.util.List<int[]> segments = nalSegments(frame);
        if (segments.isEmpty()) return frame;
        int spsIndex = -1, ppsIndex = -1, firstPicture = -1;
        for (int i = 0; i < segments.size(); i++) {
            int type = segments.get(i)[2];
            if (type == 7 && spsIndex < 0) spsIndex = i;
            else if (type == 8 && ppsIndex < 0) ppsIndex = i;
            else if (type >= 1 && type <= 5 && firstPicture < 0) firstPicture = i;
        }
        // Already ordered and self-contained: keep the exact original bytes.
        if (spsIndex >= 0 && ppsIndex >= 0 && spsIndex < ppsIndex &&
            (firstPicture < 0 || ppsIndex < firstPicture)) {
            return frame;
        }
        byte[] sps = spsIndex >= 0 ? segmentBytes(frame, segments.get(spsIndex))
            : (csd != null ? parameterSet(csd, 7) : null);
        byte[] pps = ppsIndex >= 0 ? segmentBytes(frame, segments.get(ppsIndex))
            : (csd != null ? parameterSet(csd, 8) : null);
        if (sps == null || pps == null) return frame;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(sps, 0, sps.length);
        out.write(pps, 0, pps.length);
        for (int[] segment : segments) {
            int type = segment[2];
            if (type == 7 || type == 8) continue;
            out.write(frame, segment[0], segment[1] - segment[0]);
        }
        return out.toByteArray();
    }
    static int startLength(byte[] b,int i) {
        if(i+2<b.length && b[i]==0 && b[i+1]==0) {
            if(b[i+2]==1)return 3;
            if(i+3<b.length && b[i+2]==0 && b[i+3]==1)return 4;
        }
        return 0;
    }
}
