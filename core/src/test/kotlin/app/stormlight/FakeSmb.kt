package app.stormlight

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.Provider
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * A stand-in for a NAS: an SMB 2.1 server that shares one folder, to read only, on this PC alone (127.0.0.1). It
 * knows just what listing and playing takes, and notes in [refused] anything asked of it that would change a
 * file. Run [main] to try the app against it by hand.
 */
class FakeSmb(
    private val folder: File,
    private val share: String = "Films",
    private val user: String = "sam",
    private val password: String = "s3cret!",
    private val guests: Boolean = false,
    port: Int = 0,
) : Closeable {
  private val socket = ServerSocket(port, 50, InetAddress.getByName("127.0.0.1"))
  val port
    get() = socket.localPort

  val refused: MutableList<String> = Collections.synchronizedList(ArrayList())
  val connections = AtomicInteger()
  private val open: MutableSet<Socket> = Collections.synchronizedSet(HashSet())

  init {
    thread(isDaemon = true) {
      while (true) {
        val caller = runCatching { socket.accept() }.getOrNull() ?: break
        connections.incrementAndGet()
        open += caller
        thread(isDaemon = true) { caller.use { runCatching { Talk(it).run() }.onFailure { e -> if (e !is java.io.IOException) e.printStackTrace() } } }
      }
    }
  }

  /** Hangs up on everyone, as a server that restarts does. */
  fun hangUp() = synchronized(open) {
    open.forEach { runCatching { it.close() } }
    open.clear()
  }

  override fun close() {
    socket.close()
    hangUp()
  }

  private class Handle(val file: File?, val pipe: Boolean) {
    var listing: Iterator<File>? = null
    var pending: File? = null
    val data = if (file?.isFile == true) RandomAccessFile(file, "r") else null
  }

  private inner class Talk(private val caller: Socket) {
    private val challenge = ByteArray(8) { (it * 7 + 1).toByte() }
    private var key: ByteArray? = null
    private var signedIn = false
    private var guest = false
    private val handles = HashMap<Long, Handle>()
    private var nextHandle = 1L
    private var reply = ByteArray(0) // of the pipe

    fun run() {
      val input = DataInputStream(caller.getInputStream().buffered())
      val output = caller.getOutputStream()
      while (true) {
        val message = ByteArray(input.readInt() and 0xffffff).also(input::readFully)
        val b = ByteBuffer.wrap(message).order(ByteOrder.LITTLE_ENDIAN)
        val command = b.getShort(12).toInt()
        val (status, body) =
            if (command > 1 && !signedIn) 0xC0000022L to ERROR
            else
                when (command) {
                  0 -> 0L to negotiate()
                  1 -> signIn(message, b)
                  2, 4, 13 -> 0L to le(4) { putShort(4).putShort(0) }
                  3 -> tree(b)
                  5 -> create(b)
                  6 -> {
                    handles.remove(b.getLong(64 + 8))?.data?.close()
                    0L to ByteArray(60).also { it[0] = 60 }
                  }
                  8 -> read(b)
                  9 -> {
                    refused += "write"
                    0xC0000022L to ERROR
                  }
                  11 -> ioctl(message, b)
                  14 -> directory(b)
                  16 -> info(b)
                  else -> {
                    if (command == 17) refused += "set info"
                    0xC0000022L to ERROR
                  }
                }
        val answer = ByteBuffer.allocate(64 + body.size).order(ByteOrder.LITTLE_ENDIAN)
        answer.put(message, 0, 64).put(body)
        answer.putInt(8, status.toInt())
        answer.putShort(14, 128) // Credits: plenty.
        val signs = key != null && !guest && signedIn
        answer.putInt(16, if (signs) 9 else 1)
        if (command == 1) answer.putLong(40, 0x77)
        if (command == 3) answer.putInt(36, treeFor)
        repeat(16) { answer.put(48 + it, 0) }
        if (signs) hmac("HmacSHA256", key!!, answer.array()).copyOf(16).forEachIndexed { i, x -> answer.put(48 + i, x) }
        output.write(ByteBuffer.allocate(4).putInt(answer.capacity()).array() + answer.array())
        output.flush()
      }
    }

    private var treeFor = 1

    private fun negotiate() =
        le(64) {
          putShort(65).putShort(1).putShort(0x0210).putShort(0).put(ByteArray(16) { 5 }).putInt(4)
          putInt(BIG).putInt(BIG).putInt(BIG).putLong(time(System.currentTimeMillis())).putLong(0)
          putShort(128).putShort(0).putInt(0)
        }

    private fun signIn(message: ByteArray, b: ByteBuffer): Pair<Long, ByteArray> {
      val at = String(message, Charsets.ISO_8859_1).indexOf("NTLMSSP\u0000")
      if (at < 0) return 0xC000006DL to ERROR
      if (b.getInt(at + 8) == 1) {
        val name = "FAKENAS".toByteArray(Charsets.UTF_16LE)
        val info = le(2 * (4 + name.size) + 4) {
          putShort(2).putShort(name.size.toShort()).put(name).putShort(1).putShort(name.size.toShort()).put(name).putInt(0)
        }
        val ntlm = le(56 + name.size + info.size) {
          put("NTLMSSP\u0000".toByteArray()).putInt(2)
          putShort(name.size.toShort()).putShort(name.size.toShort()).putInt(56)
          putInt(0xE08A8215.toInt()).put(challenge).putLong(0)
          putShort(info.size.toShort()).putShort(info.size.toShort()).putInt(56 + name.size).putLong(0x0f0000000000000aL)
          put(name).put(info)
        }
        return 0xC0000016L to setup(0, der(0xa1, der(0x30, der(0xa0, der(0x0a, byteArrayOf(1))) + der(0xa1, NTLM_OID) + der(0xa2, der(0x04, ntlm)))))
      }
      fun field(where: Int) = b.getInt(at + where + 4).let { message.copyOfRange(at + it, at + it + b.getShort(at + where)) }
      val proof = field(20)
      val domain = String(field(28), Charsets.UTF_16LE)
      val name = String(field(36), Charsets.UTF_16LE)
      if (name.equals(user, ignoreCase = true) && proof.size > 16) {
        val md4 = MessageDigest.getInstance("MD4", BC).digest(password.toByteArray(Charsets.UTF_16LE))
        val owner = hmac("HmacMD5", md4, (name.uppercase() + domain).toByteArray(Charsets.UTF_16LE))
        val expected = hmac("HmacMD5", owner, challenge + proof.copyOfRange(16, proof.size))
        if (!expected.contentEquals(proof.copyOf(16))) return 0xC000006DL to ERROR
        val base = hmac("HmacMD5", owner, expected)
        val sent = field(52)
        key =
            if (sent.size == 16) Cipher.getInstance("RC4").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(base, "RC4")); doFinal(sent) }
            else base
        guest = false
      } else if (guests) guest = true
      else return 0xC000006DL to ERROR
      signedIn = true
      return 0L to setup(if (guest) 1 else 0, der(0xa1, der(0x30, der(0xa0, der(0x0a, byteArrayOf(0))))))
    }

    private fun setup(flags: Int, blob: ByteArray) =
        le(8 + blob.size) { putShort(9).putShort(flags.toShort()).putShort(72).putShort(blob.size.toShort()).put(blob) }

    private fun text(b: ByteBuffer, at: Int, length: Int) = String(b.array(), at, length, Charsets.UTF_16LE)

    private fun tree(b: ByteBuffer): Pair<Long, ByteArray> {
      val name = text(b, b.getShort(64 + 4).toInt(), b.getShort(64 + 6).toInt()).substringAfterLast('\\')
      treeFor = when {
        name.equals("IPC$", true) -> 2
        name.equals(share, true) -> 1
        else -> return 0xC00000CCL to ERROR
      }
      return 0L to le(16) { putShort(16).put(treeFor.toByte()).put(0).putInt(0).putInt(0).putInt(0x1200a9) }
    }

    private fun create(b: ByteBuffer): Pair<Long, ByteArray> {
      val name = text(b, b.getShort(64 + 44).toInt(), b.getShort(64 + 46).toInt())
      val pipe = b.getInt(36) == 2
      val access = b.getInt(64 + 24)
      val file = File(folder, name.replace('\\', '/')).takeUnless { pipe }
      if (!pipe) {
        if (access and 0x500D0156 != 0) refused += "open $name with access ${access.toString(16)}"
        if (b.getInt(64 + 36) != 1) refused += "create $name"
        if (!file!!.canonicalPath.startsWith(folder.canonicalPath)) return 0xC0000022L to ERROR
        if (file.name == "locked.mkv") return 0xC0000022L to ERROR
        if (!file.exists()) return 0xC0000034L to ERROR
      }
      val id = nextHandle++
      handles[id] = Handle(file, pipe)
      return 0L to le(88) {
        putShort(89).putShort(0).putInt(1)
        repeat(4) { putLong(time(file?.lastModified() ?: 0)) }
        putLong(file?.length() ?: 0).putLong(file?.length() ?: 0).putInt(if (file?.isDirectory == true) 0x10 else 0x80).putInt(0)
        putLong(id).putLong(id).putInt(0).putInt(0)
      }
    }

    private fun handle(b: ByteBuffer, at: Int) = handles[b.getLong(64 + at + 8)]

    private fun read(b: ByteBuffer): Pair<Long, ByteArray> {
      val data = handle(b, 16)?.data ?: return 0xC0000008L to ERROR
      data.seek(b.getLong(64 + 8))
      val bytes = ByteArray(minOf(b.getInt(64 + 4), BIG))
      val count = data.read(bytes)
      if (count <= 0) return 0xC0000011L to ERROR
      return 0L to le(16 + count) { putShort(17).put(80).put(0).putInt(count).putInt(0).putInt(0).put(bytes, 0, count) }
    }

    private fun info(b: ByteBuffer): Pair<Long, ByteArray> {
      val file = handle(b, 24)?.file ?: return 0xC0000008L to ERROR
      if (b.get(64 + 2).toInt() != 1 || b.get(64 + 3).toInt() != 5) return 0xC0000003L to ERROR
      return 0L to le(8 + 24) {
        putShort(9).putShort(72).putInt(24).putLong(file.length()).putLong(file.length()).putInt(1).put(0)
        put(if (file.isDirectory) 1 else 0).putShort(0)
      }
    }

    private fun directory(b: ByteBuffer): Pair<Long, ByteArray> {
      val handle = handle(b, 8) ?: return 0xC0000008L to ERROR
      if (b.get(64 + 2).toInt() != 37) return 0xC0000003L to ERROR
      val files = handle.listing ?: (listOf(File("."), File("..")) + handle.file!!.listFiles()!!).iterator().also { handle.listing = it }
      val room = minOf(b.getInt(64 + 28), 64 * 1024)
      val out = ByteArrayOutputStream()
      var last = 0
      while (true) {
        val file = handle.pending ?: if (files.hasNext()) files.next() else break
        val name = file.name.toByteArray(Charsets.UTF_16LE)
        val entry = le((104 + name.size + 7) / 8 * 8) {
          putInt(0).putInt(0)
          repeat(4) { putLong(time(file.lastModified())) }
          putLong(file.length()).putLong(file.length()).putInt(if (file.isDirectory) 0x10 else if (file.name == "hidden.mkv") 0x22 else 0x20)
          putInt(name.size).putInt(0).put(0).put(0).put(ByteArray(24)).putShort(0).putLong(file.name.hashCode().toLong()).put(name)
        }
        if (out.size() + entry.size > room) {
          handle.pending = file
          break
        }
        handle.pending = null
        last = out.size()
        out.write(entry)
      }
      if (out.size() == 0) return 0x80000006L to ERROR
      val bytes = out.toByteArray()
      val list = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      // Each entry says how far on the next is; the last says 0.
      var at = 0
      while (at < last) {
        val size = (104 + list.getInt(at + 60) + 7) / 8 * 8
        list.putInt(at, size)
        at += size
      }
      return 0L to le(8 + bytes.size) { putShort(9).putShort(72).putInt(bytes.size).put(bytes) }
    }

    /** The pipe behind the list of shares. The answer comes in pieces, as from a server with many. */
    private fun ioctl(message: ByteArray, b: ByteBuffer): Pair<Long, ByteArray> {
      val from = b.getInt(64 + 24)
      val question = message.copyOfRange(from, from + b.getInt(64 + 28))
      if (b.getInt(64 + 4) != 0x11C017) return 0xC0000010L to ERROR
      reply =
          if (question[2].toInt() == 11) le(24) { putInt(0x030c0005).putInt(0x10).putShort(24).putShort(0).putInt(1).putLong(0) }
          else shares()
      return 0L to le(48 + reply.size) {
        putShort(49).putShort(0).putInt(0x11C017).put(message, 64 + 8, 16)
        putInt(112).putInt(0).putInt(112).putInt(reply.size).putInt(0).putInt(0).put(reply)
      }
    }

    private fun shares(): ByteArray {
      val list = listOf(Triple(share, 0, "Films and shows"), Triple("IPC$", 0x80000003.toInt(), ""), Triple("C$", 0x80000000.toInt(), "Drive"), Triple("Printer", 1, ""))
      val out = ByteArrayOutputStream()
      fun int(value: Int) = out.write(le(4) { putInt(value) })
      fun string(text: String) {
        val bytes = (text + "\u0000").toByteArray(Charsets.UTF_16LE)
        int(text.length + 1); int(0); int(text.length + 1)
        out.write(bytes)
        if (bytes.size % 4 != 0) out.write(ByteArray(4 - bytes.size % 4))
      }
      int(1); int(1); int(0x20000); int(list.size); int(0x20004); int(list.size)
      list.forEachIndexed { i, (_, kind) -> int(0x20008 + i * 8); int(kind); int(0x2000c + i * 8) }
      list.forEach { (name, _, remark) -> string(name); string(remark) }
      int(list.size); int(0); int(0)
      val body = out.toByteArray()
      fun piece(bytes: ByteArray, flags: Int) =
          le(24 + bytes.size) { putInt(0x00020005 or (flags shl 24)).putInt(0x10).putShort((24 + bytes.size).toShort()).putShort(0).putInt(1).putLong(0).put(bytes) }
      return piece(body.copyOf(40), 1) + piece(body.copyOfRange(40, body.size), 2)
    }
  }

  companion object {
    private const val BIG = 1024 * 1024
    private val ERROR = ByteArray(9).also { it[0] = 9 }
    private val NTLM_OID = byteArrayOf(0x06, 0x0a, 0x2b, 0x06, 0x01, 0x04, 0x01, 0x82.toByte(), 0x37, 0x02, 0x02, 0x0a)
    private val BC = Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider").getDeclaredConstructor().newInstance() as Provider

    private fun time(ms: Long) = (ms + 11_644_473_600_000L) * 10_000

    private fun le(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

    private fun der(tag: Int, body: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) +
            (if (body.size < 128) byteArrayOf(body.size.toByte()) else byteArrayOf(0x82.toByte(), (body.size shr 8).toByte(), body.size.toByte())) + body

    private fun hmac(kind: String, key: ByteArray, data: ByteArray) =
        Mac.getInstance(kind).run {
          init(SecretKeySpec(key, kind))
          doFinal(data)
        }

    /** folder, port, and "guests" to let anyone in; otherwise the sign-in is the made-up one above. */
    @JvmStatic
    fun main(args: Array<String>) {
      val smb = FakeSmb(File(args[0]), port = args.getOrNull(1)?.toInt() ?: 4455, guests = args.getOrNull(2) == "guests")
      println("Sharing ${args[0]} as Films on 127.0.0.1:${smb.port}")
      Thread.currentThread().join()
    }
  }
}
