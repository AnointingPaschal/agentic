package com.anointing.agentic

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.ArrayList
import java.util.Collections
import java.util.HashSet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SNIServerName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * OracleProxyTunnel — local SOCKS5 server that tunnels each CONNECT over a
 * pinned-TLS connection to the Oracle proxy server.
 *
 * Why this exists: Chromium/WebView speaks SOCKS5 to a local proxy, but the
 * Oracle proxy server speaks a tiny custom protocol over TLS. This class bridges
 * the two:
 *
 *   WebView --SOCKS5--> 127.0.0.1:18080 (this class)
 *           --TLS + "VEIL1 <token> <host> <port>\n"--> Oracle proxy server :8443
 *           <-- "OK\n" (or "ERR <code>\n"), then raw byte relay both ways.
 *
 * The same local listener can instead front a user-supplied ("custom")
 * upstream proxy — SOCKS5, HTTP CONNECT, or HTTPS (TLS to the proxy,
 * then CONNECT) — with optional username/password authentication.
 * There is exactly one owner of the listener at a time: starting the
 * Veil tunnel replaces a running custom proxy and vice versa.
 * Destination hostnames are passed through unresolved (SOCKS5 domain
 * address type / HTTP CONNECT authority), so DNS happens at the
 * upstream proxy, never locally.
 *
 * Security properties:
 *  - The SOCKS listener binds 127.0.0.1 only, never a LAN interface, so no
 *    other device can use the phone as an open proxy. No-auth SOCKS is
 *    therefore acceptable: only local processes can reach it, and the
 *    token is still required by the server on every tunnelled connection.
 *  - The server certificate is pinned by SHA-256 fingerprint of the leaf
 *    certificate (see [PinningTrustManager]). The pin is the trust anchor,
 *    so CA chain and hostname verification are intentionally not used:
 *    the server is reached by IP and presents a self-signed certificate.
 *  - The token is held in memory only and is never logged. The same
 *    holds for custom-proxy passwords: they are never logged and never
 *    appear in error messages (errors are fixed strings built here,
 *    never raw exception or server text).
 *  - A custom HTTPS proxy is authenticated with the platform default
 *    trust manager plus hostname verification and SNI — unlike the
 *    Oracle proxy server, it is not pinned.
 *
 * Threading: one accept thread, a cached pool for connection handlers, and
 * one extra relay thread per established connection (the handler thread
 * pumps one direction, the relay thread the other). At most
 * [MAX_CONNECTIONS] concurrent SOCKS connections; excess connections are
 * closed immediately. All threads are daemons. No coroutines.
 */
