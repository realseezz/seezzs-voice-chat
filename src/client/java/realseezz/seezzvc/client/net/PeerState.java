package realseezz.seezzvc.client.net;

import realseezz.seezzvc.client.audio.AudioDeviceManager;

import java.net.InetSocketAddress;
import java.util.UUID;

/**
 * Thread-safe state for a connected remote peer, including a tiny lock-free-friendly
 * ring jitter buffer for smooth 20 ms voice playback.
 */
public final class PeerState {
	private static final int JITTER_FRAMES = 8; // max 160 ms queued
	private static final int TARGET_PREBUFFER = 2; // 40 ms low-latency jitter cushion

	public final UUID uuid;
	public volatile String name;
	public volatile InetSocketAddress address;
	public volatile InetSocketAddress lanAddress;
	public volatile long lastSeenMs;
	public volatile long lastAudioMs;
	public volatile float lastLevel;

	// Updated on client tick thread, read on audio playback thread
	public volatile boolean inWorld;
	public volatile double posX;
	public volatile double posY;
	public volatile double posZ;
	public volatile float occlusion; // 0 = clear line of sight, 1 = muffled behind blocks

	// Per-peer low-pass filter state (audio thread only)
	public float lpState = 0.0f;

	// Jitter buffer of decoded 20 ms mono frames
	private final short[][] ring = new short[JITTER_FRAMES][AudioDeviceManager.FRAME_SAMPLES];
	private int readIdx = 0;
	private int writeIdx = 0;
	private int buffered = 0;
	private boolean buffering = true;

	public PeerState(UUID uuid, String name, InetSocketAddress address, InetSocketAddress lanAddress) {
		this.uuid = uuid;
		this.name = name != null ? name : uuid.toString().substring(0, 8);
		this.address = address;
		this.lanAddress = lanAddress;
		this.lastSeenMs = System.currentTimeMillis();
	}

	public synchronized void pushFrame(short[] pcm, int count) {
		if (buffered == JITTER_FRAMES) {
			// Drop oldest frame to keep latency low
			readIdx = (readIdx + 1) % JITTER_FRAMES;
			buffered--;
		}
		short[] slot = ring[writeIdx];
		int copy = Math.min(count, slot.length);
		System.arraycopy(pcm, 0, slot, 0, copy);
		for (int i = copy; i < slot.length; i++) {
			slot[i] = 0;
		}
		writeIdx = (writeIdx + 1) % JITTER_FRAMES;
		buffered++;

		double sumSq = 0.0;
		for (int i = 0; i < copy; i++) {
			double s = pcm[i] / 32768.0;
			sumSq += s * s;
		}
		float rms = (float) Math.sqrt(sumSq / Math.max(1, copy));
		lastLevel = Math.max(rms, lastLevel * 0.7f);
		lastAudioMs = System.currentTimeMillis();
	}

	public synchronized boolean popFrame(short[] out) {
		if (buffered == 0) {
			buffering = true;
			lastLevel *= 0.6f;
			return false;
		}
		if (buffering && buffered < TARGET_PREBUFFER) {
			return false;
		}
		buffering = false;
		System.arraycopy(ring[readIdx], 0, out, 0, out.length);
		readIdx = (readIdx + 1) % JITTER_FRAMES;
		buffered--;
		return true;
	}

	public boolean isSpeaking() {
		return System.currentTimeMillis() - lastAudioMs < 300;
	}
}
