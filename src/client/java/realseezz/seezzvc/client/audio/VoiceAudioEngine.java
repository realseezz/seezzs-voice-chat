package realseezz.seezzvc.client.audio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import realseezz.seezzvc.client.config.VoiceConfig;
import realseezz.seezzvc.client.net.PeerState;
import realseezz.seezzvc.client.net.VoiceNetwork;

import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;

/**
 * Dual-thread low-latency audio engine (20 ms frames @ 24 kHz).
 * Capture and playback never block the Minecraft client tick thread.
 */
public final class VoiceAudioEngine {
	private static final Logger LOGGER = LoggerFactory.getLogger("seezz-voice-chat");
	private static final int FRAME_SAMPLES = AudioDeviceManager.FRAME_SAMPLES;
	private static final int CAPTURE_BYTES = FRAME_SAMPLES * 2; // mono 16-bit
	private static final int PLAYBACK_BYTES = FRAME_SAMPLES * 4; // stereo 16-bit

	private final VoiceNetwork network;

	private volatile boolean running = false;
	private volatile boolean pttHeld = false;
	private volatile boolean selfSpeaking = false;
	private volatile float micLevel = 0.0f;
	private volatile String lastAudioError = "";

	// Listener pose updated on client tick (never blocks audio thread)
	private volatile boolean listenerValid = false;
	private volatile double listenerX;
	private volatile double listenerY;
	private volatile double listenerZ;
	private volatile float listenerYaw;
	private volatile float listenerPitch;
	private volatile float roomEnclosure = 0.0f; // 0 = open sky, 1 = cave/enclosed
	private volatile boolean soundPhysicsCompat = false;

	private volatile String activeInputDevice = "";
	private volatile String activeOutputDevice = "";
	private volatile boolean inputReloadRequested = false;
	private volatile boolean outputReloadRequested = false;

	private Thread captureThread;
	private Thread playbackThread;

	public VoiceAudioEngine(VoiceNetwork network) {
		this.network = network;
	}

	public void start() {
		if (running) return;
		running = true;
		activeInputDevice = VoiceConfig.get().inputDevice;
		activeOutputDevice = VoiceConfig.get().outputDevice;

		captureThread = new Thread(this::captureLoop, "SeezzVC-MicCapture");
		captureThread.setDaemon(true);
		captureThread.start();

		playbackThread = new Thread(this::playbackLoop, "SeezzVC-SpeakerOut");
		playbackThread.setDaemon(true);
		playbackThread.start();
	}

	public void stop() {
		running = false;
		if (captureThread != null) captureThread.interrupt();
		if (playbackThread != null) playbackThread.interrupt();
		selfSpeaking = false;
		micLevel = 0.0f;
	}

	public void requestDeviceReload() {
		inputReloadRequested = true;
		outputReloadRequested = true;
	}

	public void requestInputReload() {
		inputReloadRequested = true;
	}

	public void requestOutputReload() {
		outputReloadRequested = true;
	}

	public void setPttHeld(boolean held) {
		this.pttHeld = held;
	}

	public boolean isSelfSpeaking() {
		return selfSpeaking;
	}

	public float getMicLevel() {
		return micLevel;
	}

	public String getLastAudioError() {
		return lastAudioError;
	}

	public void setSoundPhysicsCompat(boolean enabled) {
		this.soundPhysicsCompat = enabled;
	}

	public boolean isSoundPhysicsCompat() {
		return soundPhysicsCompat;
	}

	public void setRoomEnclosure(float enclosure) {
		this.roomEnclosure = Math.max(0.0f, Math.min(1.0f, enclosure));
	}

	public void updateListener(boolean valid, double x, double y, double z, float yaw, float pitch) {
		this.listenerValid = valid;
		this.listenerX = x;
		this.listenerY = y;
		this.listenerZ = z;
		this.listenerYaw = yaw;
		this.listenerPitch = pitch;
	}