class OracleProxyTunnel(
  // Concurrent SOCKS connection cap. The browser instance keeps the
  // default; the VPN shield passes a much larger cap because it fronts
  // EVERY app on the phone (Chrome + WhatsApp + system services easily
  // hold >64 sockets; excess were closed instantly, which Chrome
  // surfaces as ERR_CONNECTION_RESET).
  private val maxConnections: Int = MAX_CONNECTIONS,
) {

  /** Kind of user-supplied upstream proxy. */
  private enum class CustomProxyType {
    SOCKS5,
    HTTP,
    HTTPS,
  }

  /**
   * Immutable per-start configuration. Never logged (holds the token /
   * custom-proxy password). Exactly one variant owns the local listener
   * at a time; starting either kind replaces the other.
   */
  private sealed class Config {

    /** The Veil (Oracle) proxy server: pinned TLS + VEIL1 header. */
    class VeilServer(
      val host: String,
      val port: Int,
      val token: String,
      val sslContext: SSLContext,
    ) : Config()

    /** A user-supplied SOCKS5 / HTTP / HTTPS upstream proxy. */
    class CustomUpstream(
      val type: CustomProxyType,
      val host: String,
      val port: Int,
      val username: String,
      val password: String,
    ) : Config()
  }

  /**
   * An upstream connection failure carrying the SOCKS5 reply code to
   * send the local client ([NO_REPLY] when the tunnel was stopped and
   * no reply should be attempted) and a fixed, credential-free message
   * that is safe to surface to the UI (e.g. from the proxy test).
   */
  private class UpstreamException(
    val replyCode: Int,
    message: String,
  ) : IOException(message)

  /** A parsed HTTP response head: status code plus lower-cased headers. */
  private class HttpResponseHead(
    val statusCode: Int,
    val headers: Map<String, String>,
  )

  /**
   * Trust manager that accepts exactly one leaf certificate: the one whose
   * SHA-256 digest equals the configured fingerprint. Anything else —
   * wrong cert, empty chain, client-cert request — is rejected, so a
   * MITM with a CA-valid certificate for some other name still fails.
   */
  private class PinningTrustManager(
    private val expectedFingerprint: ByteArray,
  ) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
      throw CertificateException("Client certificates are not accepted")
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
      if (chain == null || chain.isEmpty()) {
        throw CertificateException("Server presented no certificate")
      }
      val digest = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded)
      // MessageDigest.isEqual compares in constant time for equal lengths.
      if (!MessageDigest.isEqual(digest, expectedFingerprint)) {
        throw CertificateException("Server certificate fingerprint mismatch")
      }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
  }

  private val lock = Any()
  private val permits = Semaphore(maxConnections)

  /** Every live socket (SOCKS clients and TLS upstreams), for clean stop. */
  private val activeSockets: MutableSet<Socket> =
    Collections.synchronizedSet(HashSet<Socket>())

  @Volatile private var running = false
  @Volatile private var generation = 0
  @Volatile private var serverSocket: ServerSocket? = null
  @Volatile private var executor: ExecutorService? = null
  @Volatile private var acceptThread: Thread? = null

  /**
   * Starts (or restarts, if already running) the local SOCKS5 server with
   * the given Oracle proxy server configuration. Prefers port [PREFERRED_PORT];
   * if that is busy, binds an ephemeral port instead. Returns the actual
   * local port the caller must point the WebView SOCKS rule at.
   *
   * Validation happens before any running tunnel is stopped, so a bad new
   * configuration leaves the old tunnel untouched.
   *
   * @throws IllegalArgumentException on invalid host/port/token/fingerprint
   * @throws IOException if the local listener cannot be bound at all
   */
  fun start(host: String, port: Int, token: String, certFingerprint: String): Int {
    val cleanHost = host.trim()
    if (!isValidHostToken(cleanHost)) {
      throw IllegalArgumentException("Invalid proxy server host")
    }
    if (port < 1 || port > 65535) {
      throw IllegalArgumentException("Invalid proxy server port")
    }
    if (token.isEmpty() || token.length > MAX_TOKEN_LENGTH || !isValidHostToken(token)) {
      throw IllegalArgumentException("Invalid proxy token")
    }
    val expectedFingerprint = parseFingerprint(certFingerprint)
      ?: throw IllegalArgumentException("Invalid certificate fingerprint")
    val sslContext = SSLContext.getInstance("TLS")
    sslContext.init(
      null,
      arrayOf<TrustManager>(PinningTrustManager(expectedFingerprint)),
      SecureRandom(),
    )
    return startWithConfig(Config.VeilServer(cleanHost, port, token, sslContext))
  }

  /**
   * Starts (or restarts) the local SOCKS5 server fronting a
   * user-supplied upstream proxy of [type] ("socks5", "http" or
   * "https", case-insensitive) at [host]:[port]. [username]/[password]
   * may be empty for no authentication; authentication is only
   * attempted when [username] is non-empty. Replaces a running Veil
   * tunnel (single owner of the listener). Returns the actual local
   * port, like [start]. Validation happens before any running tunnel
   * is stopped, so a bad configuration leaves the old one untouched.
   * The password is never logged and never appears in error messages.
   *
   * @throws IllegalArgumentException on invalid type/host/port/credentials
   * @throws IOException if the local listener cannot be bound at all
   */
  fun startCustomProxy(
    type: String,
    host: String,
    port: Int,
    username: String,
    password: String,
  ): Int {
    val config = parseCustomUpstream(type, host, port, username, password)
    return startWithConfig(config)
  }

  /**
   * Tests a user-supplied upstream proxy without starting the local
   * listener: connects through the proxy to ipwho.is:443, wraps that
   * in TLS (default trust, hostname verification, SNI), issues
   * "GET / HTTP/1.1" and parses the JSON reply. Blocking — callers
   * must run this on a background thread.
   *
   * Returns a JSON string:
   * {"ok":bool,"ip":str,"country":str,"countryCode":str,"city":str,
   *  "timezone":str,"latencyMs":number,"error":str}
   * Proxy/network failures resolve as ok:false with a credential-free
   * error reason; only an invalid configuration throws.
   *
   * @throws IllegalArgumentException on invalid type/host/port/credentials
   */
  fun testCustomProxy(
    type: String,
    host: String,
    port: Int,
    username: String,
    password: String,
  ): String {
    val config = parseCustomUpstream(type, host, port, username, password)
    val startedNs = System.nanoTime()
    var upstream: Socket? = null
    var tls: SSLSocket? = null
    try {
      val socket = connectCustomUpstream(
        config,
        TEST_HOST,
        TEST_PORT,
        ATYP_DOMAIN,
        TEST_HOST.toByteArray(Charsets.UTF_8),
        null,
      )
      upstream = socket
      val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
      val ssl = factory.createSocket(socket, TEST_HOST, TEST_PORT, true) as SSLSocket
      tls = ssl
      ssl.tcpNoDelay = true
      ssl.soTimeout = HANDSHAKE_TIMEOUT_MS
      applyTlsParameters(ssl, TEST_HOST)
      ssl.startHandshake()
      if (!verifyTlsHostname(ssl, TEST_HOST)) {
        throw UpstreamException(
          REP_GENERAL_FAILURE,
          "TLS certificate for IP lookup service does not match its host",
        )
      }
      val tlsOut = ssl.getOutputStream()
      val tlsIn = ssl.getInputStream()
      val request = "GET / HTTP/1.1\r\n" +
        "Host: " + TEST_HOST + "\r\n" +
        "Accept: application/json\r\n" +
        "User-Agent: VeilBrowser/1.0\r\n" +
        "Connection: close\r\n" +
        "\r\n"
      tlsOut.write(request.toByteArray(Charsets.UTF_8))
      tlsOut.flush()
      val head = readHttpResponseHead(tlsIn, "IP lookup service")
      if (head.statusCode != 200) {
        return buildTestResultJson(
          false, "", "", "", "", "", "", elapsedMs(startedNs),
          "IP lookup failed (HTTP " + head.statusCode + ")",
        )
      }
      val body = String(readHttpBody(tlsIn, head.headers), Charsets.UTF_8)
      if (isJsonSuccessFalse(body)) {
        val message = extractJsonString(body, "message") ?: "IP lookup failed"
        return buildTestResultJson(
          false, "", "", "", "", "", "", elapsedMs(startedNs),
          sanitizeTestError(message),
        )
      }
      val ip = extractJsonString(body, "ip") ?: ""
      if (ip.isEmpty()) {
        return buildTestResultJson(
          false, "", "", "", "", "", "", elapsedMs(startedNs),
          "IP lookup returned no address",
        )
      }
      val timezoneIndex = body.indexOf("\"timezone\"")
      val timezone = if (timezoneIndex >= 0) {
        extractJsonString(body, "id", timezoneIndex) ?: ""
      } else {
        ""
      }
      return buildTestResultJson(
        true,
        ip,
        extractJsonString(body, "country") ?: "",
        extractJsonString(body, "country_code") ?: "",
        extractJsonString(body, "city") ?: "",
        extractJsonString(body, "region") ?: "",
        timezone,
        elapsedMs(startedNs),
        "",
      )
    } catch (e: UpstreamException) {
      return buildTestResultJson(
        false, "", "", "", "", "", "", elapsedMs(startedNs),
        e.message ?: "Proxy test failed",
      )
    } catch (e: SocketTimeoutException) {
      return buildTestResultJson(
        false, "", "", "", "", "", "", elapsedMs(startedNs),
        "Timed out during proxy test",
      )
    } catch (e: SSLException) {
      return buildTestResultJson(
        false, "", "", "", "", "", "", elapsedMs(startedNs),
        "TLS handshake with IP lookup service failed",
      )
    } catch (e: Exception) {
      // Never surface the raw exception message: fixed text plus the
      // exception class only, so no credential can leak through it.
      return buildTestResultJson(
        false, "", "", "", "", "", "", elapsedMs(startedNs),
        "Proxy test failed (" + e.javaClass.simpleName + ")",
      )
    } finally {
      val ssl = tls
      if (ssl != null) {
        // autoClose=true: closing the TLS socket closes the upstream.
        closeQuietly(ssl)
      } else {
        val socket = upstream
        if (socket != null) {
          closeQuietly(socket)
        }
      }
    }
  }

  /**
   * Validates a custom-proxy configuration and builds its [Config].
   * Throws [IllegalArgumentException] with a credential-free message
   * on any problem; used by both [startCustomProxy] and
   * [testCustomProxy] so the two can never disagree.
   */
  private fun parseCustomUpstream(
    type: String,
    host: String,
    port: Int,
    username: String,
    password: String,
  ): Config.CustomUpstream {
    val proxyType = when (type.trim().lowercase()) {
      "socks5" -> CustomProxyType.SOCKS5
      "http" -> CustomProxyType.HTTP
      "https" -> CustomProxyType.HTTPS
      else -> throw IllegalArgumentException("Invalid proxy type")
    }
    var cleanHost = host.trim()
    if (cleanHost.length >= 2 && cleanHost.startsWith("[") && cleanHost.endsWith("]")) {
      // Bracketed IPv6 literal, e.g. [::1]: store the bare address.
      cleanHost = cleanHost.substring(1, cleanHost.length - 1)
    }
    if (cleanHost.length > MAX_CUSTOM_HOST_LENGTH || !isValidCustomHost(cleanHost)) {
      throw IllegalArgumentException("Invalid proxy host")
    }
    if (port < 1 || port > 65535) {
      throw IllegalArgumentException("Invalid proxy port")
    }
    if (username.length > MAX_USERNAME_LENGTH) {
      throw IllegalArgumentException("Proxy username is too long")
    }
    if (password.length > MAX_PASSWORD_LENGTH) {
      throw IllegalArgumentException("Proxy password is too long")
    }
    if (!isValidCredential(username) || !isValidCredential(password)) {
      throw IllegalArgumentException("Proxy username/password contains invalid characters")
    }
    if (proxyType != CustomProxyType.SOCKS5 && username.contains(':')) {
      // RFC 7617: a Basic-auth userid cannot contain a colon.
      throw IllegalArgumentException("Proxy username must not contain ':'")
    }
    if (proxyType == CustomProxyType.SOCKS5 &&
      (username.toByteArray(Charsets.UTF_8).size > MAX_SOCKS_CREDENTIAL_BYTES ||
        password.toByteArray(Charsets.UTF_8).size > MAX_SOCKS_CREDENTIAL_BYTES)
    ) {
      // SOCKS5 username/password subnegotiation lengths are one byte.
      throw IllegalArgumentException("Proxy username/password is too long")
    }
    return Config.CustomUpstream(proxyType, cleanHost, port, username, password)
  }

  /** Starts the local listener for an already-validated [config]. */
  private fun startWithConfig(config: Config): Int {
    synchronized(lock) {
      stopLocked()
      val listener = bindListener()
      val pool = Executors.newCachedThreadPool(ThreadFactory { runnable ->
        Thread(runnable, "veil-socks-client").apply { isDaemon = true }
      })
      generation += 1
      val gen = generation
      serverSocket = listener
      executor = pool
      running = true
      val thread = Thread(
        { acceptLoop(listener, config, pool, gen) },
        "veil-socks-accept",
      )
      thread.isDaemon = true
      acceptThread = thread
      thread.start()
      return listener.localPort
    }
  }

  /**
   * Stops the tunnel: closes the listener and every active socket, which
   * unblocks all handler/relay threads. Returns true if a tunnel was
   * running. Safe to call when already stopped.
   */
  fun stop(): Boolean {
    synchronized(lock) {
      val wasRunning = running
      stopLocked()
      return wasRunning
    }
  }

  /** Caller must hold [lock]. */
  private fun stopLocked() {
    // Bump the generation first: a handler that registers a socket after
    // the snapshot below will see it is stale and close itself.
    generation += 1
    running = false
    val listener = serverSocket
    serverSocket = null
    acceptThread = null
    if (listener != null) {
      closeQuietly(listener)
    }
    val snapshot: List<Socket> = synchronized(activeSockets) {
      val copy = ArrayList(activeSockets)
      activeSockets.clear()
      copy
    }
    for (socket in snapshot) {
      closeQuietly(socket)
    }
    val pool = executor
    executor = null
    if (pool != null) {
      pool.shutdownNow()
    }
  }

  private fun bindListener(): ServerSocket {
    val loopback = InetAddress.getByName("127.0.0.1")
    var preferred: ServerSocket? = null
    try {
      preferred = ServerSocket()
      preferred.reuseAddress = true
      preferred.bind(InetSocketAddress(loopback, PREFERRED_PORT), BACKLOG)
      return preferred
    } catch (e: IOException) {
      // Preferred port busy (e.g. another app holds it): fall back to an
      // ephemeral port and report the real one to the caller.
      if (preferred != null) {
        closeQuietly(preferred)
      }
      val fallback = ServerSocket()
      fallback.reuseAddress = true
      fallback.bind(InetSocketAddress(loopback, 0), BACKLOG)
      return fallback
    }
  }

  private fun acceptLoop(
    listener: ServerSocket,
    config: Config,
    pool: ExecutorService,
    gen: Int,
  ) {
    while (running && generation == gen && !listener.isClosed) {
      val client: Socket = try {
        listener.accept()
      } catch (e: IOException) {
        break // Listener closed by stop()/restart, or unrecoverable.
      }
      if (!running || generation != gen) {
        closeQuietly(client)
        break
      }
      if (!permits.tryAcquire()) {
        // Connection cap reached: refuse immediately rather than queue.
        closeQuietly(client)
        continue
      }
      activeSockets.add(client)
      try {
        pool.execute { handleConnection(client, config, gen, listener.localPort) }
      } catch (e: Exception) {
        activeSockets.remove(client)
        closeQuietly(client)
        permits.release()
      }
    }
  }

  /**
   * Handles one SOCKS5 client: greeting, CONNECT request, upstream
   * connection (Veil tunnel or custom proxy, per [config]), then raw
   * relay. Always releases the connection permit and closes both
   * sockets on exit.
   *
   * All reads use the raw socket streams (no buffering wrappers) so no
   * payload bytes can be swallowed by a buffer between the handshake and
   * the relay phase.
   */
  private fun handleConnection(client: Socket, config: Config, gen: Int, boundPort: Int) {
    var upstream: Socket? = null
    try {
      if (generation != gen) {
        return
      }
      client.tcpNoDelay = true
      client.soTimeout = HANDSHAKE_TIMEOUT_MS
      val clientIn = client.getInputStream()
      val clientOut = client.getOutputStream()

      // --- SOCKS5 greeting: VER, NMETHODS, METHODS... ---
      val version = clientIn.read()
      if (version != SOCKS_VERSION) {
        return
      }
      val methodCount = clientIn.read()
      if (methodCount <= 0) {
        return
      }
      val methods = readFully(clientIn, methodCount) ?: return
      var noAuthOffered = false
      for (method in methods) {
        if ((method.toInt() and 0xFF) == AUTH_NONE) {
          noAuthOffered = true
        }
      }
      if (!noAuthOffered) {
        clientOut.write(byteArrayOf(SOCKS_VERSION.toByte(), AUTH_NONE_ACCEPTABLE.toByte()))
        clientOut.flush()
        return
      }
      clientOut.write(byteArrayOf(SOCKS_VERSION.toByte(), AUTH_NONE.toByte()))
      clientOut.flush()

      // --- SOCKS5 request: VER, CMD, RSV, ATYP, DST.ADDR, DST.PORT ---
      val header = readFully(clientIn, 4) ?: return
      if ((header[0].toInt() and 0xFF) != SOCKS_VERSION) {
        return
      }
      val command = header[1].toInt() and 0xFF
      val addressType = header[3].toInt() and 0xFF
      // Keep the raw address bytes as received so a SOCKS5 upstream
      // gets the identical ATYP/address (domain = remote DNS there).
      var destHost = ""
      var destAddressBytes = ByteArray(0)
      when (addressType) {
        ATYP_IPV4 -> {
          val bytes = readFully(clientIn, 4) ?: return
          destAddressBytes = bytes
          val sb = StringBuilder()
          for (i in bytes.indices) {
            if (i > 0) sb.append('.')
            sb.append(bytes[i].toInt() and 0xFF)
          }
          destHost = sb.toString()
        }
        ATYP_DOMAIN -> {
          val length = clientIn.read()
          if (length <= 0) {
            writeReply(clientOut, REP_GENERAL_FAILURE, boundPort)
            return
          }
          val bytes = readFully(clientIn, length) ?: return
          destAddressBytes = bytes
          destHost = String(bytes, Charsets.UTF_8)
        }
        ATYP_IPV6 -> {
          val bytes = readFully(clientIn, 16) ?: return
          destAddressBytes = bytes
          destHost = InetAddress.getByAddress(bytes).hostAddress ?: ""
        }
        else -> {
          writeReply(clientOut, REP_ADDRESS_TYPE_NOT_SUPPORTED, boundPort)
          return
        }
      }
      val portBytes = readFully(clientIn, 2) ?: return
      val destPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

      if (command == 3 && config is Config.VeilServer) {
        // UDP ASSOCIATE: relay QUIC/UDP through the Oracle proxy server
        // (Google/YouTube apps hang without it — UDP was dropped).
        handleUdpAssociate(client, clientOut, config, gen)
        return
      }
      if (command != CMD_CONNECT) {
        writeReply(clientOut, REP_COMMAND_NOT_SUPPORTED, boundPort)
        return
      }
      if (addressType == ATYP_IPV6 && config is Config.VeilServer) {
        // The Veil exit has no IPv6 egress (verified on the server:
        // no global v6 address, curl -6 fails). Answer NETWORK
        // UNREACHABLE immediately instead of a slow upstream failure
        // that tun2socks turns into a RST — browsers' happy-eyeballs
        // then fall back to IPv4 cleanly. Custom upstreams may carry
        // v6, so they are not short-circuited.
        writeReply(clientOut, REP_NETWORK_UNREACHABLE, boundPort)
        return
      }
      if (destPort < 1 || !isValidHostToken(destHost)) {
        writeReply(clientOut, REP_GENERAL_FAILURE, boundPort)
        return
      }

      // --- Connect through the upstream (Veil tunnel or custom proxy) ---
      val upstreamSocket: Socket = try {
        connectUpstream(config, destHost, destPort, addressType, destAddressBytes, gen)
      } catch (e: UpstreamException) {
        if (e.replyCode != NO_REPLY) {
          writeReply(clientOut, e.replyCode, boundPort)
        }
        return
      }
      upstream = upstreamSocket
      val upstreamIn = upstreamSocket.getInputStream()
      val upstreamOut = upstreamSocket.getOutputStream()

      // --- Tunnel established: relay raw bytes both ways ---
      client.soTimeout = RELAY_IDLE_TIMEOUT_MS
      upstreamSocket.soTimeout = RELAY_IDLE_TIMEOUT_MS
      writeReply(clientOut, REP_SUCCESS, boundPort)
      relay(client, upstreamSocket, clientIn, clientOut, upstreamIn, upstreamOut)
    } catch (e: Exception) {
      // Handshake/relay failure. Stages that can still answer the SOCKS
      // client already sent a reply above; after a success reply, sending
      // anything more would corrupt the tunnelled stream. Just close.
    } finally {
      val socket = upstream
      if (socket != null) {
        activeSockets.remove(socket)
        closeQuietly(socket)
      }
      activeSockets.remove(client)
      closeQuietly(client)
      permits.release()
    }
  }

  /**
   * Opens a connection to [destHost]:[destPort] through the configured
   * upstream and returns the ready-to-relay socket. [addressType] /
   * [addressBytes] are the destination exactly as the local SOCKS5
   * client sent it (domain bytes stay unresolved for remote DNS).
   * When [gen] is non-null the socket is registered in [activeSockets]
   * before connecting, so stop()/restart closes it mid-handshake; a
   * null [gen] (proxy test) leaves the socket unregistered. On any
   * failure the socket is closed and unregistered before throwing
   * [UpstreamException]; on success the caller owns the socket.
   */
  private fun connectUpstream(
    config: Config,
    destHost: String,
    destPort: Int,
    addressType: Int,
    addressBytes: ByteArray,
    gen: Int?,
  ): Socket {
    return when (config) {
      is Config.VeilServer -> connectVeilUpstream(config, destHost, destPort, gen)
      is Config.CustomUpstream ->
        connectCustomUpstream(config, destHost, destPort, addressType, addressBytes, gen)
    }
  }

  /**
   * The original Veil tunnel path, unchanged: pinned TLS to the Veil
   * server, "VEIL1 <token> <host> <port>\n", one "OK"/"ERR" reply line.
   */

  /** SOCKS5 UDP ASSOCIATE relayed over pinned TLS (VEILU frames). */
  private fun handleUdpAssociate(
    client: Socket,
    clientOut: OutputStream,
    config: Config.VeilServer,
    gen: Int,
  ) {
    val udp = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    var tls: SSLSocket? = null
    try {
      val ssl = config.sslContext.socketFactory.createSocket() as SSLSocket
      tls = ssl
      registerUpstream(ssl, gen)
      ssl.tcpNoDelay = true
      ssl.soTimeout = HANDSHAKE_TIMEOUT_MS
      ssl.connect(InetSocketAddress(config.host, config.port), CONNECT_TIMEOUT_MS)
      ssl.startHandshake()
      val tIn = ssl.getInputStream()
      val tOut = ssl.getOutputStream()
      tOut.write(("VEILU " + config.token + "\n").toByteArray(Charsets.UTF_8))
      tOut.flush()
      if (readLine(tIn) != "OK") {
        writeReply(clientOut, REP_GENERAL_FAILURE, udp.localPort)
        return
      }
      writeReply(clientOut, REP_SUCCESS, udp.localPort)
      client.soTimeout = RELAY_IDLE_TIMEOUT_MS
      ssl.soTimeout = RELAY_IDLE_TIMEOUT_MS
      udp.soTimeout = RELAY_IDLE_TIMEOUT_MS
      val peerRef = java.util.concurrent.atomic.AtomicReference<InetSocketAddress>()
      val down = Thread {
        try {
          while (true) {
            val hdr = readFully(tIn, 2) ?: break
            val n = ((hdr[0].toInt() and 0xFF) shl 8) or (hdr[1].toInt() and 0xFF)
            if (n < 6) break
            val frame = readFully(tIn, n) ?: break
            val peer = peerRef.get() ?: continue
            // SOCKS UDP header: RSV(2) FRAG(1) ATYP(1) addr(4) port(2)
            val pkt = ByteArray(10 + (n - 6))
            pkt[3] = ATYP_IPV4.toByte()
            System.arraycopy(frame, 0, pkt, 4, 6)
            System.arraycopy(frame, 6, pkt, 10, n - 6)
            udp.send(DatagramPacket(pkt, pkt.size, peer))
          }
        } catch (_: Exception) { }
        try { udp.close() } catch (_: Exception) { }
      }
      down.isDaemon = true
      down.start()
      val buf = ByteArray(65535)
      while (true) {
        val pkt = DatagramPacket(buf, buf.size)
        udp.receive(pkt)
        peerRef.set(InetSocketAddress(pkt.address, pkt.port))
        val d = pkt.data
        val len = pkt.length
        if (len < 10 || (d[3].toInt() and 0xFF) != ATYP_IPV4) continue
        val frameLen = 6 + (len - 10)
        val frame = ByteArray(2 + frameLen)
        frame[0] = (frameLen shr 8).toByte()
        frame[1] = frameLen.toByte()
        System.arraycopy(d, 4, frame, 2, 6)
        System.arraycopy(d, 10, frame, 8, len - 10)
        synchronized(tOut) { tOut.write(frame); tOut.flush() }
      }
    } catch (_: Exception) {
      // Association ended (idle timeout / tunnel closed).
    } finally {
      try { udp.close() } catch (_: Exception) { }
      if (tls != null) { activeSockets.remove(tls); closeQuietly(tls) }
    }
  }

  private fun connectVeilUpstream(
    config: Config.VeilServer,
    destHost: String,
    destPort: Int,
    gen: Int?,
  ): Socket {
    var socket: Socket? = null
    try {
      val ssl = config.sslContext.socketFactory.createSocket() as SSLSocket
      socket = ssl
      registerUpstream(ssl, gen)
      ssl.tcpNoDelay = true
      ssl.soTimeout = HANDSHAKE_TIMEOUT_MS
      try {
        ssl.connect(InetSocketAddress(config.host, config.port), CONNECT_TIMEOUT_MS)
        ssl.startHandshake()
      } catch (e: Exception) {
        throw UpstreamException(REP_GENERAL_FAILURE, "Could not connect to Oracle proxy server")
      }
      val upstreamIn = ssl.getInputStream()
      val upstreamOut = ssl.getOutputStream()
      try {
        val line = "VEIL1 " + config.token + " " + destHost + " " + destPort + "\n"
        upstreamOut.write(line.toByteArray(Charsets.UTF_8))
        upstreamOut.flush()
      } catch (e: IOException) {
        throw UpstreamException(REP_GENERAL_FAILURE, "Could not connect to Oracle proxy server")
      }
      val replyLine: String? = try {
        readLine(upstreamIn)
      } catch (e: IOException) {
        null
      }
      if (replyLine == null) {
        throw UpstreamException(REP_GENERAL_FAILURE, "Could not connect to Oracle proxy server")
      }
      if (replyLine != "OK") {
        throw UpstreamException(
          mapErrorReply(replyLine),
          "Oracle proxy server refused the connection",
        )
      }
      return ssl
    } catch (e: UpstreamException) {
      discardUpstream(socket)
      throw e
    } catch (e: Exception) {
      discardUpstream(socket)
      throw UpstreamException(REP_GENERAL_FAILURE, "Could not connect to Oracle proxy server")
    }
  }

  /**
   * Connects to a user-supplied upstream proxy and asks it for a tunnel
   * to [destHost]:[destPort]: SOCKS5 handshake, HTTP CONNECT, or TLS
   * (default trust + hostname verification + SNI) then CONNECT.
   */
  private fun connectCustomUpstream(
    config: Config.CustomUpstream,
    destHost: String,
    destPort: Int,
    addressType: Int,
    addressBytes: ByteArray,
    gen: Int?,
  ): Socket {
    var socket: Socket? = null
    try {
      val created: Socket = if (config.type == CustomProxyType.HTTPS) {
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        factory.createSocket() as SSLSocket
      } else {
        Socket()
      }
      socket = created
      registerUpstream(created, gen)
      created.tcpNoDelay = true
      created.soTimeout = HANDSHAKE_TIMEOUT_MS
      if (created is SSLSocket) {
        applyTlsParameters(created, config.host)
      }
      created.connect(InetSocketAddress(config.host, config.port), CONNECT_TIMEOUT_MS)
      if (created is SSLSocket) {
        created.startHandshake()
        if (!verifyTlsHostname(created, config.host)) {
          throw UpstreamException(
            REP_GENERAL_FAILURE,
            "Proxy TLS certificate does not match its host",
          )
        }
      }
      when (config.type) {
        CustomProxyType.SOCKS5 ->
          socks5Handshake(created, config, destPort, addressType, addressBytes)
        CustomProxyType.HTTP, CustomProxyType.HTTPS ->
          httpConnectHandshake(created, config, destHost, destPort)
      }
      return created
    } catch (e: UpstreamException) {
      discardUpstream(socket)
      throw e
    } catch (e: ConnectException) {
      discardUpstream(socket)
      throw UpstreamException(REP_CONNECTION_REFUSED, "Connection to proxy was refused")
    } catch (e: UnknownHostException) {
      discardUpstream(socket)
      throw UpstreamException(REP_HOST_UNREACHABLE, "Proxy host could not be resolved")
    } catch (e: SocketTimeoutException) {
      discardUpstream(socket)
      throw UpstreamException(REP_HOST_UNREACHABLE, "Timed out connecting through proxy")
    } catch (e: SSLException) {
      discardUpstream(socket)
      throw UpstreamException(REP_GENERAL_FAILURE, "TLS handshake with proxy failed")
    } catch (e: Exception) {
      discardUpstream(socket)
      throw UpstreamException(
        REP_GENERAL_FAILURE,
        "Could not connect through proxy (" + e.javaClass.simpleName + ")",
      )
    }
  }

  /**
   * Registers [socket] for stop()/restart cleanup when it belongs to a
   * tunnel generation. Throws [NO_REPLY] if that generation is already
   * stale (stopped while connecting), so no SOCKS reply is attempted
   * on a client that stop() has already closed.
   */
  private fun registerUpstream(socket: Socket, gen: Int?) {
    if (gen == null) {
      return
    }
    activeSockets.add(socket)
    if (generation != gen) {
      throw UpstreamException(NO_REPLY, "Proxy tunnel was stopped")
    }
  }

  /** Unregisters and closes a failed upstream socket. */
  private fun discardUpstream(socket: Socket?) {
    if (socket != null) {
      activeSockets.remove(socket)
      closeQuietly(socket)
    }
  }

  /**
   * Default-trust TLS client parameters for [host]: hostname
   * verification (endpoint identification "HTTPS") and, for hostnames
   * (not IP literals), SNI. Must be applied before the handshake.
   */
  private fun applyTlsParameters(ssl: SSLSocket, host: String) {
    val params = ssl.sslParameters
    params.endpointIdentificationAlgorithm = "HTTPS"
    if (!isIpLiteral(host)) {
      try {
        params.serverNames = listOf<SNIServerName>(SNIHostName(host))
      } catch (e: IllegalArgumentException) {
        // Not a valid SNI name; hostname verification still applies.
      }
    }
    ssl.sslParameters = params
  }

  /**
   * Explicit hostname verification against the established session, in
   * addition to the SSLParameters endpoint identification above: an
   * unconnected SSLSocket may have no peer host for the platform to
   * verify against, so this guarantees the certificate really is for
   * [host] (hostname or IP SAN) before any proxy credentials or
   * requests are sent over it.
   */
  private fun verifyTlsHostname(ssl: SSLSocket, host: String): Boolean {
    return try {
      HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)
    } catch (e: Exception) {
      false
    }
  }

  private fun isIpLiteral(host: String): Boolean {
    if (host.contains(':')) {
      return true // IPv6 literal.
    }
    var hasDot = false
    for (c in host) {
      if (c == '.') {
        hasDot = true
      } else if (!c.isDigit()) {
        return false
      }
    }
    return hasDot
  }

  /**
   * SOCKS5 client handshake against the upstream proxy: greeting
   * offering no-auth (plus username/password when a username is set),
   * RFC 1929 subnegotiation if selected, then CONNECT carrying the
   * destination address type/bytes exactly as received locally, so a
   * domain destination is resolved by the proxy. All reads are from
   * the raw stream, byte-exact, so no tunnelled bytes are consumed.
   */
  private fun socks5Handshake(
    socket: Socket,
    config: Config.CustomUpstream,
    destPort: Int,
    addressType: Int,
    addressBytes: ByteArray,
  ) {
    val input = socket.getInputStream()
    val output = socket.getOutputStream()
    val hasUsername = config.username.isNotEmpty()
    if (hasUsername) {
      output.write(
        byteArrayOf(
          SOCKS_VERSION.toByte(),
          2.toByte(),
          AUTH_NONE.toByte(),
          AUTH_USERNAME_PASSWORD.toByte(),
        ),
      )
    } else {
      output.write(byteArrayOf(SOCKS_VERSION.toByte(), 1.toByte(), AUTH_NONE.toByte()))
    }
    output.flush()
    val selection = readFully(input, 2)
      ?: throw UpstreamException(
        REP_GENERAL_FAILURE,
        "Proxy closed the connection during the SOCKS5 handshake",
      )
    if ((selection[0].toInt() and 0xFF) != SOCKS_VERSION) {
      throw UpstreamException(REP_GENERAL_FAILURE, "Proxy is not a SOCKS5 server")
    }
    when (selection[1].toInt() and 0xFF) {
      AUTH_NONE -> {
        // No authentication required by the proxy.
      }
      AUTH_USERNAME_PASSWORD -> {
        if (!hasUsername) {
          throw UpstreamException(REP_NOT_ALLOWED, "Proxy requires authentication")
        }
        val userBytes = config.username.toByteArray(Charsets.UTF_8)
        val passBytes = config.password.toByteArray(Charsets.UTF_8)
        val auth = ByteArrayOutputStream()
        auth.write(1) // RFC 1929 subnegotiation version.
        auth.write(userBytes.size)
        auth.write(userBytes)
        auth.write(passBytes.size)
        auth.write(passBytes)
        output.write(auth.toByteArray())
        output.flush()
        val authReply = readFully(input, 2)
          ?: throw UpstreamException(
            REP_GENERAL_FAILURE,
            "Proxy closed the connection during the SOCKS5 handshake",
          )
        if ((authReply[0].toInt() and 0xFF) != 1 || (authReply[1].toInt() and 0xFF) != 0) {
          throw UpstreamException(REP_NOT_ALLOWED, "Proxy authentication failed")
        }
      }
      AUTH_NONE_ACCEPTABLE ->
        throw UpstreamException(
          REP_NOT_ALLOWED,
          "Proxy rejected the offered authentication methods",
        )
      else ->
        throw UpstreamException(
          REP_NOT_ALLOWED,
          "Proxy selected an unsupported authentication method",
        )
    }

    val request = ByteArrayOutputStream()
    request.write(SOCKS_VERSION)
    request.write(CMD_CONNECT)
    request.write(0) // Reserved.
    request.write(addressType)
    if (addressType == ATYP_DOMAIN) {
      request.write(addressBytes.size)
    }
    request.write(addressBytes)
    request.write((destPort shr 8) and 0xFF)
    request.write(destPort and 0xFF)
    output.write(request.toByteArray())
    output.flush()

    val replyHeader = readFully(input, 4)
      ?: throw UpstreamException(
        REP_GENERAL_FAILURE,
        "Proxy closed the connection during the SOCKS5 handshake",
      )
    if ((replyHeader[0].toInt() and 0xFF) != SOCKS_VERSION) {
      throw UpstreamException(REP_GENERAL_FAILURE, "Proxy returned an invalid SOCKS5 reply")
    }
    val replyCode = replyHeader[1].toInt() and 0xFF
    if (replyCode != REP_SUCCESS) {
      // The socket is closed by the caller; the bound address that may
      // follow is not consumed.
      throw UpstreamException(mapUpstreamSocksReply(replyCode), socksReplyMessage(replyCode))
    }
    // Consume BND.ADDR + BND.PORT exactly, leaving tunnelled bytes.
    val boundLength = when (replyHeader[3].toInt() and 0xFF) {
      ATYP_IPV4 -> 4
      ATYP_IPV6 -> 16
      ATYP_DOMAIN -> {
        val length = input.read()
        if (length < 0) {
          throw UpstreamException(
            REP_GENERAL_FAILURE,
            "Proxy closed the connection during the SOCKS5 handshake",
          )
        }
        length
      }
      else ->
        throw UpstreamException(REP_GENERAL_FAILURE, "Proxy returned an invalid SOCKS5 reply")
    }
    if (boundLength > 0 && readFully(input, boundLength) == null) {
      throw UpstreamException(
        REP_GENERAL_FAILURE,
        "Proxy closed the connection during the SOCKS5 handshake",
      )
    }
    if (readFully(input, 2) == null) {
      throw UpstreamException(
        REP_GENERAL_FAILURE,
        "Proxy closed the connection during the SOCKS5 handshake",
      )
    }
  }

  /** Passes a sane upstream SOCKS5 reply code through to the client. */
  private fun mapUpstreamSocksReply(replyCode: Int): Int {
    return if (replyCode in 1..8) replyCode else REP_GENERAL_FAILURE
  }

  private fun socksReplyMessage(replyCode: Int): String {
    return when (replyCode) {
      REP_GENERAL_FAILURE -> "Proxy CONNECT failed (general failure)"
      REP_NOT_ALLOWED -> "Proxy refused the connection (not allowed)"
      3 -> "Proxy CONNECT failed (network unreachable)"
      REP_HOST_UNREACHABLE -> "Proxy CONNECT failed (host unreachable)"
      REP_CONNECTION_REFUSED -> "Proxy CONNECT failed (connection refused)"
      6 -> "Proxy CONNECT failed (TTL expired)"
      REP_COMMAND_NOT_SUPPORTED -> "Proxy does not support CONNECT"
      REP_ADDRESS_TYPE_NOT_SUPPORTED -> "Proxy does not support this address type"
      else -> "Proxy CONNECT failed (SOCKS5 reply " + replyCode + ")"
    }
  }

  /**
   * HTTP CONNECT against the upstream proxy (over plain TCP for "http",
   * over the already-established TLS for "https"), with Basic
   * Proxy-Authorization when a username is set. The status line and
   * headers are read byte-wise from the raw stream so no tunnelled
   * bytes after the header block are consumed. Only HTTP 200 is
   * success.
   */
  private fun httpConnectHandshake(
    socket: Socket,
    config: Config.CustomUpstream,
    destHost: String,
    destPort: Int,
  ) {
    if (!isValidConnectHost(destHost)) {
      throw UpstreamException(
        REP_GENERAL_FAILURE,
        "Destination host is not valid for an HTTP proxy",
      )
    }
    val authority = if (destHost.contains(':')) {
      "[" + destHost + "]:" + destPort
    } else {
      destHost + ":" + destPort
    }
    val request = StringBuilder()
    request.append("CONNECT ").append(authority).append(" HTTP/1.1\r\n")
    request.append("Host: ").append(authority).append("\r\n")
    request.append("Proxy-Connection: keep-alive\r\n")
    if (config.username.isNotEmpty()) {
      val credentials = (config.username + ":" + config.password)
        .toByteArray(Charsets.UTF_8)
      request.append("Proxy-Authorization: Basic ")
        .append(Base64.encodeToString(credentials, Base64.NO_WRAP))
        .append("\r\n")
    }
    request.append("\r\n")
    val output = socket.getOutputStream()
    output.write(request.toString().toByteArray(Charsets.UTF_8))
    output.flush()

    val head = readHttpResponseHead(socket.getInputStream(), "Proxy")
    if (head.statusCode == 200) {
      return
    }
    val replyCode = when (head.statusCode) {
      407, 403 -> REP_NOT_ALLOWED
      502, 503, 504 -> REP_HOST_UNREACHABLE
      else -> REP_GENERAL_FAILURE
    }
    val message = when (head.statusCode) {
      407 -> if (config.username.isNotEmpty()) {
        "Proxy authentication failed"
      } else {
        "Proxy requires authentication"
      }
      403 -> "Proxy refused the connection (HTTP 403)"
      else -> "Proxy CONNECT failed (HTTP " + head.statusCode + ")"
    }
    throw UpstreamException(replyCode, message)
  }

  /**
   * Reads an HTTP response head (status line + headers) byte-wise from
   * the raw stream, following interim 1xx responses (except 101).
   * [peerLabel] names the peer in fixed error messages ("Proxy",
   * "IP lookup service"); server text is never echoed into errors.
   */
  private fun readHttpResponseHead(input: InputStream, peerLabel: String): HttpResponseHead {
    var interimCount = 0
    while (true) {
      val statusLine = readHttpLine(input)
        ?: throw UpstreamException(
          REP_GENERAL_FAILURE,
          peerLabel + " closed the connection during the HTTP handshake",
        )
      val parts = statusLine.split(' ').filter { it.isNotEmpty() }
      val statusCode = if (parts.size >= 2 && parts[0].startsWith("HTTP/")) {
        parts[1].toIntOrNull()
      } else {
        null
      }
      if (statusCode == null) {
        throw UpstreamException(
          REP_GENERAL_FAILURE,
          peerLabel + " returned an invalid HTTP response",
        )
      }
      val headers = mutableMapOf<String, String>()
      var headerBytes = 0
      while (true) {
        val line = readHttpLine(input)
          ?: throw UpstreamException(
            REP_GENERAL_FAILURE,
            peerLabel + " closed the connection during the HTTP handshake",
          )
        if (line.isEmpty()) {
          break
        }
        headerBytes += line.length + 2
        if (headerBytes > MAX_HTTP_HEADER_BYTES) {
          throw UpstreamException(
            REP_GENERAL_FAILURE,
            peerLabel + " returned oversized HTTP headers",
          )
        }
        val colon = line.indexOf(':')
        if (colon > 0) {
          val name = line.substring(0, colon).trim().lowercase()
          if (!headers.containsKey(name)) {
            headers[name] = line.substring(colon + 1).trim()
          }
        }
      }
      if (statusCode in 100..199 && statusCode != 101) {
        interimCount += 1
        if (interimCount > 3) {
          throw UpstreamException(
            REP_GENERAL_FAILURE,
            peerLabel + " returned too many interim HTTP responses",
          )
        }
        continue
      }
      return HttpResponseHead(statusCode, headers)
    }
  }

  /**
   * Reads one '\n'-terminated HTTP line byte by byte from the raw
   * stream (no buffering loss), stripping a trailing '\r'. Returns
   * null on EOF before the line is complete.
   */
  private fun readHttpLine(input: InputStream): String? {
    val buffer = ByteArrayOutputStream()
    while (true) {
      val next = input.read()
      if (next < 0) {
        return null
      }
      if (next == '\n'.code) {
        break
      }
      buffer.write(next)
      if (buffer.size() > MAX_HTTP_LINE_LENGTH) {
        throw UpstreamException(REP_GENERAL_FAILURE, "HTTP response line too long")
      }
    }
    var line = String(buffer.toByteArray(), Charsets.ISO_8859_1)
    if (line.endsWith("\r")) {
      line = line.substring(0, line.length - 1)
    }
    return line
  }

  /**
   * Reads an HTTP response body for the proxy test: chunked transfer
   * encoding, Content-Length, or until EOF — capped at
   * [MAX_TEST_BODY_BYTES] either way.
   */
  private fun readHttpBody(input: InputStream, headers: Map<String, String>): ByteArray {
    val transferEncoding = headers["transfer-encoding"]?.lowercase() ?: ""
    if (transferEncoding.contains("chunked")) {
      val body = ByteArrayOutputStream()
      while (true) {
        val sizeLine = readHttpLine(input) ?: break
        val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
        if (chunkSize <= 0) {
          // Trailer headers until the empty line.
          while (true) {
            val trailer = readHttpLine(input)
            if (trailer == null || trailer.isEmpty()) {
              break
            }
          }
          break
        }
        val remaining = MAX_TEST_BODY_BYTES - body.size()
        if (remaining <= 0) {
          break
        }
        val toRead = minOf(chunkSize, remaining)
        val chunk = readUpTo(input, toRead)
        body.write(chunk, 0, chunk.size)
        if (chunk.size < toRead || toRead < chunkSize) {
          break // Short read, or capped: the socket closes anyway.
        }
        readHttpLine(input) // CRLF after each chunk.
      }
      return body.toByteArray()
    }
    val contentLength = headers["content-length"]?.toIntOrNull()
    if (contentLength != null && contentLength >= 0) {
      return readUpTo(input, minOf(contentLength, MAX_TEST_BODY_BYTES))
    }
    val body = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (body.size() < MAX_TEST_BODY_BYTES) {
      val count = input.read(
        buffer,
        0,
        minOf(buffer.size, MAX_TEST_BODY_BYTES - body.size()),
      )
      if (count < 0) {
        break
      }
      body.write(buffer, 0, count)
    }
    return body.toByteArray()
  }

  /** Reads up to [length] bytes; returns fewer only on EOF. */
  private fun readUpTo(input: InputStream, length: Int): ByteArray {
    val bytes = ByteArray(length)
    var offset = 0
    while (offset < length) {
      val count = input.read(bytes, offset, length - offset)
      if (count < 0) {
        break
      }
      offset += count
    }
    return if (offset == length) bytes else bytes.copyOf(offset)
  }

  /**
   * Pumps both directions until both finish. The calling (handler) thread
   * pumps upstream -> client; a spawned daemon thread pumps
   * client -> upstream.
   */
  private fun relay(
    client: Socket,
    upstream: Socket,
    clientIn: InputStream,
    clientOut: OutputStream,
    upstreamIn: InputStream,
    upstreamOut: OutputStream,
  ) {
    val uploadThread = Thread(
      { pump(clientIn, upstreamOut, upstream, client) },
      "veil-relay-upload",
    )
    uploadThread.isDaemon = true
    uploadThread.start()
    pump(upstreamIn, clientOut, client, upstream)
    try {
      uploadThread.join()
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      closeQuietly(client)
      closeQuietly(upstream)
    }
  }

  /**
   * Copies [input] to [output] until EOF or error.
   *
   * Half-close: on a clean EOF only the destination's output is shut down,
   * so the opposite direction can still deliver its remaining bytes (e.g.
   * a response after the client half-closed its request). On an error
   * (reset, idle timeout) both sockets are closed, which unblocks the
   * opposite pump immediately instead of leaving it parked on a read.
   */
  private fun pump(
    input: InputStream,
    output: OutputStream,
    destination: Socket,
    other: Socket,
  ) {
    var cleanEof = false
    try {
      val buffer = ByteArray(RELAY_BUFFER_SIZE)
      while (true) {
        val count = input.read(buffer)
        if (count < 0) {
          cleanEof = true
          break
        }
        if (count > 0) {
          output.write(buffer, 0, count)
          output.flush()
        }
      }
    } catch (e: Exception) {
      cleanEof = false
    } finally {
      if (cleanEof) {
        try {
          destination.shutdownOutput()
        } catch (e: Exception) {
          // Already closed/reset by the peer; nothing more to signal.
        }
      } else {
        closeQuietly(destination)
        closeQuietly(other)
      }
    }
  }

  /** SOCKS5 reply: VER, REP, RSV, ATYP=IPv4, BND.ADDR=127.0.0.1, BND.PORT. */
  private fun writeReply(output: OutputStream, replyCode: Int, boundPort: Int) {
    try {
      output.write(
        byteArrayOf(
          SOCKS_VERSION.toByte(),
          replyCode.toByte(),
          0.toByte(),
          ATYP_IPV4.toByte(),
          127.toByte(),
          0.toByte(),
          0.toByte(),
          1.toByte(),
          (boundPort shr 8).toByte(),
          boundPort.toByte(),
        ),
      )
      output.flush()
    } catch (e: IOException) {
      // Client already gone; the finally block closes everything.
    }
  }

  /** Maps a server "ERR <code>" line to the closest SOCKS5 reply code. */
  private fun mapErrorReply(replyLine: String): Int {
    if (!replyLine.startsWith("ERR")) {
      return REP_GENERAL_FAILURE
    }
    val code = replyLine.substring(3).trim().lowercase()
    return when {
      code.contains("refus") -> REP_CONNECTION_REFUSED
      code.contains("auth") || code.contains("token") ||
        code.contains("forbid") || code.contains("denied") ||
        code.contains("not_allowed") -> REP_NOT_ALLOWED
      code.contains("busy") -> REP_CONNECTION_REFUSED
      code.contains("dns") || code.contains("resolve") ||
        code.contains("host") -> REP_HOST_UNREACHABLE
      else -> REP_GENERAL_FAILURE
    }
  }

  /** Reads exactly [length] bytes, or null on EOF before that. */
  private fun readFully(input: InputStream, length: Int): ByteArray? {
    val bytes = ByteArray(length)
    var offset = 0
    while (offset < length) {
      val count = input.read(bytes, offset, length - offset)
      if (count < 0) {
        return null
      }
      offset += count
    }
    return bytes
  }

  /**
   * Reads one '\n'-terminated line byte by byte from the raw stream, so
   * no tunnelled bytes after the reply line are consumed. Returns null on
   * EOF or an over-long line; the read timeout is the socket's soTimeout.
   */
  private fun readLine(input: InputStream): String? {
    val buffer = ByteArrayOutputStream()
    while (true) {
      val next = input.read()
      if (next < 0) {
        return null
      }
      if (next == '\n'.code) {
        break
      }
      buffer.write(next)
      if (buffer.size() > MAX_REPLY_LINE_LENGTH) {
        return null
      }
    }
    var line = String(buffer.toByteArray(), Charsets.UTF_8)
    if (line.endsWith("\r")) {
      line = line.substring(0, line.length - 1)
    }
    return line.trim()
  }

  /**
   * A value safe to place in the space-separated VEIL1 header (and, for
   * the server host, safe to resolve): non-empty, no whitespace or
   * control characters. This is also the header-injection guard.
   */
  private fun isValidHostToken(value: String): Boolean {
    if (value.isEmpty() || value.length > MAX_HOST_LENGTH) {
      return false
    }
    for (c in value) {
      if (c <= ' ' || c.code == 0x7F) {
        return false
      }
    }
    return true
  }

  /**
   * A custom-proxy host: hostname or IP literal (IPv6 without brackets;
   * brackets are stripped by the caller). Letters, digits, '.', '-',
   * '_' and ':' (IPv6) only — no scheme, path, '@' or whitespace, so
   * a pasted URL is rejected instead of silently misresolved.
   */
  private fun isValidCustomHost(value: String): Boolean {
    if (!isValidHostToken(value)) {
      return false
    }
    if (value.startsWith(".") || value.contains("..")) {
      return false
    }
    for (c in value) {
      if (!c.isLetterOrDigit() && c != '.' && c != '-' && c != '_' && c != ':') {
        return false
      }
    }
    return true
  }

  /**
   * A destination host safe to place in an HTTP CONNECT authority:
   * hostname / IPv4 / IPv6 characters only, so nothing can break out
   * of the request line.
   */
  private fun isValidConnectHost(value: String): Boolean {
    if (value.isEmpty()) {
      return false
    }
    for (c in value) {
      if (!c.isLetterOrDigit() && c != '.' && c != '-' && c != '_' && c != ':') {
        return false
      }
    }
    return true
  }

  /**
   * A username/password with no control characters (spaces are allowed
   * and preserved; length caps are enforced by the caller).
   */
  private fun isValidCredential(value: String): Boolean {
    for (c in value) {
      if (c < ' ' || c.code == 0x7F) {
        return false
      }
    }
    return true
  }

  private fun elapsedMs(startedNs: Long): Long {
    val elapsed = (System.nanoTime() - startedNs) / 1000000
    return if (elapsed < 0) 0 else elapsed
  }

  /** Keeps a server-supplied test error short and control-free. */
  private fun sanitizeTestError(message: String): String {
    val sb = StringBuilder()
    for (c in message) {
      if (sb.length >= 200) {
        break
      }
      sb.append(if (c < ' ' || c.code == 0x7F) ' ' else c)
    }
    val cleaned = sb.toString().trim()
    return if (cleaned.isEmpty()) "IP lookup failed" else cleaned
  }

  private fun buildTestResultJson(
    ok: Boolean,
    ip: String,
    country: String,
    countryCode: String,
    city: String,
    region: String,
    timezone: String,
    latencyMs: Long,
    error: String,
  ): String {
    return "{\"ok\":" + ok +
      ",\"ip\":" + jsonQuoted(ip) +
      ",\"country\":" + jsonQuoted(country) +
      ",\"countryCode\":" + jsonQuoted(countryCode) +
      ",\"city\":" + jsonQuoted(city) +
      ",\"region\":" + jsonQuoted(region) +
      ",\"timezone\":" + jsonQuoted(timezone) +
      ",\"latencyMs\":" + latencyMs +
      ",\"error\":" + jsonQuoted(error) +
      "}"
  }

  private fun jsonQuoted(value: String): String {
    val sb = StringBuilder()
    sb.append('"')
    for (c in value) {
      when (c) {
        '"' -> sb.append("\\\"")
        '\\' -> sb.append("\\\\")
        '\n' -> sb.append("\\n")
        '\r' -> sb.append("\\r")
        '\t' -> sb.append("\\t")
        else -> {
          if (c < ' ') {
            sb.append(String.format("\\u%04x", c.code))
          } else {
            sb.append(c)
          }
        }
      }
    }
    sb.append('"')
    return sb.toString()
  }

  /**
   * Minimal JSON string-field extractor for the ipwho.is reply: finds
   * "key" at or after [startIndex], then parses its string value with
   * the standard escapes. Returns null when the key is absent or its
   * value is not a string. Deliberately not a general JSON parser —
   * the reply shape is fixed and flat apart from "timezone":{"id":...},
   * which the caller reaches by passing the timezone object's offset.
   */
  private fun extractJsonString(json: String, key: String, startIndex: Int = 0): String? {
    val keyToken = "\"" + key + "\""
    var searchFrom = startIndex
    while (true) {
      val keyIndex = json.indexOf(keyToken, searchFrom)
      if (keyIndex < 0) {
        return null
      }
      var i = keyIndex + keyToken.length
      while (i < json.length && isJsonWhitespace(json[i])) {
        i += 1
      }
      if (i >= json.length || json[i] != ':') {
        // The token appeared as a value, not a key: keep searching.
        searchFrom = keyIndex + keyToken.length
        continue
      }
      i += 1
      while (i < json.length && isJsonWhitespace(json[i])) {
        i += 1
      }
      if (i >= json.length || json[i] != '"') {
        return null
      }
      i += 1
      val sb = StringBuilder()
      while (i < json.length) {
        val c = json[i]
        if (c == '"') {
          return sb.toString()
        }
        if (c == '\\' && i + 1 < json.length) {
          when (json[i + 1]) {
            '"' -> {
              sb.append('"')
              i += 2
            }
            '\\' -> {
              sb.append('\\')
              i += 2
            }
            '/' -> {
              sb.append('/')
              i += 2
            }
            'b' -> {
              sb.append('\b')
              i += 2
            }
            'f' -> {
              sb.append('\u000C')
              i += 2
            }
            'n' -> {
              sb.append('\n')
              i += 2
            }
            'r' -> {
              sb.append('\r')
              i += 2
            }
            't' -> {
              sb.append('\t')
              i += 2
            }
            'u' -> {
              if (i + 5 < json.length) {
                val code = json.substring(i + 2, i + 6).toIntOrNull(16)
                if (code != null) {
                  sb.append(code.toChar())
                }
                i += 6
              } else {
                i = json.length
              }
            }
            else -> {
              sb.append(json[i + 1])
              i += 2
            }
          }
        } else {
          sb.append(c)
          i += 1
        }
      }
      return null
    }
  }

  /** True when the ipwho.is reply carries "success":false. */
  private fun isJsonSuccessFalse(json: String): Boolean {
    val keyToken = "\"success\""
    val keyIndex = json.indexOf(keyToken)
    if (keyIndex < 0) {
      return false
    }
    var i = keyIndex + keyToken.length
    while (i < json.length && isJsonWhitespace(json[i])) {
      i += 1
    }
    if (i >= json.length || json[i] != ':') {
      return false
    }
    i += 1
    while (i < json.length && isJsonWhitespace(json[i])) {
      i += 1
    }
    return json.startsWith("false", i)
  }

  private fun isJsonWhitespace(c: Char): Boolean {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r'
  }

  /**
   * Parses a SHA-256 fingerprint given as hex with or without colons, in
   * any case (whitespace is ignored too). Returns the 32 digest bytes, or
   * null if the input is not exactly 64 hex digits after cleaning.
   */
  private fun parseFingerprint(fingerprint: String): ByteArray? {
    val hex = StringBuilder()
    for (c in fingerprint) {
      if (c == ':' || c == ' ' || c == '\t' || c == '\n' || c == '\r') {
        continue
      }
      hex.append(c)
    }
    if (hex.length != 64) {
      return null
    }
    val bytes = ByteArray(32)
    var i = 0
    while (i < 32) {
      val high = Character.digit(hex[i * 2], 16)
      val low = Character.digit(hex[i * 2 + 1], 16)
      if (high < 0 || low < 0) {
        return null
      }
      bytes[i] = ((high shl 4) or low).toByte()
      i += 1
    }
    return bytes
  }

  private fun closeQuietly(socket: Socket) {
    try {
      socket.close()
    } catch (e: Exception) {
      // Already closed.
    }
  }

  private fun closeQuietly(socket: ServerSocket) {
    try {
      socket.close()
    } catch (e: Exception) {
      // Already closed.
    }
  }

  private companion object {
    const val PREFERRED_PORT = 18080
    const val BACKLOG = 512
    const val MAX_CONNECTIONS = 64
    const val CONNECT_TIMEOUT_MS = 15000
    const val HANDSHAKE_TIMEOUT_MS = 15000
    const val RELAY_IDLE_TIMEOUT_MS = 300000
    const val RELAY_BUFFER_SIZE = 32768
    const val MAX_REPLY_LINE_LENGTH = 256
    const val MAX_HOST_LENGTH = 1024
    const val MAX_TOKEN_LENGTH = 512
    const val MAX_CUSTOM_HOST_LENGTH = 253
    const val MAX_USERNAME_LENGTH = 512
    const val MAX_PASSWORD_LENGTH = 512
    const val MAX_SOCKS_CREDENTIAL_BYTES = 255
    const val MAX_HTTP_LINE_LENGTH = 8192
    const val MAX_HTTP_HEADER_BYTES = 65536
    const val MAX_TEST_BODY_BYTES = 65536
    const val TEST_HOST = "ipwho.is"
    const val TEST_PORT = 443

    const val SOCKS_VERSION = 5
    const val AUTH_NONE = 0
    const val AUTH_USERNAME_PASSWORD = 2
    const val AUTH_NONE_ACCEPTABLE = 0xFF
    const val CMD_CONNECT = 1
    const val ATYP_IPV4 = 1
    const val ATYP_DOMAIN = 3
    const val ATYP_IPV6 = 4

    const val REP_SUCCESS = 0
    const val REP_GENERAL_FAILURE = 1
    const val REP_NOT_ALLOWED = 2
    const val REP_NETWORK_UNREACHABLE = 3
    const val REP_HOST_UNREACHABLE = 4
    const val REP_CONNECTION_REFUSED = 5
    const val REP_COMMAND_NOT_SUPPORTED = 7
    const val REP_ADDRESS_TYPE_NOT_SUPPORTED = 8

    /** UpstreamException reply code meaning: send no SOCKS reply. */
    const val NO_REPLY = -1
  }
}
