package com.achozen.kmponvif

import nl.adaptivity.xmlutil.EventType
import nl.adaptivity.xmlutil.XmlException
import nl.adaptivity.xmlutil.xmlStreaming

/**
 * A minimal read-only XML element tree. Event messages, topic sets and capability blocks have
 * free-form, vendor-specific content, so they are read generically instead of with fixed
 * serializable classes.
 */
internal class XmlNode(
    val localName: String,
    val namespace: String,
    val prefix: String,
    val attributes: Map<String, String>,
    /** Namespace declarations made on this element (prefix -> URI; "" is the default namespace). */
    val namespaceDeclarations: Map<String, String>,
    val parent: XmlNode?,
) {
    val children: MutableList<XmlNode> = mutableListOf()
    internal val textBuilder = StringBuilder()

    val text: String get() = textBuilder.toString().trim()

    fun child(localName: String): XmlNode? = children.firstOrNull { it.localName == localName }

    fun childrenNamed(localName: String): List<XmlNode> = children.filter { it.localName == localName }

    fun childText(localName: String): String? = child(localName)?.text

    /** Depth-first search for the first descendant (or self) with [localName]. */
    fun find(localName: String): XmlNode? {
        if (this.localName == localName) return this
        for (child in children) {
            child.find(localName)?.let { return it }
        }
        return null
    }

    fun findAll(localName: String): List<XmlNode> {
        val result = mutableListOf<XmlNode>()
        fun visit(node: XmlNode) {
            if (node.localName == localName) result += node
            node.children.forEach(::visit)
        }
        visit(this)
        return result
    }

    /** Resolves a namespace prefix using the declarations in scope at this element. */
    fun resolvePrefix(prefix: String): String? {
        var node: XmlNode? = this
        while (node != null) {
            node.namespaceDeclarations[prefix]?.let { return it }
            node = node.parent
        }
        return null
    }

    /** Attribute by local name, ignoring its namespace prefix. */
    fun attribute(localName: String): String? =
        attributes[localName] ?: attributes.entries.firstOrNull { it.key.substringAfter(':') == localName }?.value

    /**
     * Serializes this element back to XML, declaring the namespaces it and its descendants use so
     * the fragment stands on its own (used to echo WS-Addressing reference parameters).
     */
    fun toXml(): String = buildString { appendXml(this, declareAll = true) }

    private fun appendXml(out: StringBuilder, declareAll: Boolean) {
        val name = if (prefix.isEmpty()) localName else "$prefix:$localName"
        out.append('<').append(name)
        val declarations = if (declareAll) inScopeDeclarations() else namespaceDeclarations
        declarations.forEach { (declaredPrefix, uri) ->
            if (declaredPrefix.isEmpty()) {
                out.append(" xmlns=\"").append(OnvifCommands.escapeXml(uri)).append('"')
            } else {
                out.append(" xmlns:").append(declaredPrefix).append("=\"").append(OnvifCommands.escapeXml(uri)).append('"')
            }
        }
        attributes.forEach { (key, value) ->
            out.append(' ').append(key).append("=\"").append(OnvifCommands.escapeXml(value)).append('"')
        }
        val ownText = text
        if (children.isEmpty() && ownText.isEmpty()) {
            out.append("/>")
            return
        }
        out.append('>')
        out.append(OnvifCommands.escapeXml(ownText))
        children.forEach { it.appendXml(out, declareAll = false) }
        out.append("</").append(name).append('>')
    }

    private fun inScopeDeclarations(): Map<String, String> {
        val chain = generateSequence(this) { it.parent }.toList().asReversed()
        val result = LinkedHashMap<String, String>()
        chain.forEach { result.putAll(it.namespaceDeclarations) }
        return result
    }
}

internal fun parseXmlTree(xml: String): XmlNode {
    try {
        val reader = xmlStreaming.newReader(xml)
        var root: XmlNode? = null
        var current: XmlNode? = null
        while (reader.hasNext()) {
            when (reader.next()) {
                EventType.START_ELEMENT -> {
                    val declarations = reader.namespaceDecls.associate { it.prefix to it.namespaceURI }
                    val attributes = LinkedHashMap<String, String>()
                    for (index in 0 until reader.attributeCount) {
                        val attrPrefix = reader.getAttributePrefix(index)
                        if (attrPrefix == "xmlns" || (attrPrefix.isEmpty() && reader.getAttributeLocalName(index) == "xmlns")) {
                            continue
                        }
                        val key = if (attrPrefix.isEmpty()) {
                            reader.getAttributeLocalName(index)
                        } else {
                            "$attrPrefix:${reader.getAttributeLocalName(index)}"
                        }
                        attributes[key] = reader.getAttributeValue(index)
                    }
                    val node = XmlNode(
                        localName = reader.localName,
                        namespace = reader.namespaceURI,
                        prefix = reader.prefix,
                        attributes = attributes,
                        namespaceDeclarations = declarations,
                        parent = current,
                    )
                    if (current == null) root = node else current.children += node
                    current = node
                }
                EventType.TEXT, EventType.CDSECT, EventType.ENTITY_REF ->
                    current?.textBuilder?.append(reader.text)
                EventType.END_ELEMENT -> current = current?.parent
                else -> Unit
            }
        }
        reader.close()
        return root ?: throw OnvifSoapParseException("Empty XML document", IllegalStateException("no root element"))
    } catch (error: XmlException) {
        throw OnvifSoapParseException("Failed to parse XML", error)
    }
}

/** The first element inside the SOAP Body. */
internal fun XmlNode.soapBodyContent(): XmlNode =
    find("Body")?.children?.firstOrNull()
        ?: throw OnvifSoapParseException("SOAP response has an empty Body", IllegalStateException("empty body"))

/**
 * Flattens an element into ordered key/value pairs: attributes become `path@attr` -> value is
 * written as `path.attr`, leaf text becomes `path`. Repeated siblings get an index (`Name[1]`).
 */
internal fun XmlNode.flatten(includeSelf: Boolean = false): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    fun visit(node: XmlNode, path: String) {
        node.attributes.forEach { (key, value) ->
            val attrName = key.substringAfter(':')
            result[if (path.isEmpty()) attrName else "$path.$attrName"] = value
        }
        if (node.children.isEmpty()) {
            val value = node.text
            if (value.isNotEmpty() && path.isNotEmpty()) result[path] = value
            return
        }
        val counts = node.children.groupingBy { it.localName }.eachCount()
        val seen = mutableMapOf<String, Int>()
        node.children.forEach { child ->
            val index = seen.getOrElse(child.localName) { 0 }
            seen[child.localName] = index + 1
            val segment = if ((counts[child.localName] ?: 0) > 1) "${child.localName}[${index + 1}]" else child.localName
            visit(child, if (path.isEmpty()) segment else "$path.$segment")
        }
    }
    visit(this, if (includeSelf) localName else "")
    return result
}
