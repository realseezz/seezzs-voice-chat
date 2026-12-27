package realseezz.seezzvc.client.net;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight zero-dependency UPnP IGD port mapper for UDP voice hosting.
 * Automatically discovers the local router via SSDP and requests a temporary
 * UDP port mapping so remote peers can reach the host behind standard NAT.
 */
public final class UpnpMapper {
	private static final Logger LOGGER = LoggerFactory.getLogger("seezz-voice-chat");

	private static final String SSDP_ADDR = "239.255.255.250";
	private static final int SSDP_PORT = 1900;
	private static final int SSDP_TIMEOUT_MS = 1800;

	private static final String[] SERVICE_TYPES = {
		"urn:schemas-upnp-org:service:WANIPConnection:2",
		"urn:schemas-upnp-org:service:WANIPConnection:1",
		"urn:schemas-upnp-org:service:WANPPPConnection:1"
	};

	private static final Pattern LOCATION_PATTERN = Pattern.compile("(?im)^LOCATION\\s*:\\s*(\\S+)\\s*$");
	private static final Pattern SERVICE_PATTERN = Pattern.compile(
		"(?is)<service>.*?<serviceType>\\s*(urn:schemas-upnp-org:service:(?:WANIPConnection:[12]|WANPPPConnection:1))\\s*</serviceType>.*?<controlURL>\\s*([^<]+?)\\s*</controlURL>.*?</service>"
	);

