package realseezz.seezzvc.client.net;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import realseezz.seezzvc.client.audio.ImaAdpcmCodec;
import realseezz.seezzvc.client.config.VoiceConfig;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Serverless P2P UDP voice networking with:
 * - Built-in STUN discovery (same socket as voice traffic for NAT traversal)
 * - Fixed port + UUID-derived token for more stable room codes
 * - Optional room name & SHA-256 password verification
 * - Automatic UDP hole punching, keepalives, and full-mesh peer gossip
 * - Same-LAN broadcast discovery beacons
 */
public final class VoiceNetwork {
	private static final Logger LOGGER = LoggerFactory.getLogger("seezz-voice-chat");

	private static final byte MAGIC_0 = 'S';
	private static final byte MAGIC_1 = 'V';
	private static final byte PKT_HELLO = 0x01;
	private static final byte PKT_WELCOME = 0x02;
	private static final byte PKT_KEEPALIVE = 0x03;
	private static final byte PKT_AUDIO = 0x04;
	private static final byte PKT_PEER_LIST = 0x05;
	private static final byte PKT_BYE = 0x06;
	private static final byte PKT_REJECT = 0x07;

	private static final long PEER_TIMEOUT_MS = 12_000L;
	private static final long CONNECT_TIMEOUT_MS = 14_000L;
	private static final long SEND_LOG_INTERVAL_MS = 5_000L;
	private static final long UPNP_RENEW_INTERVAL_MS = 45L * 60L * 1000L; // renew before 60-min lease expires

	private final Map<UUID, PeerState> peers = new ConcurrentHashMap<>();
	private final LanDiscovery lanDiscovery = new LanDiscovery();

	private volatile DatagramSocket socket;
	private volatile Thread recvThread;
	private volatile ScheduledExecutorService scheduler;
	private volatile UpnpMapper.Mapping upnpMapping;

	private volatile boolean active = false;
	private volatile boolean isHost = false;
	private volatile short roomToken = 0;
	private volatile String currentRoomCode = "";
	private volatile String joinerCode = "";
	private volatile String currentRoomName = "";
	private volatile boolean currentPasswordProtected = false;
	private volatile byte[] expectedPassHash = new byte[0];
	private volatile byte[] joinPassHash = new byte[0];
	private volatile String statusText = "idle";
	private volatile InetSocketAddress publicAddr;
	private volatile byte[] localLanIp = new byte[]{127, 0, 0, 1};
	private volatile boolean symmetricNat = false;
	private volatile boolean privateOrCgnat = false;
	private volatile boolean upnpMapped = false;
	private volatile long upnpLastRenewMs = 0L;
	private volatile long joinStartedMs = 0L;
	private volatile long lastSendErrorLogMs = 0L;

	private volatile UUID selfUuid = UUID.randomUUID();
	private volatile String selfName = "Player";
	private int audioSeq = 0;

	public void setIdentity(UUID uuid, String name) {
		if (uuid != null) this.selfUuid = uuid;
		if (name != null && !name.isEmpty()) this.selfName = name;
	}

	public LanDiscovery getLanDiscovery() {
		return lanDiscovery;
	}

	public boolean isActive() {
		return active;
	}

	/**
	 * True only when actually hosting or connected to at least one peer.
	 * Prevents showing the player list while still connecting or after a timeout.
	 */
	public boolean isInRoom() {
		if (!active) return false;
		if (isHost) {
			return statusText.startsWith("hosting");
		}
		return "connected".equals(statusText) || !peers.isEmpty();
	}

	public boolean isHost() {
		return isHost;
	}

	public String getRoomCode() {
		return currentRoomCode;
	}

	public String getJoinerCode() {
		return joinerCode;
	}

	public boolean hasJoinerCode() {
		return joinerCode != null && !joinerCode.isEmpty();
	}

	public String getRoomName() {
		return currentRoomName;
	}

	public boolean isPasswordProtected() {
		return currentPasswordProtected;
	}

	public String getStatusText() {
		return statusText;
	}

	public Collection<PeerState> getPeers() {
		return peers.values();
	}

	public PeerState getPeer(UUID uuid) {
		return uuid == null ? null : peers.get(uuid);
	}

	public int getPeerCount() {
		return peers.size();
	}

