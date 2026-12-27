package realseezz.seezzvc.client.net;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight UDP broadcast discovery for hosts on the same LAN / Wi-Fi.
 * No external server required.
 */
public final class LanDiscovery {
	public static final int DISCOVERY_PORT = 49877;
	private static final byte[] MAGIC = {'S', 'V', 'L', 'D'};
	private static final long STALE_MS = 6500L;

	public static final class DiscoveredHost {
		public final String key;
		public volatile String name;
		public volatile String code;
		public volatile boolean passwordProtected;
		public volatile int peerCount;
		public volatile long lastSeenMs;

		DiscoveredHost(String key, String name, String code, boolean passwordProtected, int peerCount) {
			this.key = key;
			this.name = name;
			this.code = code;
			this.passwordProtected = passwordProtected;
			this.peerCount = peerCount;
			this.lastSeenMs = System.currentTimeMillis();
		}
	}

	private final Map<String, DiscoveredHost> hosts = new ConcurrentHashMap<>();
	private volatile boolean listening = false;
	private volatile DatagramSocket listenSocket;
	private volatile Thread listenThread;

	public synchronized void startListening() {
		if (listening) return;
		listening = true;
		listenThread = new Thread(this::listenLoop, "SeezzVC-LanScan");
		listenThread.setDaemon(true);
		listenThread.start();
	}

	public synchronized void stopListening() {
		listening = false;
		if (listenSocket != null) {
			listenSocket.close();
			listenSocket = null;
		}
	}

	public List<DiscoveredHost> getHosts() {
		long now = System.currentTimeMillis();
		hosts.entrySet().removeIf(e -> now - e.getValue().lastSeenMs > STALE_MS);
		return new ArrayList<>(hosts.values());
	}

	public static void broadcastBeacon(String name, String code, boolean passwordProtected, int peerCount) {
		if (code == null || code.isBlank()) return;
		byte[] nameBytes = trimUtf8(name == null || name.isBlank() ? "Room" : name, 40);
		byte[] codeBytes = trimUtf8(code, 48);

		ByteBuffer bb = ByteBuffer.allocate(MAGIC.length + 1 + 1 + 1 + nameBytes.length + 1 + codeBytes.length);
		bb.put(MAGIC);
		bb.put((byte) (passwordProtected ? 1 : 0));
		bb.put((byte) Math.min(255, Math.max(0, peerCount)));
		bb.put((byte) nameBytes.length);
		bb.put(nameBytes);
		bb.put((byte) codeBytes.length);
		bb.put(codeBytes);

		byte[] data = bb.array();
		try (DatagramSocket s = new DatagramSocket()) {
			s.setBroadcast(true);
			InetAddress bcast = InetAddress.getByName("255.255.255.255");
			s.send(new DatagramPacket(data, data.length, new InetSocketAddress(bcast, DISCOVERY_PORT)));
		} catch (Exception ignored) {
		}
	}

	private void listenLoop() {
		try {
			DatagramSocket s = new DatagramSocket(null);
			s.setReuseAddress(true);
			s.bind(new InetSocketAddress(DISCOVERY_PORT));
			s.setBroadcast(true);
			this.listenSocket = s;

			byte[] buf = new byte[512];
			DatagramPacket pkt = new DatagramPacket(buf, buf.length);

			while (listening && !s.isClosed()) {
				s.receive(pkt);
				int len = pkt.getLength();
				if (len < 8) continue;
				if (buf[0] != MAGIC[0] || buf[1] != MAGIC[1] || buf[2] != MAGIC[2] || buf[3] != MAGIC[3]) {
					continue;
				}
				ByteBuffer bb = ByteBuffer.wrap(buf, 4, len - 4);
				boolean locked = bb.get() != 0;
				int count = bb.get() & 0xFF;
				String name = readStr(bb);
				String code = readStr(bb);
				if (code.isBlank()) continue;

				String key = code.toUpperCase();
				hosts.compute(key, (k, existing) -> {
					if (existing == null) return new DiscoveredHost(k, name, code, locked, count);
					existing.name = name;
					existing.code = code;
					existing.passwordProtected = locked;
					existing.peerCount = count;
					existing.lastSeenMs = System.currentTimeMillis();
					return existing;
				});
			}
		} catch (SocketException ignored) {
		} catch (Exception ignored) {
		} finally {
			listening = false;
		}
	}

	private static String readStr(ByteBuffer bb) {
		if (!bb.hasRemaining()) return "";
		int n = bb.get() & 0xFF;
		if (n == 0 || n > bb.remaining()) return "";
		byte[] out = new byte[n];
		bb.get(out);
		return new String(out, StandardCharsets.UTF_8);
	}

	private static byte[] trimUtf8(String s, int maxBytes) {
		byte[] raw = s.getBytes(StandardCharsets.UTF_8);
		if (raw.length <= maxBytes) return raw;
		byte[] cut = new byte[maxBytes];
		System.arraycopy(raw, 0, cut, 0, maxBytes);
		return cut;
	}
}
