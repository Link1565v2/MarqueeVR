package app.stormlight.files

import app.stormlight.stormamp.StormAmpLink
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** A server that answered. */
data class FoundServer(val kind: ServerKind, val name: String, val address: String)

/**
 * Looks round the home network for shares and media servers. Only when the viewer asks: it knocks at every
 * address there. Asks nothing of what it finds but its name, and signs in nowhere.
 */
open class FindServers {
  open suspend fun look(): List<FoundServer> = coroutineScope {
    val own = StormAmpLink.homeAddresses()
    val shares = async { shares(own) }
    val media = async(Dispatchers.IO) { media(own) }
    (media.await() + shares.await()).sortedWith(compareBy(FileNames.natural) { it.name })
  }

  /** Every device on this one's own part of the network (its /24) that takes SMB connections. */
  private suspend fun shares(own: List<String>): List<FoundServer> = coroutineScope {
    val gate = Semaphore(48)
    own.flatMap { mine -> (1..254).map { "${mine.substringBeforeLast('.')}.$it" }.filter { it !in own } }
        .distinct()
        .map { address ->
          async(Dispatchers.IO) {
            gate.withPermit {
              if (!answers(address, 445)) null
              else FoundServer(ServerKind.Smb, name(address) ?: address, address)
            }
          }
        }
        .awaitAll()
        .filterNotNull()
  }

  private fun answers(address: String, port: Int) =
      try {
        Socket().use { it.connect(InetSocketAddress(address, port), 700) }
        true
      } catch (_: Exception) {
        false
      }

  /** What a device calls itself, by the old Windows way of asking (NetBIOS), which NASes and PCs answer. */
  private fun name(address: String): String? =
      try {
        DatagramSocket().use { socket ->
          socket.soTimeout = 600
          val question = nameQuestion()
          socket.send(DatagramPacket(question, question.size, InetAddress.getByName(address), 137))
          val answer = DatagramPacket(ByteArray(1024), 1024)
          socket.receive(answer)
          nameIn(answer.data.copyOf(answer.length))
        }
      } catch (_: Exception) {
        null
      }

  /** Media servers answer a call to everyone (SSDP); each says where its description is, which has its name. */
  private fun media(own: List<String>): List<FoundServer> {
    val places = LinkedHashSet<String>()
    for (mine in own) {
      try {
        DatagramSocket(InetSocketAddress(mine, 0)).use { socket ->
          val call = InetAddress.getByName("239.255.255.250")
          repeat(2) { socket.send(DatagramPacket(SEARCH, SEARCH.size, call, 1900)) }
          val until = System.nanoTime() + 3_000_000_000L
          while (true) {
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0) break
            socket.soTimeout = left.toInt().coerceAtLeast(1)
            val answer = DatagramPacket(ByteArray(4096), 4096)
            try {
              socket.receive(answer)
            } catch (_: SocketTimeoutException) {
              break
            }
            // Only a description on the very device that answered: one can't send the app somewhere else.
            location(String(answer.data, 0, answer.length, Charsets.ISO_8859_1))
                ?.takeIf { it.toHttpUrlOrNull()?.host == answer.address.hostAddress }
                ?.let(places::add)
          }
        }
      } catch (_: Exception) {
        // This adapter can't call out; another may.
      }
    }
    return places.mapNotNull(::described)
  }

  private fun described(address: String): FoundServer? =
      try {
        Web.client.newCall(Request.Builder().url(address).build()).execute().use { response ->
          val root = Web.xml(Web.text(response))
          if (root.all("serviceType").none { it.textContent.trim().startsWith(DlnaSource.DIRECTORY) }) null
          else FoundServer(ServerKind.Dlna, root.first("friendlyName") ?: address, address)
        }
      } catch (_: Exception) {
        null
      }

  companion object {
    private val SEARCH =
        ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
                "ST: urn:schemas-upnp-org:device:MediaServer:1\r\n\r\n")
            .toByteArray(Charsets.US_ASCII)

    internal fun location(answer: String): String? =
        answer.lines().firstOrNull { it.substringBefore(':').trim().equals("location", ignoreCase = true) }
            ?.substringAfter(':')?.trim()

    /** "What are your names?" (RFC 1002, a node status request for "*"). */
    internal fun nameQuestion(): ByteArray {
      val name = ByteArray(16).also { it[0] = '*'.code.toByte() }
      val coded = name.flatMap { b -> listOf((b.toInt() shr 4 and 15) + 65, (b.toInt() and 15) + 65) }.map { it.toByte() }
      return byteArrayOf(0x53, 0x4c, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 32) + coded + byteArrayOf(0, 0, 0x21, 0, 1)
    }

    /** The device's own name in its answer: the first that isn't a group's, of the ordinary kind (0). */
    internal fun nameIn(answer: ByteArray): String? {
      val start = 12 + 34 + 10
      val count = answer.getOrNull(start)?.toInt()?.and(0xff) ?: return null
      for (i in 0 until count) {
        val at = start + 1 + i * 18
        if (at + 18 > answer.size) return null
        val group = answer[at + 16].toInt() and 0x80 != 0
        if (answer[at + 15].toInt() == 0 && !group) return String(answer, at, 15, Charsets.US_ASCII).trim().ifEmpty { null }
      }
      return null
    }
  }
}
