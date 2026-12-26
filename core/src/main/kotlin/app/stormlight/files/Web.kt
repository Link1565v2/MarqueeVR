package app.stormlight.files

import java.io.IOException
import java.io.StringReader
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import okhttp3.OkHttpClient
import okhttp3.Response
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/** What the web-based sources share. Never the Plex client: nothing of Plex's sign-in goes to these servers. */
internal object Web {
  val client: OkHttpClient =
      OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

  private const val MAX_REPLY = 32L * 1024 * 1024

  fun text(response: Response): String {
    val body = response.body ?: return ""
    if (body.source().request(MAX_REPLY + 1)) throw IOException("The server sent more than this app can read.")
    return body.string()
  }

  /** Reads XML from a server nobody vouches for: no document type, so nothing in it can fetch or grow. */
  fun xml(text: String): Element {
    if (text.contains("<!DOCTYPE", ignoreCase = true)) throw IOException("The server sent something unexpected.")
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
    runCatching { factory.isExpandEntityReferences = false }
    return try {
      factory.newDocumentBuilder().parse(InputSource(StringReader(text.trimStart('\uFEFF', ' ', '\r', '\n')))).documentElement
    } catch (e: Exception) {
      throw IOException("The server sent something unexpected.", e)
    }
  }
}

/** Every element called [name] inside this one, whatever its namespace. */
internal fun Element.all(name: String): List<Element> {
  val found = ArrayList<Element>()
  fun look(node: Node) {
    var child = node.firstChild
    while (child != null) {
      if (child is Element) {
        if ((child.localName ?: child.tagName.substringAfter(':')) == name) found += child
        look(child)
      }
      child = child.nextSibling
    }
  }
  look(this)
  return found
}

internal fun Element.first(name: String): String? = all(name).firstOrNull()?.textContent?.trim()