	public void hostRoomAsync(String roomName, String password) {
		disconnect();
		this.currentRoomCode = "";
		this.joinerCode = "";
		this.publicAddr = null;
		statusText = "stun";
		String safeName = (roomName == null || roomName.isBlank()) ? (selfName + "'s Room") : roomName.trim();
		String safePass = password == null ? "" : password;

		Thread t = new Thread(() -> {
			try {
				openSocket();
				this.roomToken = tokenFromUuid(selfUuid);
				this.isHost = true;
				this.currentRoomName = safeName;
				this.currentPasswordProtected = !safePass.isEmpty();
				this.expectedPassHash = this.currentPasswordProtected ? hashPassword(this.roomToken, safePass) : new byte[0];
				this.joinPassHash = new byte[0];

				this.localLanIp = StunClient.getLocalIpv4();
				String localIpStr = InetAddress.getByAddress(localLanIp).getHostAddress();
				int localPort = socket.getLocalPort();

				// Attempt automatic UPnP UDP port forwarding if enabled in config
				if (VoiceConfig.get().useUpnp) {
					this.upnpMapping = UpnpMapper.mapUdpPort(localPort, localIpStr);
					this.upnpMapped = this.upnpMapping != null;
					this.upnpLastRenewMs = this.upnpMapped ? System.currentTimeMillis() : 0L;
				} else {
					this.upnpMapping = null;
					this.upnpMapped = false;
					this.upnpLastRenewMs = 0L;
					LOGGER.info("UPnP: Disabled by user configuration.");
				}

				StunClient.NatInfo nat = StunClient.discoverNatInfo(socket);
				this.symmetricNat = nat != null && nat.symmetricNat();
				this.privateOrCgnat = nat != null && nat.privateOrCgnat();

				if (nat != null && nat.publicAddr() != null) {
					this.publicAddr = nat.publicAddr();
					this.currentRoomCode = RoomCode.encode(nat.publicAddr(), localLanIp, roomToken);
					if ((this.symmetricNat || this.privateOrCgnat) && !this.upnpMapped) {
						this.statusText = "hosting_symmetric";
					} else {
						this.statusText = "hosting";
					}
					LOGGER.info("Hosting voice room '{}' on local {}:{} | public {}:{} | upnp={} | symmetric={} | cgnat={}",
						safeName, localIpStr, localPort,
						nat.publicAddr().getAddress().getHostAddress(), nat.publicAddr().getPort(),
						this.upnpMapped, this.symmetricNat, this.privateOrCgnat);
				} else {
					InetSocketAddress lanFallback = new InetSocketAddress(InetAddress.getByAddress(localLanIp), localPort);
					this.publicAddr = lanFallback;
					this.currentRoomCode = RoomCode.encode(lanFallback, localLanIp, roomToken);
					this.statusText = "hosting_lan";
					LOGGER.warn("Hosting voice room '{}' in LAN-only mode on {}:{} (STUN failed, upnp={})",
						safeName, localIpStr, localPort, this.upnpMapped);
				}
				VoiceConfig.get().roomCode = this.currentRoomCode;
				VoiceConfig.get().roomName = safeName;
				VoiceConfig.save();
				startLoops();
				LanDiscovery.broadcastBeacon(currentRoomName, currentRoomCode, currentPasswordProtected, 1);
			} catch (Exception e) {
				LOGGER.warn("Failed to host voice room: {}", e.getMessage());
				statusText = "error";
				disconnect();
			}
		}, "SeezzVC-HostInit");
		t.setDaemon(true);
		t.start();
	}