	private static final HttpClient HTTP = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(2))
		.build();

	public record Mapping(String controlUrl, String serviceType, int port, String localIp) {}

	private UpnpMapper() {}

	/**
	 * Attempts to open the given UDP port on the local router via UPnP IGD.
	 * Returns a {@link Mapping} if successful (for cleanup on disconnect), or null otherwise.
	 */
	public static Mapping mapUdpPort(int port, String localIp) {
		if (port <= 0 || port > 65535 || localIp == null || localIp.isBlank() || localIp.startsWith("127.")) {
			return null;
		}
		try {
			String location = discoverGatewayLocation();
			if (location == null) {
				LOGGER.info("UPnP: Router/gateway not found on local network (UPnP may be disabled).");
				return null;
			}

			String descXml = fetchUrl(location);
			if (descXml == null) {
				LOGGER.info("UPnP: Failed to read gateway descriptor from {}", location);
				return null;
			}

			Matcher m = SERVICE_PATTERN.matcher(descXml);
			if (!m.find()) {
				LOGGER.info("UPnP: Gateway does not expose WANIPConnection/WANPPPConnection service.");
				return null;
			}

			String serviceType = m.group(1).trim();
			String rawControl = m.group(2).trim();
			String controlUrl = URI.create(location).resolve(rawControl).toString();

			String body = "<?xml version=\"1.0\"?>"
				+ "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
				+ "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
				+ "<s:Body>"
				+ "<u:AddPortMapping xmlns:u=\"" + serviceType + "\">"
				+ "<NewRemoteHost></NewRemoteHost>"
				+ "<NewExternalPort>" + port + "</NewExternalPort>"
				+ "<NewProtocol>UDP</NewProtocol>"
				+ "<NewInternalPort>" + port + "</NewInternalPort>"
				+ "<NewInternalClient>" + localIp + "</NewInternalClient>"
				+ "<NewEnabled>1</NewEnabled>"
				+ "<NewPortMappingDescription>seezz-voice-chat</NewPortMappingDescription>"
				+ "<NewLeaseDuration>3600</NewLeaseDuration>"
				+ "</u:AddPortMapping>"
				+ "</s:Body></s:Envelope>";

			HttpResponse<String> resp = sendSoap(controlUrl, serviceType, "AddPortMapping", body);
			if (resp != null && resp.statusCode() >= 200 && resp.statusCode() < 300) {
				LOGGER.info("UPnP: Opened UDP port {} -> {}:{} via {}", port, localIp, port, controlUrl);
				return new Mapping(controlUrl, serviceType, port, localIp);
			}

			LOGGER.info("UPnP: AddPortMapping rejected (status={})", resp == null ? "no response" : resp.statusCode());
		} catch (Exception e) {
			LOGGER.info("UPnP: Port mapping failed: {}", e.getMessage());
		}
		return null;
	}

	/**
	 * Best-effort removal of a previously created UPnP UDP port mapping.
	 */
	public static void unmap(Mapping mapping) {
		if (mapping == null) return;
		try {
			String body = "<?xml version=\"1.0\"?>"
				+ "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
				+ "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
				+ "<s:Body>"
				+ "<u:DeletePortMapping xmlns:u=\"" + mapping.serviceType() + "\">"
				+ "<NewRemoteHost></NewRemoteHost>"
				+ "<NewExternalPort>" + mapping.port() + "</NewExternalPort>"
				+ "<NewProtocol>UDP</NewProtocol>"
				+ "</u:DeletePortMapping>"
				+ "</s:Body></s:Envelope>";

			HttpResponse<String> resp = sendSoap(mapping.controlUrl(), mapping.serviceType(), "DeletePortMapping", body);
			if (resp != null && resp.statusCode() >= 200 && resp.statusCode() < 300) {
				LOGGER.info("UPnP: Closed UDP port {}", mapping.port());
			}
		} catch (Exception e) {
			LOGGER.debug("UPnP: DeletePortMapping failed: {}", e.getMessage());
		}
	}

	private static String discoverGatewayLocation() {
		try (DatagramSocket socket = new DatagramSocket()) {
			socket.setSoTimeout(600);
			InetAddress group = InetAddress.getByName(SSDP_ADDR);
			InetSocketAddress target = new InetSocketAddress(group, SSDP_PORT);

			byte[] recvBuf = new byte[2048];
			for (String st : SERVICE_TYPES) {
				String search = "M-SEARCH * HTTP/1.1\r\n"
					+ "HOST: 239.255.255.250:1900\r\n"
					+ "MAN: \"ssdp:discover\"\r\n"
					+ "MX: 2\r\n"
					+ "ST: " + st + "\r\n"
					+ "\r\n";
				byte[] data = search.getBytes(StandardCharsets.US_ASCII);
				socket.send(new DatagramPacket(data, data.length, target));

				long deadline = System.currentTimeMillis() + SSDP_TIMEOUT_MS;
				while (System.currentTimeMillis() < deadline) {
					try {
						DatagramPacket pkt = new DatagramPacket(recvBuf, recvBuf.length);
						socket.receive(pkt);
						String text = new String(recvBuf, 0, pkt.getLength(), StandardCharsets.US_ASCII);
						Matcher m = LOCATION_PATTERN.matcher(text);
						if (m.find()) {
							return m.group(1).trim();
						}
					} catch (SocketTimeoutException ignored) {
					}
				}
			}
		} catch (Exception e) {
			LOGGER.debug("UPnP SSDP discovery failed: {}", e.getMessage());
		}
		return null;
	}

	private static String fetchUrl(String url) {
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(2))
				.GET()
				.build();
			HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			return resp.statusCode() >= 200 && resp.statusCode() < 300 ? resp.body() : null;
		} catch (Exception e) {
			LOGGER.debug("UPnP descriptor fetch failed for {}: {}", url, e.getMessage());
			return null;
		}
	}

	private static HttpResponse<String> sendSoap(String controlUrl, String serviceType, String action, String xmlBody) {
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(controlUrl))
				.timeout(Duration.ofSeconds(3))
				.header("Content-Type", "text/xml; charset=\"utf-8\"")
				.header("SOAPAction", "\"" + serviceType + "#" + action + "\"")
				.POST(HttpRequest.BodyPublishers.ofString(xmlBody, StandardCharsets.UTF_8))
				.build();
			return HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		} catch (Exception e) {
			LOGGER.debug("UPnP SOAP {} failed: {}", action, e.getMessage());
			return null;
		}
	}
}
