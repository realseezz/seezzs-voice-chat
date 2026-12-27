package realseezz.seezzvc.client.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class VoiceConfig {
	private static final Logger LOGGER = LoggerFactory.getLogger("seezz-voice-chat");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public static final int DEFAULT_PORT = 24455;
	public static final float FIXED_MAX_DISTANCE = 24.0f;

	public String inputDevice = "";
	public String outputDevice = "";
	public float inputGain = 1.0f;
	public float outputVolume = 1.0f;
	public boolean spatialAudio = true;
	public boolean pushToTalk = true;
	public float noiseGateThreshold = 0.015f;
	public String roomCode = "";
	public String roomName = "";
	public String lastJoinedRoomCode = "";
	public boolean muted = false;
	public boolean deafened = false;
	public int listenPort = DEFAULT_PORT;
	public boolean useUpnp = true;
	public boolean includeVpnInterfaces = false;
	public String customStunServer = "";
	public Set<String> savedPeerCodes = new HashSet<>();
	public Map<String, Float> peerVolumes = new HashMap<>();
	public Set<String> mutedPeers = new HashSet<>();

	private static Path configPath;
	private static VoiceConfig instance;

	public static VoiceConfig get() {
		if (instance == null) {
			instance = new VoiceConfig();
		}
		return instance;
	}

	public static void init(Path configDir) {
		configPath = configDir.resolve("seezz-voice-chat.json");
		load();
	}

	public static void load() {
		if (configPath == null || !Files.exists(configPath)) {
			instance = new VoiceConfig();
			save();
			return;
		}
		try {
			String json = Files.readString(configPath, StandardCharsets.UTF_8);
			VoiceConfig loaded = GSON.fromJson(json, VoiceConfig.class);
			instance = loaded != null ? loaded : new VoiceConfig();
			instance.sanitize();
		} catch (Exception e) {
			LOGGER.warn("Failed to load voice chat config, using defaults: {}", e.getMessage());
			instance = new VoiceConfig();
		}
	}

	public static void save() {
		if (configPath == null) {
			return;
		}
		try {
			Files.createDirectories(configPath.getParent());
			VoiceConfig cfg = get();
			cfg.sanitize();
			Files.writeString(configPath, GSON.toJson(cfg), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LOGGER.warn("Failed to save voice chat config: {}", e.getMessage());
		}
	}

	public void sanitize() {
		if (inputDevice == null) inputDevice = "";
		if (outputDevice == null) outputDevice = "";
		if (roomCode == null) roomCode = "";
		if (roomName == null) roomName = "";
		if (lastJoinedRoomCode == null) lastJoinedRoomCode = "";
		if (customStunServer == null) customStunServer = "";
		if (savedPeerCodes == null) savedPeerCodes = new HashSet<>();
		if (peerVolumes == null) peerVolumes = new HashMap<>();
		if (mutedPeers == null) mutedPeers = new HashSet<>();
		inputGain = clamp(inputGain, 0.0f, 2.5f);
		outputVolume = clamp(outputVolume, 0.0f, 2.0f);
		noiseGateThreshold = clamp(noiseGateThreshold, 0.002f, 0.15f);
		if (listenPort <= 0 || listenPort > 65535) listenPort = DEFAULT_PORT;
	}

	public void addSavedPeerCode(String code) {
		if (code == null || code.isBlank()) return;
		if (savedPeerCodes == null) savedPeerCodes = new HashSet<>();
		savedPeerCodes.add(code.trim().toUpperCase());
	}

	public void clearSavedPeerCodes() {
		if (savedPeerCodes != null) {
			savedPeerCodes.clear();
		}
	}

	public float getPeerVolume(String key) {
		if (key == null) return 1.0f;
		Float v = peerVolumes.get(key);
		return v == null ? 1.0f : clamp(v, 0.0f, 2.0f);
	}

	public void setPeerVolume(String key, float volume) {
		if (key == null) return;
		peerVolumes.put(key, clamp(volume, 0.0f, 2.0f));
	}

	public boolean isPeerMuted(String key) {
		return key != null && mutedPeers.contains(key);
	}

	public void togglePeerMuted(String key) {
		if (key == null) return;
		if (!mutedPeers.remove(key)) {
			mutedPeers.add(key);
		}
	}

	private static float clamp(float v, float min, float max) {
		return Math.max(min, Math.min(max, v));
	}
}