	public void joinRoomAsync(String code, String password) {
		RoomCode.Decoded decoded = RoomCode.decode(code);
		if (decoded == null) {
			statusText = "invalid_code";
			return;
		}
		disconnect();
		statusText = "connecting";
		String safePass = password == null ? "" : password;

		Thread t = new Thread(() -> {
			try {
				openSocket();
				this.roomToken = decoded.token();
				this.isHost = false;
				this.currentRoomCode = code.trim().toUpperCase();
				this.currentRoomName = "";
				this.expectedPassHash = new byte[0];
				this.joinPassHash = safePass.isEmpty() ? new byte[0] : hashPassword(this.roomToken, safePass);
				this.currentPasswordProtected = !safePass.isEmpty();
				this.localLanIp = StunClient.getLocalIpv4();
				// Publish joiner NAT code immediately on the first STUN response instead of waiting for the 2nd check
				StunClient.NatInfo nat = StunClient.discoverNatInfo(socket, firstAddr -> {
					this.publicAddr = firstAddr;
					try {
						this.joinerCode = RoomCode.encode(firstAddr, this.localLanIp, this.roomToken);
					} catch (Exception ignored) {
					}
				});
				this.publicAddr = nat == null ? null : nat.publicAddr();
				this.symmetricNat = nat != null && nat.symmetricNat();
				this.privateOrCgnat = nat != null && nat.privateOrCgnat();
				this.upnpMapped = false;
				this.joinStartedMs = System.currentTimeMillis();

				if (this.publicAddr != null) {
					this.joinerCode = RoomCode.encode(this.publicAddr, this.localLanIp, this.roomToken);
				} else if (this.joinerCode.isEmpty()) {
					InetSocketAddress lanFallback = new InetSocketAddress(InetAddress.getByAddress(localLanIp), socket.getLocalPort());
					this.joinerCode = RoomCode.encode(lanFallback, this.localLanIp, this.roomToken);
				}

				LOGGER.info("Joining voice room {} -> target public {} / lan {} (self symmetric={} cgnat={} joinerCode={})",
					this.currentRoomCode, decoded.publicAddr(), decoded.lanAddr(),
					this.symmetricNat, this.privateOrCgnat, this.joinerCode);

				VoiceConfig.get().roomCode = this.currentRoomCode;
				VoiceConfig.get().lastJoinedRoomCode = this.currentRoomCode;
				VoiceConfig.save();
				startLoops();

				byte[] hello = buildHelloPacket();
				// Short initial burst (3 probes) improves NAT hole-punching reliability on high-latency links
				for (int i = 0; i < 3 && active && peers.isEmpty(); i++) {
					sendRaw(hello, decoded.publicAddr());
					if (!decoded.lanAddr().equals(decoded.publicAddr())) {
						sendRaw(hello, decoded.lanAddr());
					}
					if (i < 2) {
						try {
							Thread.sleep(350L);
						} catch (InterruptedException ignored) {
							break;
						}
					}
				}
			} catch (Exception e) {
				LOGGER.warn("Failed to join voice room: {}", e.getMessage());
				statusText = "error";
				disconnect();
			}
		}, "SeezzVC-JoinInit");
		t.setDaemon(true);
		t.start();
	}

	/**
	 * Host-side bidirectional UDP hole punch: sends welcome probes directly to a
	 * joiner's code so the host's NAT opens an outbound path for the joiner.
	 * The code is persisted so returning friends auto-punch without re-entering it.
	 */
	public boolean punchPeerCode(String peerCode) {
		if (!active || !isHost) return false;
		RoomCode.Decoded decoded = RoomCode.decode(peerCode);
		if (decoded == null) {
			LOGGER.warn("Invalid peer hole-punch code: {}", peerCode);
			return false;
		}
		if (decoded.token() != this.roomToken) {
			LOGGER.warn("Peer code token mismatch (expected {}, got {}). Ask joiner to copy code while joining this room.",
				this.roomToken, decoded.token());
			return false;
		}
		String normalized = peerCode.trim().toUpperCase();
		VoiceConfig.get().addSavedPeerCode(normalized);
		VoiceConfig.save();

		LOGGER.info("Punching NAT hole for peer {} -> public {} / lan {}",
			normalized, decoded.publicAddr(), decoded.lanAddr());

		Thread punch = new Thread(() -> {
			byte[] welcome = buildWelcomePacket();
			for (int i = 0; i < 3 && active && isHost; i++) {
				sendRaw(welcome, decoded.publicAddr());
				if (!decoded.lanAddr().equals(decoded.publicAddr())) {
					sendRaw(welcome, decoded.lanAddr());
				}
				if (i < 2) {
					try {
						Thread.sleep(300L);
					} catch (InterruptedException ignored) {
						break;
					}
				}
			}
		}, "SeezzVC-NatPunch");
		punch.setDaemon(true);
		punch.start();
		return true;
	}

