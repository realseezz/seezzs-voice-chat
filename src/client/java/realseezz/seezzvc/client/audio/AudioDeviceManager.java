package realseezz.seezzvc.client.audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import java.util.ArrayList;
import java.util.List;

public final class AudioDeviceManager {
	public static final float SAMPLE_RATE = 24000.0f;
	public static final int FRAME_SAMPLES = 480; // 20 ms @ 24 kHz

	public static final AudioFormat CAPTURE_FORMAT =
		new AudioFormat(SAMPLE_RATE, 16, 1, true, false);

	public static final AudioFormat PLAYBACK_FORMAT =
		new AudioFormat(SAMPLE_RATE, 16, 2, true, false);

	private AudioDeviceManager() {}

	public static List<String> listInputDevices() {
		List<String> result = new ArrayList<>();
		DataLine.Info info = new DataLine.Info(TargetDataLine.class, CAPTURE_FORMAT);
		for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
			try {
				Mixer mixer = AudioSystem.getMixer(mixerInfo);
				if (mixer.isLineSupported(info)) {
					result.add(mixerInfo.getName());
				}
			} catch (Exception ignored) {
			}
		}
		return result;
	}

	public static List<String> listOutputDevices() {
		List<String> result = new ArrayList<>();
		DataLine.Info info = new DataLine.Info(SourceDataLine.class, PLAYBACK_FORMAT);
		for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
			try {
				Mixer mixer = AudioSystem.getMixer(mixerInfo);
				if (mixer.isLineSupported(info)) {
					result.add(mixerInfo.getName());
				}
			} catch (Exception ignored) {
			}
		}
		return result;
	}

	public static TargetDataLine openMicrophone(String preferredName) throws LineUnavailableException {
		DataLine.Info info = new DataLine.Info(TargetDataLine.class, CAPTURE_FORMAT);
		if (preferredName != null && !preferredName.isEmpty()) {
			for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
				if (mixerInfo.getName().equals(preferredName)) {
					Mixer mixer = AudioSystem.getMixer(mixerInfo);
					if (mixer.isLineSupported(info)) {
						return (TargetDataLine) mixer.getLine(info);
					}
				}
			}
		}
		return (TargetDataLine) AudioSystem.getLine(info);
	}

	public static SourceDataLine openSpeaker(String preferredName) throws LineUnavailableException {
		DataLine.Info info = new DataLine.Info(SourceDataLine.class, PLAYBACK_FORMAT);
		if (preferredName != null && !preferredName.isEmpty()) {
			for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
				if (mixerInfo.getName().equals(preferredName)) {
					Mixer mixer = AudioSystem.getMixer(mixerInfo);
					if (mixer.isLineSupported(info)) {
						return (SourceDataLine) mixer.getLine(info);
					}
				}
			}
		}
		return (SourceDataLine) AudioSystem.getLine(info);
	}
}
