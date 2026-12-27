package realseezz.seezzvc.client.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Compact serverless room code encoding public IPv4:port, LAN IPv4, room token, and CRC-8.
 * Format: SVC-<Base32(14 bytes)>
 */
public final class RoomCode {
	private static final String PREFIX = "SVC-";
	private static final byte VERSION = 1;
	private static final char[] BASE32 = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();

	public record Decoded(InetSocketAddress publicAddr, InetSocketAddress lanAddr, short token) {}

	private RoomCode() {}

	public static String encode(InetSocketAddress publicAddr, byte[] lanIp, short token) {
		byte[] pubIp = publicAddr.getAddress().getAddress();
		if (pubIp.length != 4) {
			throw new IllegalArgumentException("Only IPv4 addresses are supported");
		}
		byte[] lan = (lanIp != null && lanIp.length == 4) ? lanIp : pubIp;
		int port = publicAddr.getPort() & 0xFFFF;

		byte[] payload = new byte[14];
		ByteBuffer buf = ByteBuffer.wrap(payload);
		buf.put(VERSION);
		buf.put(pubIp);
		buf.putShort((short) port);
		buf.put(lan);
		buf.putShort(token);
		payload[13] = crc8(payload, 13);

		return PREFIX + toBase32(payload);
	}

	public static Decoded decode(String raw) {
		if (raw == null) return null;
		String cleaned = raw.trim().toUpperCase().replace("-", "").replace(" ", "");
		if (cleaned.startsWith("SVC")) {
			cleaned = cleaned.substring(3);
		}
		byte[] bytes = fromBase32(cleaned);
		if (bytes == null || bytes.length < 14) return null;
		if (bytes[0] != VERSION) return null;
		if (crc8(bytes, 13) != bytes[13]) return null;

		try {
			byte[] pubIp = Arrays.copyOfRange(bytes, 1, 5);
			int port = ((bytes[5] & 0xFF) << 8) | (bytes[6] & 0xFF);
			byte[] lanIp = Arrays.copyOfRange(bytes, 7, 11);
			short token = (short) (((bytes[11] & 0xFF) << 8) | (bytes[12] & 0xFF));
			if (port <= 0 || port > 65535) return null;

			InetSocketAddress pub = new InetSocketAddress(InetAddress.getByAddress(pubIp), port);
			InetSocketAddress lan = new InetSocketAddress(InetAddress.getByAddress(lanIp), port);
			return new Decoded(pub, lan, token);
		} catch (Exception e) {
			return null;
		}
	}

	private static byte crc8(byte[] data, int len) {
		int crc = 0;
		for (int i = 0; i < len; i++) {
			crc ^= (data[i] & 0xFF);
			for (int b = 0; b < 8; b++) {
				if ((crc & 0x80) != 0) {
					crc = ((crc << 1) ^ 0x07) & 0xFF;
				} else {
					crc = (crc << 1) & 0xFF;
				}
			}
		}
		return (byte) crc;
	}

	private static String toBase32(byte[] data) {
		StringBuilder sb = new StringBuilder((data.length * 8 + 4) / 5);
		int buffer = 0;
		int bitsLeft = 0;
		for (byte b : data) {
			buffer = (buffer << 8) | (b & 0xFF);
			bitsLeft += 8;
			while (bitsLeft >= 5) {
				bitsLeft -= 5;
				sb.append(BASE32[(buffer >>> bitsLeft) & 0x1F]);
			}
		}
		if (bitsLeft > 0) {
			sb.append(BASE32[(buffer << (5 - bitsLeft)) & 0x1F]);
		}
		return sb.toString();
	}

	private static byte[] fromBase32(String s) {
		int buffer = 0;
		int bitsLeft = 0;
		byte[] out = new byte[(s.length() * 5) / 8];
		int outPos = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			int val = -1;
			for (int j = 0; j < BASE32.length; j++) {
				if (BASE32[j] == c) {
					val = j;
					break;
				}
			}
			if (val < 0) return null;
			buffer = (buffer << 5) | val;
			bitsLeft += 5;
			if (bitsLeft >= 8) {
				bitsLeft -= 8;
				if (outPos < out.length) {
					out[outPos++] = (byte) ((buffer >>> bitsLeft) & 0xFF);
				}
			}
		}
		return Arrays.copyOf(out, outPos);
	}
}
