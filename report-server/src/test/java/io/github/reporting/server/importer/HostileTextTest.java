package io.github.reporting.server.importer;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;
import tools.jackson.databind.json.JsonMapper;

/** Logs can contain anything and be very long. No text may keep the server busy for long. */
class HostileTextTest {

    static final List<String> PARTS = List.of("image", "image:", "image: a", "screenshot=x.pn", "[[ATTACHMENT|", "\u001B[",
            "\u001B[1;", "expect.a", ".a", "expect(", "a(", "(", "[", "instance params:[", "x(y)[pri:", "@abc", "\n", " ",
            "at ", "Error", "a", "data:image/png;base64,iVBOR/");

    @ParameterizedTest
    @FieldSource("PARTS")
    void longTextIsReadQuickly(String part) {
        for (String start : List.of("", "image: ", "expect", "x(", "instance params:[")) {
            String text = start + part.repeat(1_000_000 / part.length());
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                var times = new Times(ZoneId.of("UTC"));
                var junit = element("testsuite", "name", "s", element("testcase", "name", text, "classname", text,
                        element("failure", "message", text, "type", text), element("system-out", text)));
                new JUnitXmlParser(times, new Report.Keys()).parse(parse(junit));
                new TestNgXmlParser(times, new Report.Keys()).parse(parse("<testng-results><suite><test><class name='a'>"
                        + "<test-method name='x' signature='" + escape(text) + "' depends-on-methods='" + escape(text)
                        + "'><params><param><value>" + escape(text) + "</value></param></params></test-method>"
                        + "</class></test></suite></testng-results>"));
                var json = JsonMapper.shared().createObjectNode();
                json.putObject("config");
                json.putArray("suites");
                json.putArray("errors").addObject().put("message", text).put("stack", text);
                new PlaywrightJsonParser(times, new Report.Keys()).parse(json);
            }, () -> "'" + start + "' and many '" + part + "'");
        }
    }

    private static String element(String name, String... rest) {
        // Pairs of attributes first, then the content, which starts with "<" or is the only argument.
        var xml = new StringBuilder("<" + name);
        int i = 0;
        while (i + 1 < rest.length && !rest[i].startsWith("<")) {
            xml.append(' ').append(rest[i]).append("='").append(escape(rest[i + 1])).append('\'');
            i += 2;
        }
        xml.append('>');
        Stream.of(rest).skip(i).map(t -> t.startsWith("<") ? t : escape(t)).forEach(xml::append);
        return xml.append("</" + name + ">").toString();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace("'", "&apos;").replace("\u001B", "&#65533;[");
    }

    private static XmlElement parse(String xml) throws Exception {
        return XmlElement.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }
}