	private void captureLoop() {
		byte[] rawBytes = new byte[CAPTURE_BYTES];
		short[] pcm = new short[FRAME_SAMPLES];
		byte[] encoded = new byte[ImaAdpcmCodec.HEADER_BYTES + FRAME_SAMPLES / 2];
		VoiceDsp dsp = new VoiceDsp();
		ImaAdpcmCodec codec = new ImaAdpcmCodec();

		while (running) {
			TargetDataLine mic = null;
			try {
				VoiceConfig cfg = VoiceConfig.get();
				activeInputDevice = cfg.inputDevice;
				mic = AudioDeviceManager.openMicrophone(activeInputDevice);
				mic.open(AudioDeviceManager.CAPTURE_FORMAT, CAPTURE_BYTES * 4);
				mic.start();
				lastAudioError = "";
				dsp.reset();
				codec.resetEncoder();

				inputReloadRequested = false;
				while (running && !inputReloadRequested && activeInputDevice.equals(VoiceConfig.get().inputDevice)) {
					int read = readFully(mic, rawBytes, 0, CAPTURE_BYTES);
					if (read < CAPTURE_BYTES) {
						continue;
					}

					for (int i = 0; i < FRAME_SAMPLES; i++) {
						pcm[i] = (short) ((rawBytes[i * 2] & 0xFF) | (rawBytes[i * 2 + 1] << 8));
					}

					cfg = VoiceConfig.get();
					boolean canTransmit = !cfg.muted && !cfg.deafened;
					boolean pttActive = !cfg.pushToTalk || pttHeld;

					boolean voiced = dsp.processCapture(
						pcm,
						FRAME_SAMPLES,
						cfg.inputGain,
						cfg.noiseGateThreshold,
						cfg.pushToTalk && pttHeld
					);
					micLevel = dsp.getLastRms();

					boolean shouldSend = canTransmit && pttActive && voiced;
					selfSpeaking = shouldSend;

					if (shouldSend && network.isActive()) {
						int len = codec.encode(pcm, FRAME_SAMPLES, encoded);
						network.sendAudio(encoded, len);
					}
				}
			} catch (Exception e) {
				lastAudioError = "mic_error";
				LOGGER.warn("Microphone error: {}", e.getMessage());
				selfSpeaking = false;
				sleepQuiet(1000);
			} finally {
				selfSpeaking = false;
				if (mic != null) {
					try {
						mic.stop();
						mic.close();
					} catch (Exception ignored) {
					}
				}
			}
			inputReloadRequested = false;
		}
	}

