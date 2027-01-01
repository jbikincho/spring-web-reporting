package io.github.reporting.server.importer;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** An element of an uploaded report. Names are local names, without a namespace. */
final class XmlElement {

    /** Each element needs about 200 bytes of memory, so a file of 50 MB could otherwise need several gigabytes. */
    static final int MAX_ELEMENTS = 1_000_000;

    private static final XMLInputFactory FACTORY = XMLInputFactory.newDefaultFactory();

    static {
        // Uploaded XML must not be able to read files or open connections of the server.
        FACTORY.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        FACTORY.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        // Java allows only 100,000 characters by default, because entities defined in a DTD can grow without end.
        // There are none without a DTD, and logs are longer.
        FACTORY.setProperty("jdk.xml.maxGeneralEntitySizeLimit", 0);
        FACTORY.setProperty("jdk.xml.totalEntitySizeLimit", 0);
    }

    final String name;
    final Map<String, String> attributes = new LinkedHashMap<>();
    final List<XmlElement> children = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();

    private XmlElement(XMLStreamReader reader) {
        name = reader.getLocalName();
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            String prefix = reader.getAttributePrefix(i);
            // Only the address of a schema has a prefix.
            if (prefix == null || prefix.isEmpty()) {
                attributes.put(reader.getAttributeLocalName(i), reader.getAttributeValue(i));
            }
        }
    }

    static XmlElement parse(InputStream xml) throws XMLStreamException {
        var reader = FACTORY.createXMLStreamReader(xml);
        try {
            var open = new ArrayDeque<XmlElement>();
            XmlElement root = null;
            int elements = 0;
            while (reader.hasNext()) {
                switch (reader.next()) {
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (++elements > MAX_ELEMENTS) {
                            throw new XMLStreamException("The file has more than " + MAX_ELEMENTS + " elements");
                        }
                        var element = new XmlElement(reader);
                        if (root == null) {
                            root = element;
                        } else {
                            open.peek().children.add(element);
                        }
                        open.push(element);
                    }
                    case XMLStreamConstants.END_ELEMENT -> open.pop();
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                        if (!open.isEmpty()) {
                            open.peek().text.append(reader.getText());
                        }
                    }
                    default -> { }
                }
            }
            return root;
        } finally {
            reader.close();
        }
    }

    /** The attribute, or null if it is missing or blank. */
    String attribute(String attribute) {
        return Texts.blankToNull(attributes.get(attribute));
    }

    /** The text of this element without its children, or null if it is blank. */
    String text() {
        return Texts.blankToNull(text.toString());
    }

    XmlElement child(String childName) {
        return children(childName).findFirst().orElse(null);
    }

    Stream<XmlElement> children(String childName) {
        return children.stream().filter(c -> c.name.equals(childName));
    }

    /** The text of a child, or null. */
    String childText(String childName) {
        var child = child(childName);
        return child == null ? null : child.text();
    }
}
