package realseezz.seezzvc.client.net;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Enumeration;

/**
 * Minimal RFC 5389 STUN client that discovers the external mapped IPv4:port
 * directly on the active UDP voice socket (essential for UDP hole punching).
 */
public final class StunClient {
	private static final Logger LOGGER = LoggerFactory.getLogger("seezz-voice-chat");
	private static final int MAGIC_COOKIE = 0x2112A442;
	private static final short BINDING_REQUEST = 0x0001;
	private static final short BINDING_SUCCESS = 0x0101;
	private static final int ATTR_MAPPED_ADDRESS = 0x0001;
	private static final int ATTR_XOR_MAPPED_ADDRESS = 0x0020;

	private static final String[][] STUN_SERVERS = {
		{"stun.l.google.com", "19302"},
		{"stun1.l.google.com", "19302"},
		{"stun.cloudflare.com", "3478"},
		{"stun.stunprotocol.org", "3478"}
	};

	private static final SecureRandom RANDOM = new SecureRandom();

	private StunClient() {}

	/**
	 * Queries public STUN servers using the provided UDP socket.
	 * Temporarily sets a short SO_TIMEOUT and restores the previous timeout.
	 */
	public static InetSocketAddress discoverExternalAddress(DatagramSocket socket) {
		int prevTimeout = 0;
		try {
			prevTimeout = socket.getSoTimeout();
			socket.setSoTimeout(1200);
		} catch (Exception ignored) {
		}

		try {
			byte[] txId = new byte[12];
			byte[] req = new byte[20];
			byte[] resp = new byte[512];

			for (String[] server : STUN_SERVERS) {
				try {
					InetAddress addr = InetAddress.getByName(server[0]);
					int port = Integer.parseInt(server[1]);

					RANDOM.nextBytes(txId);
					ByteBuffer buf = ByteBuffer.wrap(req);
					buf.putShort(BINDING_REQUEST);
					buf.putShort((short) 0);
					buf.putInt(MAGIC_COOKIE);
					buf.put(txId);

					DatagramPacket sendPkt = new DatagramPacket(req, req.length, addr, port);
					socket.send(sendPkt);

					long deadline = System.currentTimeMillis() + 1200;
					while (System.currentTimeMillis() < deadline) {
						DatagramPacket recvPkt = new DatagramPacket(resp, resp.length);
						socket.receive(recvPkt);
						InetSocketAddress mapped = parseBindingResponse(resp, recvPkt.getLength(), txId);
						if (mapped != null) {
							return mapped;
						}
					}
				} catch (SocketTimeoutException ignored) {
				} catch (Exception e) {
					LOGGER.debug("STUN server {}:{} failed: {}", server[0], server[1], e.getMessage());
				}
			}
			return null;
		} finally {
			try {
				socket.setSoTimeout(prevTimeout);
			} catch (Exception ignored) {
			}
		}
	}

	private static InetSocketAddress parseBindingResponse(byte[] data, int length, byte[] expectedTxId) {
		if (length < 20) return null;
		ByteBuffer buf = ByteBuffer.wrap(data, 0, length);
		short type = buf.getShort();
		short msgLen = buf.getShort();
		int cookie = buf.getInt();
		byte[] txId = new byte[12];
		buf.get(txId);

		if (type != BINDING_SUCCESS || cookie != MAGIC_COOKIE || !Arrays.equals(txId, expectedTxId)) {
			return null;
		}

		int end = Math.min(length, 20 + (msgLen & 0xFFFF));
		InetSocketAddress fallbackMapped = null;

		while (buf.position() + 4 <= end) {
			int attrType = buf.getShort() & 0xFFFF;
			int attrLen = buf.getShort() & 0xFFFF;
			int attrStart = buf.position();
			if (attrStart + attrLen > end) break;

			if (attrType == ATTR_XOR_MAPPED_ADDRESS && attrLen >= 8) {
				buf.get(); // reserved
				int family = buf.get() & 0xFF;
				int xorPort = buf.getShort() & 0xFFFF;
				if (family == 0x01) { // IPv4
					int port = xorPort ^ (MAGIC_COOKIE >>> 16);
					int xorIp = buf.getInt();
					int ip = xorIp ^ MAGIC_COOKIE;
					byte[] ipBytes = {
						(byte) ((ip >>> 24) & 0xFF),
						(byte) ((ip >>> 16) & 0xFF),
						(byte) ((ip >>> 8) & 0xFF),
						(byte) (ip & 0xFF)
					};
					try {
						return new InetSocketAddress(InetAddress.getByAddress(ipBytes), port);
					} catch (Exception ignored) {
					}
				}
			} else if (attrType == ATTR_MAPPED_ADDRESS && attrLen >= 8) {
				buf.get(); // reserved
				int family = buf.get() & 0xFF;
				int port = buf.getShort() & 0xFFFF;
				if (family == 0x01) {
					byte[] ipBytes = new byte[4];
					buf.get(ipBytes);
					try {
						fallbackMapped = new InetSocketAddress(InetAddress.getByAddress(ipBytes), port);
					} catch (Exception ignored) {
					}
				}
			}

			int padded = (attrLen + 3) & ~3;
			buf.position(Math.min(end, attrStart + padded));
		}

		return fallbackMapped;
	}

	/**
	 * Finds the best local private IPv4 address for same-LAN direct connections.
	 */
	public static byte[] getLocalIpv4() {
		try {
			Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
			while (ifaces.hasMoreElements()) {
				NetworkInterface iface = ifaces.nextElement();
				if (iface.isLoopback() || !iface.isUp() || iface.isVirtual()) continue;
				Enumeration<InetAddress> addrs = iface.getInetAddresses();
				while (addrs.hasMoreElements()) {
					InetAddress addr = addrs.nextElement();
					if (addr instanceof Inet4Address ipv4 && ipv4.isSiteLocalAddress()) {
						return ipv4.getAddress();
					}
				}
			}
		} catch (Exception ignored) {
		}
		return new byte[]{127, 0, 0, 1};
	}
}