	private void playbackLoop() {
		short[] peerPcm = new short[FRAME_SAMPLES];
		float[] mixLeft = new float[FRAME_SAMPLES];
		float[] mixRight = new float[FRAME_SAMPLES];
		byte[] outBytes = new byte[PLAYBACK_BYTES];

		// Light stereo feedback reverb buffers (used when Sound Physics Remastered is loaded)
		final int revLenL = 912;  // ~38 ms @ 24 kHz
		final int revLenR = 1248; // ~52 ms @ 24 kHz
		float[] revBufL = new float[revLenL];
		float[] revBufR = new float[revLenR];
		int revPosL = 0;
		int revPosR = 0;

		while (running) {
			SourceDataLine speaker = null;
			try {
				VoiceConfig cfg = VoiceConfig.get();
				activeOutputDevice = cfg.outputDevice;
				speaker = AudioDeviceManager.openSpeaker(activeOutputDevice);
				speaker.open(AudioDeviceManager.PLAYBACK_FORMAT, PLAYBACK_BYTES * 4);
				speaker.start();

				long nextFrameNs = System.nanoTime();
				final long framePeriodNs = 20_000_000L; // 20 ms

				outputReloadRequested = false;
				while (running && !outputReloadRequested && activeOutputDevice.equals(VoiceConfig.get().outputDevice)) {
					cfg = VoiceConfig.get();
					for (int i = 0; i < FRAME_SAMPLES; i++) {
						mixLeft[i] = 0.0f;
						mixRight[i] = 0.0f;
					}

					if (!cfg.deafened && listenerValid) {
						double yawRad = Math.toRadians(listenerYaw);
						// Minecraft yaw=0 faces +Z (South); right vector is (-cos(yaw), 0, -sin(yaw))
						double rightX = -Math.cos(yawRad);
						double rightZ = -Math.sin(yawRad);
						double fwdX = -Math.sin(yawRad);
						double fwdZ = Math.cos(yawRad);

						float maxDist = VoiceConfig.FIXED_MAX_DISTANCE;
						float masterVol = cfg.outputVolume;

						for (PeerState peer : network.getPeers()) {
							if (!peer.inWorld || cfg.isPeerMuted(peer.uuid.toString())) {
								continue;
							}

							double dx = peer.posX - listenerX;
							double dy = peer.posY - listenerY;
							double dz = peer.posZ - listenerZ;
							double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);

							if (dist >= maxDist) {
								continue;
							}

							if (!peer.popFrame(peerPcm)) {
								continue;
							}

							float normalized = (float) (1.0 - (dist / maxDist));
							float distGain = (float) Math.pow(normalized, 1.5);
							float totalGain = distGain * masterVol * cfg.getPeerVolume(peer.uuid.toString());

							float occ = soundPhysicsCompat ? peer.occlusion : 0.0f;
							if (occ > 0.01f) {
								totalGain *= (1.0f - occ * 0.45f);
							}

							float gainL = totalGain;
							float gainR = totalGain;

							if (cfg.spatialAudio && dist > 0.25) {
								double invDist = 1.0 / Math.sqrt(dx * dx + dz * dz + 0.0001);
								double nx = dx * invDist;
								double nz = dz * invDist;
								// -1 = full left, +1 = full right
								double pan = Math.max(-1.0, Math.min(1.0, nx * rightX + nz * rightZ));
								double angle = (pan + 1.0) * (Math.PI * 0.25); // 0..pi/2
								float eqL = (float) Math.cos(angle);
								float eqR = (float) Math.sin(angle);

								// Slight front/back depth cue
								double dotFwd = nx * fwdX + nz * fwdZ;
								float rearFactor = dotFwd < 0 ? (float) (1.0 + dotFwd * 0.18) : 1.0f;

								gainL = totalGain * eqL * rearFactor * 1.15f;
								gainR = totalGain * eqR * rearFactor * 1.15f;
							}

							// Single-pole low-pass muffling when occluded behind blocks
							float alpha = 1.0f - occ * 0.84f;
							float lp = peer.lpState;
							for (int i = 0; i < FRAME_SAMPLES; i++) {
								float sample = peerPcm[i] / 32768.0f;
								if (occ > 0.01f) {
									lp += alpha * (sample - lp);
									sample = lp;
								} else {
									lp = sample;
								}
								mixLeft[i] += sample * gainL;
								mixRight[i] += sample * gainR;
							}
							peer.lpState = lp;
						}
					}

					// Subtle cave/room reverb when Sound Physics Remastered is loaded
					float wet = soundPhysicsCompat ? roomEnclosure * 0.26f : 0.0f;
					for (int i = 0; i < FRAME_SAMPLES; i++) {
						float lVal = mixLeft[i];
						float rVal = mixRight[i];
						if (wet > 0.01f) {
							float dL = revBufL[revPosL];
							float dR = revBufR[revPosR];
							revBufL[revPosL] = lVal + dR * 0.42f;
							revBufR[revPosR] = rVal + dL * 0.42f;
							revPosL = (revPosL + 1) % revLenL;
							revPosR = (revPosR + 1) % revLenR;
							lVal += dL * wet;
							rVal += dR * wet;
						}
						short l = VoiceDsp.toShortSoftLimit(lVal);
						short r = VoiceDsp.toShortSoftLimit(rVal);
						int o = i * 4;
						outBytes[o] = (byte) (l & 0xFF);
						outBytes[o + 1] = (byte) ((l >> 8) & 0xFF);
						outBytes[o + 2] = (byte) (r & 0xFF);
						outBytes[o + 3] = (byte) ((r >> 8) & 0xFF);
					}

					speaker.write(outBytes, 0, PLAYBACK_BYTES);

					nextFrameNs += framePeriodNs;
					long sleepNs = nextFrameNs - System.nanoTime();
					if (sleepNs > 500_000L) {
						Thread.sleep(sleepNs / 1_000_000L, (int) (sleepNs % 1_000_000L));
					} else if (sleepNs < -framePeriodNs * 4) {
						// Fell behind; resync clock
						nextFrameNs = System.nanoTime();
					}
				}
			} catch (InterruptedException ignored) {
			} catch (Exception e) {
				lastAudioError = "speaker_error";
				LOGGER.warn("Speaker error: {}", e.getMessage());
				sleepQuiet(1000);
			} finally {
				if (speaker != null) {
					try {
						speaker.stop();
						speaker.close();
					} catch (Exception ignored) {
					}
				}
			}
			outputReloadRequested = false;
		}
	}

	private static int readFully(TargetDataLine line, byte[] buffer, int offset, int length) {
		int total = 0;
		while (total < length) {
			int n = line.read(buffer, offset + total, length - total);
			if (n <= 0) break;
			total += n;
		}
		return total;
	}

	private static void sleepQuiet(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException ignored) {
		}
	}
}
