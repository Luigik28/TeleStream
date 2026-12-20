package org.telegram.tv.webapp;

import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.view.Surface;

import org.telegram.messenger.AndroidUtilities;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.function.Consumer;

/**
 * Is the device's video decoder working? Asked when the page's player reports a decode error,
 * which can be the stream (one match, maybe briefly) or the decoder itself. On the Sharp, after
 * days on, the hardware decoder stopped starting at all ("MI_VIDEO_Start Failed" in the log)
 * until the TV was restarted.
 *
 * Starts the H.264 decoder Android picks for the streams' format, on its own, with a valid
 * frame generated here (grey, 1280x720 like the streams). Only an error of the decoder itself,
 * twice in a row, counts as broken: anything else (busy, no frame in time) is unsure, and
 * the device isn't blamed.
 */
final class DecoderCheck {

    enum Result { WORKS, FAILED, UNSURE }

    /** The page's decoder is released a few seconds after its error: don't race it. */
    static final long RELEASE_DELAY_MS = 3_500;

    private static final String TAG = "DecoderCheck";
    private static final String MIME = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int WIDTH = 1280, HEIGHT = 720;
    private static final long TIMEOUT_MS = 3_000;
    private static final long RETRY_AFTER_MS = 1_500;

    private DecoderCheck() {}

    /** Runs on a thread of its own; the result comes on the main thread. */
    static void run(Consumer<Result> onResult) {
        new Thread(() -> {
            Result result = once();
            if (result == Result.FAILED) {
                SystemClock.sleep(RETRY_AFTER_MS);
                result = once();
            }
            Result last = result;
            android.util.Log.d(TAG, "result: " + last);
            AndroidUtilities.runOnUIThread(() -> onResult.accept(last));
        }, "DecoderCheck").start();
    }

    private static Result once() {
        MediaCodec codec = null;
        SurfaceTexture texture = null;
        Surface surface = null;
        String name = "?";
        try {
            codec = MediaCodec.createDecoderByType(MIME);
            name = codec.getName();
            MediaFormat format = MediaFormat.createVideoFormat(MIME, WIDTH, HEIGHT);
            format.setByteBuffer("csd-0", ByteBuffer.wrap(H264.sps()));
            format.setByteBuffer("csd-1", ByteBuffer.wrap(H264.pps()));
            // Frames to a surface, as in the WebView: TV decoders may not support buffers
            texture = new SurfaceTexture(0);
            texture.setDefaultBufferSize(WIDTH, HEIGHT);
            surface = new Surface(texture);
            codec.configure(format, surface, null, 0);
            codec.start();

            byte[] frame = H264.idrFrame();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean frameIn = false, endIn = false, formatSeen = false;
            long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
            while (SystemClock.elapsedRealtime() < deadline) {
                if (!endIn) {
                    int in = codec.dequeueInputBuffer(10_000);
                    if (in >= 0) {
                        ByteBuffer buffer = codec.getInputBuffer(in);
                        if (!frameIn && buffer != null && buffer.capacity() >= frame.length) {
                            buffer.clear();
                            buffer.put(frame);
                            codec.queueInputBuffer(in, 0, frame.length, 0, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                            frameIn = true;
                        } else {
                            // after the frame: end of stream, so the decoder hands it out
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            endIn = true;
                        }
                    }
                }
                int out = codec.dequeueOutputBuffer(info, 10_000);
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    formatSeen = true;
                } else if (out >= 0) {
                    boolean end = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    codec.releaseOutputBuffer(out, false);
                    if (!end || info.size > 0) {
                        android.util.Log.d(TAG, name + ": frame decoded");
                        return Result.WORKS;
                    }
                    android.util.Log.d(TAG, name + ": end of stream without a frame, format seen: " + formatSeen);
                    return formatSeen ? Result.WORKS : Result.UNSURE;
                }
            }
            android.util.Log.d(TAG, name + ": no frame in " + TIMEOUT_MS + " ms, format seen: " + formatSeen);
            return formatSeen ? Result.WORKS : Result.UNSURE;
        } catch (MediaCodec.CodecException e) {
            int code = e.getErrorCode();
            // Another app has the decoder (or took it back): busy, not broken
            boolean busy = code == MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE
                || code == MediaCodec.CodecException.ERROR_RECLAIMED;
            android.util.Log.w(TAG, name + ": codec error " + code + " (" + e.getDiagnosticInfo()
                + ") transient=" + e.isTransient() + " busy=" + busy);
            return busy || e.isTransient() ? Result.UNSURE : Result.FAILED;
        } catch (IllegalStateException e) {
            android.util.Log.w(TAG, name + ": " + e);
            return Result.FAILED;
        } catch (Exception e) {
            // no decoder for the type, format refused...: not the failure looked for
            android.util.Log.w(TAG, name + ": can't run the check: " + e);
            return Result.UNSURE;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            if (surface != null) surface.release();
            if (texture != null) texture.release();
        }
    }

