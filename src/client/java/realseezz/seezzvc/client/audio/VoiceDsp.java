package realseezz.seezzvc.client.audio;

/**
 * Lightweight voice DSP pipeline:
 * - High-pass filter (~80 Hz) removes DC offset and desk/wind rumble.
 * - Soft noise gate with smooth envelope and hangover avoids clipped syllables.
 * - Soft limiter prevents harsh digital clipping.
 */
public final class VoiceDsp {
	private float hpPrevIn = 0.0f;
	private float hpPrevOut = 0.0f;
	private float gateGain = 0.0f;
	private int hangoverFrames = 0;
	private static final int HANGOVER_COUNT = 12; // ~240 ms @ 20 ms frames

	private volatile float lastRms = 0.0f;

	/**
	 * Processes a 20 ms frame in place.
	 *
	 * @param samples     PCM frame buffer
	 * @param count       number of valid samples
	 * @param inputGain   linear gain multiplier
	 * @param threshold   noise gate RMS threshold (0..1)
	 * @param forceOpen   true when Push-to-Talk is held (skips gating out voice while still filtering)
	 * @return true if frame carries active voice worth transmitting
	 */
	public boolean processCapture(short[] samples, int count, float inputGain, float threshold, boolean forceOpen) {
		// Single-pole high-pass coeff for ~80 Hz @ 24 kHz
		final float hpCoeff = 0.979f;
		double sumSq = 0.0;

		for (int i = 0; i < count; i++) {
			float x = samples[i] / 32768.0f;
			float y = hpCoeff * (hpPrevOut + x - hpPrevIn);
			hpPrevIn = x;
			hpPrevOut = y;

			y *= inputGain;
			sumSq += y * y;
			samples[i] = toShortSoftLimit(y);
		}

		float rms = (float) Math.sqrt(sumSq / Math.max(1, count));
		lastRms = rms;

		boolean above = rms >= threshold;
		if (above || forceOpen) {
			hangoverFrames = HANGOVER_COUNT;
		} else if (hangoverFrames > 0) {
			hangoverFrames--;
		}

		boolean open = forceOpen || hangoverFrames > 0;
		float targetGain = open ? 1.0f : 0.0f;

		// Smooth per-sample envelope to avoid clicks/pops
		float step = open ? 0.02f : 0.004f;
		for (int i = 0; i < count; i++) {
			if (gateGain < targetGain) {
				gateGain = Math.min(targetGain, gateGain + step);
			} else if (gateGain > targetGain) {
				gateGain = Math.max(targetGain, gateGain - step);
			}
			samples[i] = (short) (samples[i] * gateGain);
		}

		return open || gateGain > 0.01f;
	}

	public float getLastRms() {
		return lastRms;
	}

	public void reset() {
		hpPrevIn = 0.0f;
		hpPrevOut = 0.0f;
		gateGain = 0.0f;
		hangoverFrames = 0;
		lastRms = 0.0f;
	}

	public static short toShortSoftLimit(float x) {
		// Fast soft clipper beyond ±0.85
		float abs = Math.abs(x);
		if (abs > 0.85f) {
			float sign = x < 0 ? -1.0f : 1.0f;
			float excess = abs - 0.85f;
			x = sign * (0.85f + 0.15f * (float) Math.tanh(excess / 0.15f));
		}
		int v = Math.round(x * 32767.0f);
		if (v > 32767) return 32767;
		if (v < -32768) return -32768;
		return (short) v;
	}
}
