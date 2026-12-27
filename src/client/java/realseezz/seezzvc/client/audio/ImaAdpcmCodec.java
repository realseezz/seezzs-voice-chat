package realseezz.seezzvc.client.audio;

/**
 * Stateless-per-packet IMA-ADPCM codec.
 * Each encoded frame embeds its predictor and step index (3 bytes header),
 * so packet loss never desynchronizes subsequent frames.
 *
 * For 480 samples (20 ms @ 24 kHz): 3 + 240 = 243 bytes per packet.
 */
public final class ImaAdpcmCodec {
	private static final int[] STEP_TABLE = {
		7, 8, 9, 10, 11, 12, 13, 14,
		16, 17, 19, 21, 23, 25, 28, 31,
		34, 37, 41, 45, 50, 55, 60, 66,
		73, 80, 88, 97, 107, 118, 130, 143,
		157, 173, 190, 209, 230, 253, 279, 307,
		337, 371, 408, 449, 494, 544, 598, 658,
		724, 796, 876, 963, 1060, 1166, 1282, 1411,
		1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024,
		3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484,
		7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
		15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794,
		32767
	};

	private static final int[] INDEX_TABLE = {
		-1, -1, -1, -1, 2, 4, 6, 8,
		-1, -1, -1, -1, 2, 4, 6, 8
	};

	public static final int HEADER_BYTES = 3;

	private int encPredictor;
	private int encStepIndex;

	public void resetEncoder() {
		encPredictor = 0;
		encStepIndex = 0;
	}

	/**
	 * Encodes {@code sampleCount} (even) 16-bit PCM samples into {@code out}.
	 * Returns bytes written: {@code HEADER_BYTES + sampleCount / 2}.
	 */
	public int encode(short[] pcm, int sampleCount, byte[] out) {
		int predictor = encPredictor;
		int index = encStepIndex;

		out[0] = (byte) (predictor & 0xFF);
		out[1] = (byte) ((predictor >> 8) & 0xFF);
		out[2] = (byte) (index & 0x7F);

		int outPos = HEADER_BYTES;
		int packed = 0;
		boolean highNibble = false;

		for (int i = 0; i < sampleCount; i++) {
			int step = STEP_TABLE[index];
			int diff = pcm[i] - predictor;
			int nibble = 0;
			if (diff < 0) {
				nibble = 8;
				diff = -diff;
			}

			int delta = step >> 3;
			if (diff >= step) {
				nibble |= 4;
				diff -= step;
				delta += step;
			}
			if (diff >= (step >> 1)) {
				nibble |= 2;
				diff -= (step >> 1);
				delta += (step >> 1);
			}
			if (diff >= (step >> 2)) {
				nibble |= 1;
				delta += (step >> 2);
			}

			if ((nibble & 8) != 0) {
				predictor -= delta;
			} else {
				predictor += delta;
			}
			predictor = clamp16(predictor);

			index += INDEX_TABLE[nibble];
			if (index < 0) index = 0;
			else if (index > 88) index = 88;

			if (!highNibble) {
				packed = nibble & 0x0F;
				highNibble = true;
			} else {
				out[outPos++] = (byte) (packed | ((nibble & 0x0F) << 4));
				highNibble = false;
			}
		}

		encPredictor = predictor;
		encStepIndex = index;
		return outPos;
	}

	/**
	 * Decodes an ADPCM frame produced by {@link #encode} into {@code outPcm}.
	 * Returns number of decoded samples.
	 */
	public static int decode(byte[] data, int offset, int length, short[] outPcm) {
		if (length < HEADER_BYTES) {
			return 0;
		}
		int predictor = (short) ((data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8));
		int index = data[offset + 2] & 0x7F;
		if (index > 88) index = 88;

		int outPos = 0;
		int end = offset + length;
		for (int i = offset + HEADER_BYTES; i < end && outPos + 1 < outPcm.length; i++) {
			int b = data[i] & 0xFF;

			int n1 = b & 0x0F;
			int step = STEP_TABLE[index];
			predictor = stepDecode(predictor, step, n1);
			index = clampIndex(index + INDEX_TABLE[n1]);
			outPcm[outPos++] = (short) predictor;

			int n2 = (b >> 4) & 0x0F;
			step = STEP_TABLE[index];
			predictor = stepDecode(predictor, step, n2);
			index = clampIndex(index + INDEX_TABLE[n2]);
			outPcm[outPos++] = (short) predictor;
		}
		return outPos;
	}

	private static int stepDecode(int predictor, int step, int nibble) {
		int delta = step >> 3;
		if ((nibble & 4) != 0) delta += step;
		if ((nibble & 2) != 0) delta += step >> 1;
		if ((nibble & 1) != 0) delta += step >> 2;
		if ((nibble & 8) != 0) predictor -= delta;
		else predictor += delta;
		return clamp16(predictor);
	}

	private static int clamp16(int v) {
		if (v > 32767) return 32767;
		if (v < -32768) return -32768;
		return v;
	}

	private static int clampIndex(int i) {
		if (i < 0) return 0;
		if (i > 88) return 88;
		return i;
	}
}
