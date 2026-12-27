package realseezz.seezzvc.client.net;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import realseezz.seezzvc.client.config.VoiceConfig;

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
import java.util.Locale;

/**
 * Minimal RFC 5389 STUN client that discovers the external mapped IPv4:port
 * directly on the active UDP voice socket (essential for UDP hole punching)
 * and compares responses from multiple servers to detect Symmetric NAT.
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
		{"stun.cloudflare.com", "3478"},
		{"stun1.l.google.com", "19302"},
		{"stun2.l.google.com", "19302"},
		{"stun3.l.google.com", "19302"}
	};

	private static final SecureRandom RANDOM = new SecureRandom();

	public record NatInfo(InetSocketAddress publicAddr, boolean symmetricNat, boolean privateOrCgnat) {}

	private StunClient() {}

	/**
	 * Queries public STUN servers using the provided UDP socket.
	 * Temporarily sets a short SO_TIMEOUT and restores the previous timeout.
	 */
	public static InetSocketAddress discoverExternalAddress(DatagramSocket socket) {
		NatInfo info = discoverNatInfo(socket);
		return info == null ? null : info.publicAddr();
	}

	/**
	 * Queries up to two distinct STUN servers on the active UDP socket to determine
	 * the external mapped address and whether the NAT is symmetric (port-varying).
	 */
	public static NatInfo discoverNatInfo(DatagramSocket socket) {
		return discoverNatInfo(socket, null);
	}

	/**
	 * Queries up to two distinct STUN servers on the active UDP socket to determine
	 * the external mapped address and whether the NAT is symmetric (port-varying).
	 * Invokes {@code onFirstAddress} immediately when the first server replies so
	 * callers do not have to wait for the second server to expose a room/NAT code.
	 */
	public static NatInfo discoverNatInfo(DatagramSocket socket, java.util.function.Consumer<InetSocketAddress> onFirstAddress) {
		int prevTimeout = 0;
		try {
			prevTimeout = socket.getSoTimeout();
			socket.setSoTimeout(1800);
		} catch (Exception ignored) {
		}

		try {
			InetSocketAddress first = null;
			String firstHost = null;
			boolean symmetric = false;

			java.util.List<String[]> servers = new java.util.ArrayList<>();
			String custom = VoiceConfig.get().customStunServer;
			if (custom != null && !custom.isBlank()) {
				String trimmed = custom.trim();
				int colon = trimmed.lastIndexOf(':');
				if (colon > 0 && colon < trimmed.length() - 1) {
					servers.add(new String[]{trimmed.substring(0, colon).trim(), trimmed.substring(colon + 1).trim()});
				} else {
					servers.add(new String[]{trimmed, "3478"});
				}
			}
			for (String[] s : STUN_SERVERS) {
				servers.add(s);
			}

			for (String[] server : servers) {
				int port;
				try {
					port = Integer.parseInt(server[1]);
				} catch (NumberFormatException nfe) {
					LOGGER.warn("STUN: Invalid port for server {}:{}", server[0], server[1]);
					continue;
				}
				InetSocketAddress mapped = queryServer(socket, server[0], port);
				if (mapped == null) continue;

				if (first == null) {
					first = mapped;
					firstHost = server[0];
					LOGGER.info("STUN: External address via {}:{} -> {}:{}", server[0], server[1],
						mapped.getAddress().getHostAddress(), mapped.getPort());
					if (onFirstAddress != null) {
						try {
							onFirstAddress.accept(mapped);
						} catch (Exception ignored) {
						}
					}
				} else if (!server[0].equals(firstHost)) {
					if (mapped.getPort() != first.getPort() || !mapped.getAddress().equals(first.getAddress())) {
						symmetric = true;
						LOGGER.warn("STUN: Symmetric NAT detected! {} -> {}:{}, {} -> {}:{}",
							firstHost, first.getAddress().getHostAddress(), first.getPort(),
							server[0], mapped.getAddress().getHostAddress(), mapped.getPort());
					} else {
						LOGGER.info("STUN: Consistent mapping across {} and {} (cone NAT).", firstHost, server[0]);
					}
					break;
				}
			}

			if (first == null) {
				LOGGER.warn("STUN: All STUN servers failed to respond.");
				return null;
			}
			boolean priv = isPrivateOrCgnat(first.getAddress());
			if (priv) {
				LOGGER.warn("STUN: Discovered address {} is private/CGNAT (direct P2P unlikely).",
					first.getAddress().getHostAddress());
			}
			return new NatInfo(first, symmetric, priv);
		} finally {
			try {
				socket.setSoTimeout(prevTimeout);
			} catch (Exception ignored) {
			}
		}
	}

	private static InetAddress resolveIpv4(String host) throws java.net.UnknownHostException {
		InetAddress[] all = InetAddress.getAllByName(host);
		for (InetAddress a : all) {
			if (a instanceof Inet4Address) {
				return a;
			}
		}
		throw new java.net.UnknownHostException("No IPv4 address for " + host);
	}

	private static InetSocketAddress queryServer(DatagramSocket socket, String host, int port) {
		try {
			byte[] txId = new byte[12];
			byte[] req = new byte[20];
			byte[] resp = new byte[512];

			InetAddress addr = resolveIpv4(host);
			RANDOM.nextBytes(txId);
			ByteBuffer buf = ByteBuffer.wrap(req);
			buf.putShort(BINDING_REQUEST);
			buf.putShort((short) 0);
			buf.putInt(MAGIC_COOKIE);
			buf.put(txId);

			socket.send(new DatagramPacket(req, req.length, addr, port));

			long deadline = System.currentTimeMillis() + 1800;
			while (System.currentTimeMillis() < deadline) {
				DatagramPacket recvPkt = new DatagramPacket(resp, resp.length);
				socket.receive(recvPkt);
				InetSocketAddress mapped = parseBindingResponse(resp, recvPkt.getLength(), txId);
				if (mapped != null) {
					return mapped;
				}
			}
		} catch (SocketTimeoutException ignored) {
			LOGGER.warn("STUN server {}:{} timed out", host, port);
		} catch (Exception e) {
			LOGGER.warn("STUN server {}:{} failed: {}", host, port, e.getMessage());
		}
		return null;
	}

	private static boolean isPrivateOrCgnat(InetAddress addr) {
		byte[] b = addr.getAddress();
		if (b.length != 4) return false;
		int a = b[0] & 0xFF;
		int c = b[1] & 0xFF;
		// 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 100.64.0.0/10 (CGNAT)
		return a == 10
			|| (a == 172 && c >= 16 && c <= 31)
			|| (a == 192 && c == 168)
			|| (a == 100 && c >= 64 && c <= 127);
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
	 * When {@code includeVpnInterfaces} is enabled in config, virtual/VPN adapters
	 * (Tailscale, Radmin, ZeroTier, WireGuard, etc.) are preferred for virtual LAN play.
	 */
	public static byte[] getLocalIpv4() {
		boolean includeVpn = VoiceConfig.get().includeVpnInterfaces;
		byte[] physical = null;
		byte[] virtual = null;
		try {
			Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
			while (ifaces.hasMoreElements()) {
				NetworkInterface iface = ifaces.nextElement();
				if (iface.isLoopback() || !iface.isUp() || iface.isVirtual()) continue;
				String name = (iface.getName() + " " + iface.getDisplayName()).toLowerCase(Locale.ROOT);
				boolean virtualOrVpn = name.contains("vbox") || name.contains("vmware") || name.contains("vmnet")
					|| name.contains("docker") || name.contains("wsl") || name.contains("hyper-v")
					|| name.contains("vethernet") || name.contains("tun") || name.contains("tap")
					|| name.contains("wireguard") || name.contains("wg") || name.contains("tailscale")
					|| name.contains("zerotier") || name.contains("radmin") || name.contains("hamachi")
					|| name.contains("bluetooth");
				Enumeration<InetAddress> addrs = iface.getInetAddresses();
				while (addrs.hasMoreElements()) {
					InetAddress addr = addrs.nextElement();
					if (addr instanceof Inet4Address ipv4 && (ipv4.isSiteLocalAddress() || (includeVpn && isCgnatRange(ipv4)))) {
						if (!virtualOrVpn && physical == null) {
							physical = ipv4.getAddress();
						} else if (virtualOrVpn && virtual == null) {
							virtual = ipv4.getAddress();
						}
					}
				}
			}
		} catch (Exception ignored) {
		}
		if (includeVpn && virtual != null) return virtual;
		if (physical != null) return physical;
		if (virtual != null) return virtual;
		return new byte[]{127, 0, 0, 1};
	}

	private static boolean isCgnatRange(Inet4Address addr) {
		byte[] b = addr.getAddress();
		int a = b[0] & 0xFF;
		int c = b[1] & 0xFF;
		return a == 100 && c >= 64 && c <= 127;
	}
}