    /**
     * A minimal H.264 stream like the matches' (Constrained Baseline, level 3.1, 1280x720):
     * the parameter sets and one IDR frame whose macroblocks are all DC-predicted with no
     * residual, so the picture is plain grey and the frame takes 1 byte per macroblock.
     */
    private static final class H264 {
        static byte[] sps() {
            Bits b = new Bits();
            b.u(8, 66);              // profile_idc: Baseline
            b.u(8, 0xC0);            // constraint_set0 and set1: Constrained Baseline
            b.u(8, 31);              // level_idc 3.1
            b.ue(0);                 // seq_parameter_set_id
            b.ue(0);                 // log2_max_frame_num_minus4
            b.ue(0);                 // pic_order_cnt_type
            b.ue(0);                 // log2_max_pic_order_cnt_lsb_minus4
            b.ue(1);                 // max_num_ref_frames
            b.u(1, 0);               // gaps_in_frame_num_value_allowed_flag
            b.ue(WIDTH / 16 - 1);    // pic_width_in_mbs_minus1
            b.ue(HEIGHT / 16 - 1);   // pic_height_in_map_units_minus1
            b.u(1, 1);               // frame_mbs_only_flag
            b.u(1, 1);               // direct_8x8_inference_flag
            b.u(1, 0);               // frame_cropping_flag
            b.u(1, 0);               // vui_parameters_present_flag
            return nal(0x67, b);     // nal_ref_idc 3, type 7 (SPS)
        }

        static byte[] pps() {
            Bits b = new Bits();
            b.ue(0);                 // pic_parameter_set_id
            b.ue(0);                 // seq_parameter_set_id
            b.u(1, 0);               // entropy_coding_mode_flag: CAVLC
            b.u(1, 0);               // bottom_field_pic_order_in_frame_present_flag
            b.ue(0);                 // num_slice_groups_minus1
            b.ue(0);                 // num_ref_idx_l0_default_active_minus1
            b.ue(0);                 // num_ref_idx_l1_default_active_minus1
            b.u(1, 0);               // weighted_pred_flag
            b.u(2, 0);               // weighted_bipred_idc
            b.se(0);                 // pic_init_qp_minus26
            b.se(0);                 // pic_init_qs_minus26
            b.se(0);                 // chroma_qp_index_offset
            b.u(1, 0);               // deblocking_filter_control_present_flag
            b.u(1, 0);               // constrained_intra_pred_flag
            b.u(1, 0);               // redundant_pic_cnt_present_flag
            return nal(0x68, b);     // nal_ref_idc 3, type 8 (PPS)
        }

        static byte[] idrFrame() {
            Bits b = new Bits();
            b.ue(0);                 // first_mb_in_slice
            b.ue(7);                 // slice_type: I, every slice of the picture
            b.ue(0);                 // pic_parameter_set_id
            b.u(4, 0);               // frame_num
            b.ue(0);                 // idr_pic_id
            b.u(4, 0);               // pic_order_cnt_lsb
            b.u(1, 0);               // no_output_of_prior_pics_flag
            b.u(1, 0);               // long_term_reference_flag
            b.se(0);                 // slice_qp_delta
            int macroblocks = (WIDTH / 16) * (HEIGHT / 16);
            for (int i = 0; i < macroblocks; i++) {
                b.ue(3);             // mb_type I_16x16_2_0_0: DC prediction, no coded blocks
                b.ue(0);             // intra_chroma_pred_mode: DC
                b.se(0);             // mb_qp_delta
                b.u(1, 1);           // coeff_token of the luma DC block (nC 0): no coefficients
            }
            return nal(0x65, b);     // nal_ref_idc 3, type 5 (IDR slice)
        }

        /** Start code, header and payload, with the emulation prevention bytes. */
        private static byte[] nal(int header, Bits b) {
            byte[] rbsp = b.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(rbsp.length + 16);
            out.write(0);
            out.write(0);
            out.write(0);
            out.write(1);
            out.write(header);
            int zeros = 0;
            for (byte x : rbsp) {
                int v = x & 0xFF;
                if (zeros >= 2 && v <= 3) {
                    out.write(3);
                    zeros = 0;
                }
                out.write(v);
                zeros = v == 0 ? zeros + 1 : 0;
            }
            return out.toByteArray();
        }
    }

    /** Bit writer with the Exp-Golomb codes of H.264. */
    private static final class Bits {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private int current, count;

        void u(int bits, int value) {
            for (int i = bits - 1; i >= 0; i--) bit((value >> i) & 1);
        }

        void ue(int value) {
            int v = value + 1;
            int length = 32 - Integer.numberOfLeadingZeros(v);
            u(length - 1, 0);
            u(length, v);
        }

        void se(int value) {
            ue(value <= 0 ? -2 * value : 2 * value - 1);
        }

        private void bit(int b) {
            current = (current << 1) | b;
            if (++count == 8) {
                out.write(current);
                current = 0;
                count = 0;
            }
        }

        /** With the RBSP trailing bits: a 1, then 0s to the byte boundary. */
        byte[] finish() {
            bit(1);
            while (count != 0) bit(0);
            return out.toByteArray();
        }
    }
}