	private void openSocket() throws SocketException {
		int preferred = VoiceConfig.get().listenPort;
		if (preferred <= 0) preferred = VoiceConfig.DEFAULT_PORT;
		DatagramSocket s;
		try {
			s = new DatagramSocket(null);
			s.setReuseAddress(true);
			s.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{0, 0, 0, 0}), preferred));
		} catch (Exception busy) {
			try {
				s = new DatagramSocket(new InetSocketAddress(InetAddress.getByAddress(new byte[]{0, 0, 0, 0}), 0));
			} catch (Exception fallback) {
				s = new DatagramSocket();
			}
		}
		s.setReceiveBufferSize(128 * 1024);
		s.setSendBufferSize(128 * 1024);
		this.socket = s;
		this.active = true;
	}

	private void startLoops() {
		recvThread = new Thread(this::receiveLoop, "SeezzVC-NetRecv");
		recvThread.setDaemon(true);
		recvThread.start();

		scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread th = new Thread(r, "SeezzVC-Keepalive");
			th.setDaemon(true);
			return th;
		});
		scheduler.scheduleAtFixedRate(this::maintenanceTick, 1, 2, TimeUnit.SECONDS);
	}

	public void disconnect() {
		if (active && socket != null && !socket.isClosed()) {
			byte[] bye = buildSmallPacket(PKT_BYE);
			for (PeerState p : peers.values()) {
				sendRaw(bye, p.address);
			}
		}
		active = false;
		isHost = false;
		this.currentRoomCode = "";
		this.joinerCode = "";
		this.publicAddr = null;
		peers.clear();
		if (scheduler != null) {
			scheduler.shutdownNow();
			scheduler = null;
		}
		if (socket != null) {
			socket.close();
			socket = null;
		}
		UpnpMapper.Mapping mappingToClose = this.upnpMapping;
		this.upnpMapping = null;
		this.upnpMapped = false;
		if (mappingToClose != null) {
			Thread unmapThread = new Thread(() -> UpnpMapper.unmap(mappingToClose), "SeezzVC-UpnpUnmap");
			unmapThread.setDaemon(true);
			unmapThread.start();
		}
		if ("hosting".equals(statusText) || "hosting_lan".equals(statusText)
			|| "hosting_symmetric".equals(statusText)
			|| "connected".equals(statusText) || "connecting".equals(statusText)
			|| "timeout".equals(statusText) || "timeout_symmetric".equals(statusText)
			|| "stun".equals(statusText)) {
			statusText = "idle";
		}
	}

	public void sendAudio(byte[] adpcm, int length) {
		if (!active || socket == null || peers.isEmpty()) return;

		ByteBuffer buf = ByteBuffer.allocate(2 + 1 + 2 + 16 + 4 + 2 + length);
		buf.put(MAGIC_0).put(MAGIC_1);
		buf.put(PKT_AUDIO);
		buf.putShort(roomToken);
		buf.putLong(selfUuid.getMostSignificantBits());
		buf.putLong(selfUuid.getLeastSignificantBits());
		buf.putInt(audioSeq++);
		buf.putShort((short) length);
		buf.put(adpcm, 0, length);

		byte[] pkt = buf.array();
		for (PeerState p : peers.values()) {
			sendRaw(pkt, p.address);
		}
	}

	private void maintenanceTick() {
		if (!active) return;
		long now = System.currentTimeMillis();
		byte[] ka = buildSmallPacket(PKT_KEEPALIVE);

		peers.entrySet().removeIf(e -> now - e.getValue().lastSeenMs > PEER_TIMEOUT_MS);

		for (PeerState p : peers.values()) {
			sendRaw(ka, p.address);
		}

		if (isHost) {
			LanDiscovery.broadcastBeacon(currentRoomName, currentRoomCode, currentPasswordProtected, peers.size() + 1);
			if (peers.size() >= 2) {
				broadcastPeerList();
			}
			// Auto-punch saved peer codes so returning friends reconnect without re-entering codes
			java.util.Set<String> saved = VoiceConfig.get().savedPeerCodes;
			if (saved != null && !saved.isEmpty()) {
				byte[] kaPkt = buildWelcomePacket();
				for (String savedCode : saved) {
					RoomCode.Decoded decoded = RoomCode.decode(savedCode);
					if (decoded == null || decoded.token() != this.roomToken) continue;
					boolean alreadyConnected = false;
					for (PeerState p : peers.values()) {
						if (decoded.publicAddr().equals(p.address) || decoded.lanAddr().equals(p.address)) {
							alreadyConnected = true;
							break;
						}
					}
					if (!alreadyConnected) {
						sendRaw(kaPkt, decoded.publicAddr());
						if (!decoded.lanAddr().equals(decoded.publicAddr())) {
							sendRaw(kaPkt, decoded.lanAddr());
						}
					}
				}
			}
			// Periodically renew UPnP lease before it expires during long sessions
			UpnpMapper.Mapping existing = this.upnpMapping;
			if (existing != null && now - upnpLastRenewMs > UPNP_RENEW_INTERVAL_MS) {
				upnpLastRenewMs = now;
				Thread renew = new Thread(() -> {
					UpnpMapper.Mapping renewed = UpnpMapper.mapUdpPort(existing.port(), existing.localIp());
					if (renewed != null && active && isHost) {
						this.upnpMapping = renewed;
						this.upnpMapped = true;
					}
				}, "SeezzVC-UpnpRenew");
				renew.setDaemon(true);
				renew.start();
			}
		} else {
			if (!peers.isEmpty()) {
				statusText = "connected";
				joinStartedMs = now;
			} else if (!currentRoomCode.isEmpty() && !"wrong_password".equals(statusText)) {
				RoomCode.Decoded decoded = RoomCode.decode(currentRoomCode);
				if (decoded != null) {
					byte[] hello = buildHelloPacket();
					sendRaw(hello, decoded.publicAddr());
					if (!decoded.lanAddr().equals(decoded.publicAddr())) {
						sendRaw(hello, decoded.lanAddr());
					}
				}
				if (joinStartedMs > 0 && now - joinStartedMs > CONNECT_TIMEOUT_MS) {
					String nextStatus = (symmetricNat || privateOrCgnat) ? "timeout_symmetric" : "timeout";
					if (!nextStatus.equals(statusText)) {
						statusText = nextStatus;
						LOGGER.warn("Voice room connection timed out after {}s (status={}, target={}). Check host UPnP/firewall/CGNAT.",
							(now - joinStartedMs) / 1000, nextStatus,
							decoded == null ? "invalid" : decoded.publicAddr());
					}
				} else {
					statusText = "connecting";
				}
			}
		}
	}

	private void receiveLoop() {
		byte[] buf = new byte[2048];
		short[] pcmScratch = new short[512];
		DatagramPacket packet = new DatagramPacket(buf, buf.length);

		while (active && socket != null && !socket.isClosed()) {
			try {
				socket.receive(packet);
				int len = packet.getLength();
				if (len < 21 || buf[0] != MAGIC_0 || buf[1] != MAGIC_1) continue;

				ByteBuffer bb = ByteBuffer.wrap(buf, 2, len - 2);
				byte type = bb.get();
				short token = bb.getShort();
				if (token != roomToken) continue;

				UUID sender = new UUID(bb.getLong(), bb.getLong());
				if (sender.equals(selfUuid)) continue;

				InetSocketAddress from = new InetSocketAddress(packet.getAddress(), packet.getPort());

				switch (type) {
					case PKT_HELLO -> handleHello(sender, bb, from);
					case PKT_WELCOME -> handleWelcome(sender, bb, from);
					case PKT_KEEPALIVE -> touchPeer(sender, from);
					case PKT_AUDIO -> handleAudio(sender, bb, from, pcmScratch);
					case PKT_PEER_LIST -> handlePeerList(bb);
					case PKT_BYE -> peers.remove(sender);
					case PKT_REJECT -> handleReject();
					default -> {}
				}
			} catch (SocketException closed) {
				break;
			} catch (Exception e) {
				LOGGER.debug("Voice receive error: {}", e.getMessage());
			}
		}
	}

	private void handleHello(UUID sender, ByteBuffer bb, InetSocketAddress from) {
		String name = readString(bb);
		byte[] passHash = readBytes(bb);

		if (isHost && currentPasswordProtected) {
			if (!MessageDigest.isEqual(expectedPassHash, passHash)) {
				sendRaw(buildSmallPacket(PKT_REJECT), from);
				return;
			}
		}

		PeerState peer = peers.compute(sender, (id, existing) -> {
			if (existing == null) return new PeerState(id, name, from, null);
			existing.name = name;
			existing.address = from;
			existing.lastSeenMs = System.currentTimeMillis();
			return existing;
		});
		sendRaw(buildWelcomePacket(), peer.address);
		if (!isHost) statusText = "connected";
		if (isHost && peers.size() >= 2) {
			broadcastPeerList();
		}
	}

	private void handleWelcome(UUID sender, ByteBuffer bb, InetSocketAddress from) {
		String name = readString(bb);
		String rName = readString(bb);
		boolean locked = bb.hasRemaining() && bb.get() != 0;

		if (!rName.isEmpty()) {
			this.currentRoomName = rName;
			this.currentPasswordProtected = locked;
		}

		peers.compute(sender, (id, existing) -> {
			if (existing == null) return new PeerState(id, name, from, null);
			existing.name = name;
			existing.address = from;
			existing.lastSeenMs = System.currentTimeMillis();
			return existing;
		});
		if (!isHost) statusText = "connected";
	}

	private void handleReject() {
		statusText = "wrong_password";
		active = false;
		if (scheduler != null) {
			scheduler.shutdownNow();
			scheduler = null;
		}
		if (socket != null) {
			socket.close();
			socket = null;
		}
	}

	private void touchPeer(UUID sender, InetSocketAddress from) {
		PeerState p = peers.get(sender);
		if (p != null) {
			p.address = from;
			p.lastSeenMs = System.currentTimeMillis();
		}
	}

	private void handleAudio(UUID sender, ByteBuffer bb, InetSocketAddress from, short[] pcmScratch) {
		PeerState p = peers.get(sender);
		if (p == null) return;
		p.address = from;
		p.lastSeenMs = System.currentTimeMillis();

		if (bb.remaining() < 6) return;
		bb.getInt(); // seq
		int adpcmLen = bb.getShort() & 0xFFFF;
		if (adpcmLen <= 0 || adpcmLen > bb.remaining()) return;

		int offset = bb.arrayOffset() + bb.position();
		int samples = ImaAdpcmCodec.decode(bb.array(), offset, adpcmLen, pcmScratch);
		if (samples > 0) {
			p.pushFrame(pcmScratch, samples);
		}
	}

	private void handlePeerList(ByteBuffer bb) {
		if (!bb.hasRemaining()) return;
		int count = bb.get() & 0xFF;
		byte[] hello = buildHelloPacket();
		for (int i = 0; i < count && bb.remaining() >= 23; i++) {
			UUID id = new UUID(bb.getLong(), bb.getLong());
			byte[] ip = new byte[4];
			bb.get(ip);
			int port = bb.getShort() & 0xFFFF;
			String name = readString(bb);
			if (id.equals(selfUuid) || peers.containsKey(id) || port <= 0) continue;
			try {
				InetSocketAddress addr = new InetSocketAddress(InetAddress.getByAddress(ip), port);
				peers.put(id, new PeerState(id, name, addr, null));
				sendRaw(hello, addr);
			} catch (Exception ignored) {
			}
		}
	}

	private void broadcastPeerList() {
		Collection<PeerState> all = peers.values();
		int count = Math.min(all.size(), 32);
		ByteBuffer bb = ByteBuffer.allocate(2 + 1 + 2 + 16 + 1 + count * 64);
		bb.put(MAGIC_0).put(MAGIC_1);
		bb.put(PKT_PEER_LIST);
		bb.putShort(roomToken);
		bb.putLong(selfUuid.getMostSignificantBits());
		bb.putLong(selfUuid.getLeastSignificantBits());
		bb.put((byte) count);

		int written = 0;
		for (PeerState p : all) {
			if (written >= count) break;
			byte[] ip = p.address.getAddress().getAddress();
			if (ip.length != 4) continue;
			byte[] nameBytes = p.name.getBytes(StandardCharsets.UTF_8);
			int nLen = Math.min(nameBytes.length, 32);
			bb.putLong(p.uuid.getMostSignificantBits());
			bb.putLong(p.uuid.getLeastSignificantBits());
			bb.put(ip);
			bb.putShort((short) p.address.getPort());
			bb.put((byte) nLen);
			bb.put(nameBytes, 0, nLen);
			written++;
		}

		byte[] pkt = new byte[bb.position()];
		bb.flip();
		bb.get(pkt);
		for (PeerState p : all) {
			sendRaw(pkt, p.address);
		}
	}

	private byte[] buildHelloPacket() {
		byte[] nameBytes = trimUtf8(selfName, 32);
		byte[] hash = isHost ? expectedPassHash : joinPassHash;
		int hLen = hash == null ? 0 : Math.min(hash.length, 32);

		ByteBuffer bb = ByteBuffer.allocate(2 + 1 + 2 + 16 + 1 + nameBytes.length + 1 + hLen);
		bb.put(MAGIC_0).put(MAGIC_1);
		bb.put(PKT_HELLO);
		bb.putShort(roomToken);
		bb.putLong(selfUuid.getMostSignificantBits());
		bb.putLong(selfUuid.getLeastSignificantBits());
		bb.put((byte) nameBytes.length);
		bb.put(nameBytes);
		bb.put((byte) hLen);
		if (hLen > 0) bb.put(hash, 0, hLen);
		return bb.array();
	}

	private byte[] buildWelcomePacket() {
		byte[] nameBytes = trimUtf8(selfName, 32);
		byte[] rNameBytes = trimUtf8(currentRoomName, 40);

		ByteBuffer bb = ByteBuffer.allocate(2 + 1 + 2 + 16 + 1 + nameBytes.length + 1 + rNameBytes.length + 1);
		bb.put(MAGIC_0).put(MAGIC_1);
		bb.put(PKT_WELCOME);
		bb.putShort(roomToken);
		bb.putLong(selfUuid.getMostSignificantBits());
		bb.putLong(selfUuid.getLeastSignificantBits());
		bb.put((byte) nameBytes.length);
		bb.put(nameBytes);
		bb.put((byte) rNameBytes.length);
		bb.put(rNameBytes);
		bb.put((byte) (currentPasswordProtected ? 1 : 0));
		return bb.array();
	}

	private byte[] buildSmallPacket(byte type) {
		ByteBuffer bb = ByteBuffer.allocate(2 + 1 + 2 + 16);
		bb.put(MAGIC_0).put(MAGIC_1);
		bb.put(type);
		bb.putShort(roomToken);
		bb.putLong(selfUuid.getMostSignificantBits());
		bb.putLong(selfUuid.getLeastSignificantBits());
		return bb.array();
	}

	private static short tokenFromUuid(UUID uuid) {
		int mixed = (int) (uuid.getMostSignificantBits() ^ uuid.getLeastSignificantBits());
		short t = (short) ((mixed ^ (mixed >>> 16)) & 0x7FFF);
		return t == 0 ? 1 : t;
	}

	private static byte[] hashPassword(short token, String password) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			md.update((byte) ((token >>> 8) & 0xFF));
			md.update((byte) (token & 0xFF));
			md.update((byte) ':');
			md.update(password.getBytes(StandardCharsets.UTF_8));
			return md.digest();
		} catch (Exception e) {
			return password.getBytes(StandardCharsets.UTF_8);
		}
	}

	private static String readString(ByteBuffer bb) {
		if (!bb.hasRemaining()) return "";
		int nLen = bb.get() & 0xFF;
		if (nLen == 0 || nLen > bb.remaining()) return "";
		byte[] bytes = new byte[nLen];
		bb.get(bytes);
		return new String(bytes, StandardCharsets.UTF_8);
	}

	private static byte[] readBytes(ByteBuffer bb) {
		if (!bb.hasRemaining()) return new byte[0];
		int nLen = bb.get() & 0xFF;
		if (nLen == 0 || nLen > bb.remaining()) return new byte[0];
		byte[] bytes = new byte[nLen];
		bb.get(bytes);
		return bytes;
	}

	private static byte[] trimUtf8(String s, int maxBytes) {
		if (s == null) return new byte[0];
		byte[] raw = s.getBytes(StandardCharsets.UTF_8);
		if (raw.length <= maxBytes) return raw;
		byte[] cut = new byte[maxBytes];
		System.arraycopy(raw, 0, cut, 0, maxBytes);
		return cut;
	}

	private void sendRaw(byte[] data, InetSocketAddress target) {
		DatagramSocket s = socket;
		if (s == null || s.isClosed() || target == null) return;
		try {
			s.send(new DatagramPacket(data, data.length, target));
		} catch (Exception e) {
			long now = System.currentTimeMillis();
			if (now - lastSendErrorLogMs > SEND_LOG_INTERVAL_MS) {
				lastSendErrorLogMs = now;
				LOGGER.warn("UDP send to {} failed: {}", target, e.getMessage());
			}
		}
	}
}
